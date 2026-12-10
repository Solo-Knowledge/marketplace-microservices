package com.marketplace.common.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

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

import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.common.header.Header;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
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

@SpringBootTest
@Testcontainers
class OutboxTests {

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

    TransactionTemplate tx;

    @BeforeEach
    void setUp() {
        tx = new TransactionTemplate(txManager);
        jdbc.update("DELETE FROM outbox");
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
