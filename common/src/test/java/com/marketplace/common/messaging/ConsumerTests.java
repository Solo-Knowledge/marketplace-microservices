package com.marketplace.common.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import io.micrometer.core.instrument.MeterRegistry;
import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.header.internals.RecordHeader;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.core.DefaultKafkaConsumerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.test.utils.KafkaTestUtils;
import org.springframework.test.annotation.DirtiesContext;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.kafka.KafkaContainer;

/**
 * Every test uses its own message id and counts per id, so records that other tests put on {@code test-events}
 * cannot change a count or produce a dead-letter record that a test looks at.
 */
@SpringBootTest(properties = {
        "marketplace.kafka.retry-interval=100ms",
        "marketplace.kafka.transient-initial=100ms",
        "spring.datasource.hikari.connection-timeout=1000",
        // A paused database must fail queries on pooled connections instead of hanging them (pgjdbc: seconds).
        "spring.datasource.hikari.data-source-properties.socketTimeout=2",
        "spring.datasource.hikari.data-source-properties.connectTimeout=1"
})
@Testcontainers
@DirtiesContext
class ConsumerTests {

    @Container
    @ServiceConnection
    static final PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:18-alpine");

    @Container
    @ServiceConnection
    static final KafkaContainer kafka = new KafkaContainer(OutboxTests.KAFKA_IMAGE);

    @Autowired MessagingTestApplication.TestEventsListener listener;
    @Autowired KafkaTemplate<String, String> kafkaTemplate;
    @Autowired JdbcTemplate jdbc;
    @Autowired MeterRegistry meters;

    @Test
    void sameMessageIdTwice_isProcessedOnce() {
        UUID id = UUID.randomUUID();
        send(id, "{}");
        send(id, "{}");

        await().atMost(30, TimeUnit.SECONDS).until(() -> listener.deliveries(id) == 2);
        assertThat(listener.workRuns(id)).isEqualTo(1);
        assertThat(processedRows(id)).isEqualTo(1);
    }

    @Test
    void workThrows_rollsBackTheProcessedMark() {
        UUID id = UUID.randomUUID();
        AtomicInteger runs = new AtomicInteger();
        listener.behave(id, m -> {
            if (runs.incrementAndGet() == 1) {
                throw new IllegalStateException("first run fails");
            }
        });
        send(id, "{}");

        await().atMost(30, TimeUnit.SECONDS).until(() -> processedRows(id) == 1);
        assertThat(listener.workRuns(id)).isEqualTo(2);
        assertThat(listener.failures(id)).isEqualTo(1);
        assertThat(deadLettered(id, Duration.ofSeconds(2))).isEmpty();
    }

    @Test
    void malformedPayload_goesToDltWithoutRetry() {
        UUID id = UUID.randomUUID();
        listener.behave(id, listener.reading(Map.class));
        int partition = send(id, "{");

        List<ConsumerRecord<String, String>> dlt = deadLettered(id, Duration.ofSeconds(30));
        assertThat(dlt).hasSize(1);
        assertThat(dlt.get(0).partition()).isEqualTo(partition);
        assertThat(dlt.get(0).value()).isEqualTo("{");
        assertThat(listener.deliveries(id)).isEqualTo(1);
        assertThat(processedRows(id)).isZero();
    }

    @Test
    void malformedPayload_incrementsTheDeadLetterCounter() {
        UUID id = UUID.randomUUID();
        listener.behave(id, listener.reading(Map.class));
        double before = deadLetterCount();
        send(id, "{");

        assertThat(deadLettered(id, Duration.ofSeconds(30))).hasSize(1);
        assertThat(deadLetterCount()).isEqualTo(before + 1);
    }

    private double deadLetterCount() {
        var counter = meters.find("marketplace.dead.letters").tag("topic", "test-events").counter();
        return counter == null ? 0 : counter.count();
    }

    @Test
    void missingMessageIdHeader_goesToDlt() {
        String key = "no-id-" + UUID.randomUUID();
        ProducerRecord<String, String> record = new ProducerRecord<>("test-events", key, "{}");
        record.headers().add(new RecordHeader(MessageHeaderNames.MESSAGE_TYPE, "T".getBytes(StandardCharsets.UTF_8)));
        kafkaTemplate.send(record).join();

        List<ConsumerRecord<String, String>> dlt = readDlt(Duration.ofSeconds(30), r -> key.equals(r.key()));
        assertThat(dlt).hasSize(1);
    }

    @Test
    void unexpectedFailure_isRetriedThreeTimesThenDeadLettered() {
        UUID id = UUID.randomUUID();
        listener.behave(id, m -> {
            throw new IllegalStateException("always fails");
        });
        int partition = send(id, "{}");

        List<ConsumerRecord<String, String>> dlt = deadLettered(id, Duration.ofSeconds(30));
        assertThat(dlt).hasSize(1);
        assertThat(dlt.get(0).partition()).isEqualTo(partition);
        assertThat(listener.deliveries(id)).isEqualTo(4);
        assertThat(processedRows(id)).isZero();
    }

    @Test
    void databaseDown_isRetriedNotDeadLettered() {
        UUID id = UUID.randomUUID();
        // Make sure the pool holds a live connection, so the outage hits a pooled connection too.
        jdbc.queryForObject("SELECT 1", Integer.class);

        postgres.getDockerClient().pauseContainerCmd(postgres.getContainerId()).exec();
        try {
            send(id, "{}");
            await().atMost(60, TimeUnit.SECONDS).until(() -> listener.failures(id) >= 5);
        } finally {
            postgres.getDockerClient().unpauseContainerCmd(postgres.getContainerId()).exec();
        }

        await().atMost(60, TimeUnit.SECONDS).until(() -> processedRows(id) == 1);
        assertThat(listener.workRuns(id)).isEqualTo(1);
        assertThat(deadLettered(id, Duration.ofSeconds(2))).isEmpty();
    }

    private Integer processedRows(UUID id) {
        return jdbc.queryForObject("SELECT count(*) FROM processed_messages WHERE message_id = ?", Integer.class, id);
    }

    /** Sends a message with the standard headers and returns the partition it landed on. */
    private int send(UUID id, String payload) {
        ProducerRecord<String, String> record = new ProducerRecord<>("test-events", id.toString(), payload);
        record.headers().add(new RecordHeader(MessageHeaderNames.MESSAGE_ID,
                id.toString().getBytes(StandardCharsets.UTF_8)));
        record.headers().add(new RecordHeader(MessageHeaderNames.MESSAGE_TYPE, "T".getBytes(StandardCharsets.UTF_8)));
        return kafkaTemplate.send(record).join().getRecordMetadata().partition();
    }

    /** Reads {@code test-events-dlt} until a record for the id shows up (or the time is up). */
    private List<ConsumerRecord<String, String>> deadLettered(UUID id, Duration wait) {
        return readDlt(wait, r -> id.toString().equals(r.key()));
    }

    private List<ConsumerRecord<String, String>> readDlt(Duration wait,
            java.util.function.Predicate<ConsumerRecord<String, String>> filter) {
        Map<String, Object> props = new LinkedHashMap<>();
        props.put("bootstrap.servers", kafka.getBootstrapServers());
        props.put("group.id", "dlt-" + UUID.randomUUID());
        props.put("auto.offset.reset", "earliest");
        try (Consumer<String, String> consumer = new DefaultKafkaConsumerFactory<>(
                props, new StringDeserializer(), new StringDeserializer()).createConsumer()) {
            consumer.subscribe(List.of("test-events-dlt"));
            List<ConsumerRecord<String, String>> found = new ArrayList<>();
            long deadline = System.nanoTime() + wait.toNanos();
            while (found.isEmpty() && System.nanoTime() < deadline) {
                KafkaTestUtils.getRecords(consumer, Duration.ofMillis(500)).forEach(r -> {
                    if (filter.test(r)) {
                        found.add(r);
                    }
                });
            }
            // Drain what is already there, to catch a duplicate.
            KafkaTestUtils.getRecords(consumer, Duration.ofSeconds(1)).forEach(r -> {
                if (filter.test(r)) {
                    found.add(r);
                }
            });
            return found;
        }
    }
}
