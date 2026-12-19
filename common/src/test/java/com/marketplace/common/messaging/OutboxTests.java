package com.marketplace.common.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import com.marketplace.common.tracing.TraceContexts;
import io.micrometer.core.instrument.MeterRegistry;
import io.opentelemetry.api.trace.SpanKind;
import io.opentelemetry.sdk.testing.exporter.InMemorySpanExporter;
import io.opentelemetry.sdk.trace.data.SpanData;
import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.common.header.Header;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.micrometer.tracing.test.autoconfigure.AutoConfigureTracing;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.core.DefaultKafkaConsumerFactory;
import org.springframework.kafka.test.utils.KafkaTestUtils;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.kafka.KafkaContainer;

@SpringBootTest(properties = "management.tracing.sampling.probability=1.0")
@AutoConfigureTracing
@Testcontainers
class OutboxTests {

    static final String TRACE_ID = "0af7651916cd43dd8448eb211c80319c";
    static final String TRACED = "{\"traceparent\":\"00-" + TRACE_ID + "-b7ad6b7169203331-01\"}";

    @TestConfiguration(proxyBeanMethods = false)
    static class SpanExporterConfig {
        @Bean
        InMemorySpanExporter spanExporter() {
            return InMemorySpanExporter.create();
        }
    }

    /** Single place for the broker image; Compose uses the same tag. */
    static final String KAFKA_IMAGE = "apache/kafka:4.4.0";

    @Container
    @ServiceConnection
    static final PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:18-alpine");

    @Container
    @ServiceConnection
    static final KafkaContainer kafka = new KafkaContainer(KAFKA_IMAGE);

    @Autowired Outbox outbox;
    @Autowired OutboxPublisher publisher;
    @Autowired OutboxCleanup cleanup;
    @Autowired JdbcTemplate jdbc;
    @Autowired PlatformTransactionManager txManager;
    @Autowired InMemorySpanExporter spans;
    @Autowired MeterRegistry meters;

    TransactionTemplate tx;

    @BeforeEach
    void setUp() {
        tx = new TransactionTemplate(txManager);
        jdbc.update("DELETE FROM outbox");
        spans.reset();
    }

    @Test
    void append_outsideTransaction_throws() {
        assertThatThrownBy(() -> outbox.append("test-events", "o-1", "T", Map.of("a", 1)))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void append_rolledBack_leavesNoRow() {
        tx.executeWithoutResult(status -> {
            outbox.append("test-events", "o-1", "T", Map.of("a", 1));
            status.setRollbackOnly();
        });
        assertThat(jdbc.queryForObject("SELECT count(*) FROM outbox", Integer.class)).isZero();
    }

    @Test
    void publishBatch_sendsInSeqOrderWithKeyAndHeaders_andMarksSent() {
        String topic = "test-events-" + UUID.randomUUID();
        createTopic(topic);
        List<UUID> ids = appendThree(topic, "o-1");

        assertThat(publisher.publishBatch()).isEqualTo(3);

        List<ConsumerRecord<String, String>> records = readAtLeast(topic, 3);
        assertThat(records).hasSize(3);
        for (int i = 0; i < 3; i++) {
            ConsumerRecord<String, String> r = records.get(i);
            assertThat(r.key()).isEqualTo("o-1");
            assertThat(header(r, MessageHeaderNames.MESSAGE_ID)).isEqualTo(ids.get(i).toString());
            assertThat(header(r, MessageHeaderNames.MESSAGE_TYPE)).isEqualTo("Type" + i);
            assertThat(r.value()).contains("\"n\": " + i);
        }
        assertThat(jdbc.queryForObject("SELECT count(*) FROM outbox WHERE sent_at IS NOT NULL", Integer.class))
                .isEqualTo(3);
    }

    @Test
    void publishBatch_kafkaPaused_keepsRowsUnsent_thenSendsThemAfterResume() {
        String topic = "test-events-" + UUID.randomUUID();
        createTopic(topic);
        List<UUID> ids = appendThree(topic, "o-2");

        kafka.getDockerClient().pauseContainerCmd(kafka.getContainerId()).exec();
        try {
            assertThat(publisher.publishBatch()).isZero();
            assertThat(jdbc.queryForObject("SELECT count(*) FROM outbox WHERE sent_at IS NOT NULL", Integer.class))
                    .isZero();
        } finally {
            kafka.getDockerClient().unpauseContainerCmd(kafka.getContainerId()).exec();
        }

        // The producer may still deliver the buffered records, so retry until the batch is marked sent.
        long deadline = System.nanoTime() + Duration.ofSeconds(60).toNanos();
        int sent = 0;
        while (sent < 3 && System.nanoTime() < deadline) {
            sent += publisher.publishBatch();
        }
        assertThat(sent).isEqualTo(3);

        List<ConsumerRecord<String, String>> records = readAtLeast(topic, 3);
        List<String> firstSeen = new ArrayList<>();
        for (ConsumerRecord<String, String> r : records) {
            String id = header(r, MessageHeaderNames.MESSAGE_ID);
            if (!firstSeen.contains(id)) {
                firstSeen.add(id);
            }
        }
        assertThat(firstSeen).containsExactlyElementsOf(ids.stream().map(UUID::toString).toList());
    }

    // A record over the producer's max.request.size (1 MB) fails inside send() itself, like a send that
    // times out waiting for metadata. The rows before it are still marked sent; the rows after it are
    // not even sent, so they cannot overtake it.
    @Test
    void publishBatch_sendFails_marksTheRowsBeforeItSent_andSendsNothingAfterIt() {
        String topic = "test-events-" + UUID.randomUUID();
        createTopic(topic);
        List<UUID> ids = new ArrayList<>();
        tx.executeWithoutResult(status -> {
            ids.add(outbox.append(topic, "o-4", "Small", Map.of("n", 0)));
            ids.add(outbox.append(topic, "o-4", "Huge", Map.of("blob", "x".repeat(2 * 1024 * 1024))));
            ids.add(outbox.append(topic, "o-4", "Small", Map.of("n", 2)));
        });

        assertThat(publisher.publishBatch()).isEqualTo(1);

        assertThat(jdbc.queryForList("SELECT id FROM outbox WHERE sent_at IS NOT NULL", UUID.class))
                .containsExactly(ids.get(0));
        assertThat(readAtLeast(topic, 1)).extracting(r -> header(r, MessageHeaderNames.MESSAGE_ID))
                .containsOnly(ids.get(0).toString());
    }

    @Test
    void publishBatch_whileAnotherTransactionHoldsTheLock_sendsNothing() throws Exception {
        String topic = "test-events-" + UUID.randomUUID();
        createTopic(topic);
        appendThree(topic, "o-3");

        CountDownLatch locked = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        CompletableFuture<Void> holder = CompletableFuture.runAsync(() -> tx.executeWithoutResult(status -> {
            jdbc.queryForObject("SELECT pg_advisory_xact_lock(?)", Object.class, OutboxPublisher.OUTBOX_LOCK_KEY);
            locked.countDown();
            try {
                release.await(30, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }));
        try {
            assertThat(locked.await(30, TimeUnit.SECONDS)).isTrue();
            assertThat(publisher.publishBatch()).isZero();
        } finally {
            release.countDown();
            holder.get(30, TimeUnit.SECONDS);
        }
        assertThat(publisher.publishBatch()).isEqualTo(3);
    }

    @Test
    void deleteSentBefore_removesOnlyOldSentRows() {
        UUID oldSent = insertRaw(Instant.now().minus(Duration.ofHours(48)));
        UUID recentSent = insertRaw(Instant.now().minus(Duration.ofHours(1)));
        UUID unsent = insertRaw(null);

        int deleted = cleanup.deleteSentBefore(Instant.now().minus(Duration.ofHours(24)));

        assertThat(deleted).isEqualTo(1);
        List<UUID> left = jdbc.queryForList("SELECT id FROM outbox", UUID.class);
        assertThat(left).containsExactlyInAnyOrder(recentSent, unsent).doesNotContain(oldSent);
    }

    @Test
    void publishBatch_tracedRow_sendsTraceparentOfTheSameTrace() {
        String topic = "test-events-" + UUID.randomUUID();
        createTopic(topic);
        tx.executeWithoutResult(status -> outbox.append(topic, "o-5", "Type0", Map.of("n", 0), TRACED));
        Instant created = jdbc.queryForObject("SELECT created_at FROM outbox", Timestamp.class).toInstant();

        assertThat(publisher.publishBatch()).isEqualTo(1);

        ConsumerRecord<String, String> record = readAtLeast(topic, 1).get(0);
        assertThat(header(record, TraceContexts.TRACEPARENT)).contains(TRACE_ID);
        await().atMost(30, TimeUnit.SECONDS).until(() -> !outboxSpans().isEmpty());
        SpanData span = outboxSpans().get(0);
        assertThat(span.getName()).isEqualTo("outbox Type0");
        assertThat(span.getKind()).isEqualTo(SpanKind.PRODUCER);
        assertThat(span.getTraceId()).isEqualTo(TRACE_ID);
        assertThat(Math.abs(Duration.between(created, Instant.ofEpochSecond(0,
                span.getStartEpochNanos())).toNanos())).isLessThan(Duration.ofMillis(1).toNanos());
    }

    @Test
    void publishBatch_untracedRow_hasNoTraceparentHeader() {
        String topic = "test-events-" + UUID.randomUUID();
        createTopic(topic);
        tx.executeWithoutResult(status -> outbox.append(topic, "o-6", "Type0", Map.of("n", 0), null));

        assertThat(publisher.publishBatch()).isEqualTo(1);

        assertThat(readAtLeast(topic, 1).get(0).headers().lastHeader(TraceContexts.TRACEPARENT)).isNull();
    }

    @Test
    void publishBatch_notAcknowledged_exportsNoSpan() {
        String topic = "test-events-" + UUID.randomUUID();
        createTopic(topic);
        tx.executeWithoutResult(status -> outbox.append(topic, "o-7", "Type0", Map.of("n", 0), TRACED));

        kafka.getDockerClient().pauseContainerCmd(kafka.getContainerId()).exec();
        try {
            assertThat(publisher.publishBatch()).isZero();
        } finally {
            kafka.getDockerClient().unpauseContainerCmd(kafka.getContainerId()).exec();
        }
        // Spans are exported in batches, so give an unwanted one time to arrive.
        await().during(Duration.ofSeconds(3)).atMost(10, TimeUnit.SECONDS).until(() -> outboxSpans().isEmpty());

        long deadline = System.nanoTime() + Duration.ofSeconds(60).toNanos();
        int sent = 0;
        while (sent < 1 && System.nanoTime() < deadline) {
            sent += publisher.publishBatch();
        }
        assertThat(sent).isEqualTo(1);
        await().atMost(30, TimeUnit.SECONDS).until(() -> outboxSpans().size() == 1);
        await().during(Duration.ofSeconds(2)).atMost(10, TimeUnit.SECONDS).until(() -> outboxSpans().size() == 1);
    }

    @Test
    void metrics_reportUnsentRowsAndTheAgeOfTheOldest() {
        String topic = "test-events-" + UUID.randomUUID();
        createTopic(topic);
        jdbc.update("INSERT INTO outbox (id, aggregatetype, aggregateid, type, payload, created_at) "
                + "VALUES (?, ?, 'k', 'T', '{}'::jsonb, now() - interval '60 seconds')", UUID.randomUUID(), topic);
        tx.executeWithoutResult(status -> outbox.append(topic, "k", "T", Map.of("n", 1)));

        assertThat(meters.get("marketplace.outbox.unsent").gauge().value()).isEqualTo(2.0);
        assertThat(meters.get("marketplace.outbox.oldest.age").gauge().value()).isBetween(60.0, 70.0);

        assertThat(publisher.publishBatch()).isEqualTo(2);

        assertThat(meters.get("marketplace.outbox.unsent").gauge().value()).isEqualTo(0.0);
        assertThat(meters.get("marketplace.outbox.oldest.age").gauge().value()).isEqualTo(0.0);
    }

    private List<SpanData> outboxSpans() {
        return spans.getFinishedSpanItems().stream().filter(s -> s.getName().startsWith("outbox ")).toList();
    }

    private UUID insertRaw(Instant sentAt) {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO outbox (id, aggregatetype, aggregateid, type, payload, sent_at) "
                        + "VALUES (?, 'test-events', 'k', 'T', '{}'::jsonb, ?)",
                id, sentAt == null ? null : Timestamp.from(sentAt));
        return id;
    }

    private List<UUID> appendThree(String topic, String key) {
        List<UUID> ids = new ArrayList<>();
        tx.executeWithoutResult(status -> {
            for (int i = 0; i < 3; i++) {
                ids.add(outbox.append(topic, key, "Type" + i, Map.of("n", i)));
            }
        });
        return ids;
    }

    private void createTopic(String topic) {
        try (var admin = org.apache.kafka.clients.admin.AdminClient.create(
                Map.<String, Object>of("bootstrap.servers", kafka.getBootstrapServers()))) {
            admin.createTopics(List.of(new org.apache.kafka.clients.admin.NewTopic(topic, 1, (short) 1)))
                    .all().get(30, TimeUnit.SECONDS);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private List<ConsumerRecord<String, String>> readAtLeast(String topic, int min) {
        Map<String, Object> props = new LinkedHashMap<>();
        props.put("bootstrap.servers", kafka.getBootstrapServers());
        props.put("group.id", "g-" + UUID.randomUUID());
        props.put("auto.offset.reset", "earliest");
        try (Consumer<String, String> consumer = new DefaultKafkaConsumerFactory<>(
                props, new StringDeserializer(), new StringDeserializer()).createConsumer()) {
            consumer.subscribe(List.of(topic));
            List<ConsumerRecord<String, String>> out = new ArrayList<>();
            long deadline = System.nanoTime() + Duration.ofSeconds(30).toNanos();
            while (out.size() < min && System.nanoTime() < deadline) {
                KafkaTestUtils.getRecords(consumer, Duration.ofSeconds(2)).forEach(out::add);
            }
            // Drain any duplicates that are already on the topic.
            KafkaTestUtils.getRecords(consumer, Duration.ofSeconds(1)).forEach(out::add);
            return out;
        }
    }

    private static String header(ConsumerRecord<?, ?> r, String name) {
        Header h = r.headers().lastHeader(name);
        return h == null ? null : new String(h.value(), StandardCharsets.UTF_8);
    }
}
