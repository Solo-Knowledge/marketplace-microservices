package com.marketplace.payment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import com.marketplace.common.messaging.MessageHeaderNames;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.header.internals.RecordHeader;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.core.DefaultKafkaConsumerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.test.utils.KafkaTestUtils;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.testcontainers.kafka.KafkaContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

// The runner polls once an hour, so the tests decide when it runs.
@SpringBootTest(properties = {
        "marketplace.payment.poll-interval=1h",
        "marketplace.kafka.retry-interval=100ms"
})
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class PaymentAttemptTests {

    @Autowired
    KafkaTemplate<String, String> kafkaTemplate;

    @Autowired
    KafkaContainer kafka;

    @Autowired
    JdbcTemplate jdbcTemplate;

    @Autowired
    AttemptRunner runner;

    @Autowired
    JsonMapper json;

    @Autowired
    MockMvcTester mvc;

    @MockitoSpyBean
    FakeWallet wallet;

    final UUID attemptId = UUID.randomUUID();
    final UUID orderId = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        // Ids are random, so what other tests left on the topics cannot be mistaken for this test's.
        jdbcTemplate.execute("TRUNCATE payment_attempts");
    }

    @Test
    void chargePayment_recordsPendingAttempt_withoutCallingTheWallet() {
        send(UUID.randomUUID(), "ChargePayment", charge(attemptId, orderId, "buyer-1", "25.00"));

        await().atMost(30, TimeUnit.SECONDS).until(() -> attemptRows(attemptId) == 1);

        var row = jdbcTemplate.queryForMap("SELECT * FROM payment_attempts WHERE id = ?", attemptId);
        assertThat(row).containsEntry("status", "PENDING").containsEntry("tries", 0)
                .containsEntry("order_id", orderId).containsEntry("buyer_id", "buyer-1");
        assertThat((BigDecimal) row.get("amount")).isEqualByComparingTo("25.00");
        verifyNoInteractions(wallet);
    }

    @Test
    void dueAttempt_succeeds_andPublishesPaymentSucceeded() {
        send(UUID.randomUUID(), "ChargePayment", charge(attemptId, orderId, "buyer-1", "25.00"));
        await().atMost(30, TimeUnit.SECONDS).until(() -> attemptRows(attemptId) == 1);

        assertThat(runner.runDue()).isEqualTo(1);

        assertThat(status(attemptId)).isEqualTo("SUCCEEDED");
        var events = eventsFor(orderId, 1);
        assertThat(events).hasSize(1);
        assertThat(events.get(0).type()).isEqualTo("PaymentSucceeded");
        assertThat(events.get(0).body().get("attemptId").asString()).isEqualTo(attemptId.toString());
        assertThat(events.get(0).body().get("orderId").asString()).isEqualTo(orderId.toString());
    }

    @Test
    void dueAttempt_over10000_failsWithInsufficientFunds_andPublishesPaymentFailed() {
        send(UUID.randomUUID(), "ChargePayment", charge(attemptId, orderId, "buyer-1", "10000.01"));
        await().atMost(30, TimeUnit.SECONDS).until(() -> attemptRows(attemptId) == 1);

        assertThat(runner.runDue()).isEqualTo(1);

        var row = jdbcTemplate.queryForMap("SELECT status, failure_reason FROM payment_attempts WHERE id = ?",
                attemptId);
        assertThat(row).containsEntry("status", "FAILED").containsEntry("failure_reason", "INSUFFICIENT_FUNDS");
        var events = eventsFor(orderId, 1);
        assertThat(events).hasSize(1);
        assertThat(events.get(0).type()).isEqualTo("PaymentFailed");
        assertThat(events.get(0).body().get("attemptId").asString()).isEqualTo(attemptId.toString());
        assertThat(events.get(0).body().get("reason").asString()).isEqualTo("INSUFFICIENT_FUNDS");
    }

    @Test
    void exactly10000_succeeds() {
        send(UUID.randomUUID(), "ChargePayment", charge(attemptId, orderId, "buyer-1", "10000.00"));
        await().atMost(30, TimeUnit.SECONDS).until(() -> attemptRows(attemptId) == 1);

        runner.runDue();

        assertThat(status(attemptId)).isEqualTo("SUCCEEDED");
    }

    @Test
    void sameAttemptIdUnderNewMessageId_afterItWasCharged_chargesOnce() {
        var first = UUID.randomUUID();
        var second = UUID.randomUUID();
        var payload = charge(attemptId, orderId, "buyer-1", "25.00");
        send(first, "ChargePayment", payload);
        await().atMost(30, TimeUnit.SECONDS).until(() -> attemptRows(attemptId) == 1);
        runner.runDue();
        assertThat(status(attemptId)).isEqualTo("SUCCEEDED");

        // The saga repeats the command under a new message id after the attempt was settled.
        send(second, "ChargePayment", payload);
        await().atMost(30, TimeUnit.SECONDS).until(() -> processedRows(second) == 1);
        runner.runDue();

        assertThat(status(attemptId)).isEqualTo("SUCCEEDED");
        assertThat(attemptRows(attemptId)).isEqualTo(1);
        verify(wallet, times(1)).debit(any(), any(), any());
        assertThat(eventsFor(orderId, 1)).hasSize(1);
    }

    @Test
    void sameMessageTwice_recordsOnce() {
        var messageId = UUID.randomUUID();
        var payload = charge(attemptId, orderId, "buyer-1", "25.00");
        send(messageId, "ChargePayment", payload);
        send(messageId, "ChargePayment", payload);
        // A marker sent after the duplicate: once it is processed, the duplicate has been seen.
        var marker = UUID.randomUUID();
        send(UUID.randomUUID(), "ChargePayment", charge(marker, marker, "buyer-2", "1.00"));
        await().atMost(30, TimeUnit.SECONDS).until(() -> attemptRows(marker) == 1);

        assertThat(attemptRows(attemptId)).isEqualTo(1);
        assertThat(processedRows(messageId)).isEqualTo(1);
    }

    @Test
    void attemptWhoseLeaseExpired_isCalledAgainWithTheSameAttemptId() {
        // A runner took the attempt (tries = 1) and died; its lease is over.
        jdbcTemplate.update("""
                INSERT INTO payment_attempts (id, order_id, buyer_id, amount, status, tries, next_try_at,
                                              created_at, updated_at)
                VALUES (?, ?, 'buyer-1', 25.00, 'PENDING', 1, now() - interval '1 minute', now(), now())
                """, attemptId, orderId);

        assertThat(runner.runDue()).isEqualTo(1);

        verify(wallet).debit("buyer-1", attemptId, new BigDecimal("25.00"));
        assertThat(status(attemptId)).isEqualTo("SUCCEEDED");
        assertThat(jdbcTemplate.queryForObject("SELECT tries FROM payment_attempts WHERE id = ?", Integer.class,
                attemptId)).isEqualTo(2);
    }

    @Test
    void attemptWhoseWalletCallFailed_staysHiddenUntilTheLeaseEnds() {
        jdbcTemplate.update("""
                INSERT INTO payment_attempts (id, order_id, buyer_id, amount, status, tries, next_try_at,
                                              created_at, updated_at)
                VALUES (?, ?, 'buyer-1', 25.00, 'PENDING', 0, now(), now(), now())
                """, attemptId, orderId);
        doThrow(new IllegalStateException("wallet down")).when(wallet).debit(any(), any(), any());

        assertThat(runner.runDue()).isEqualTo(1);
        assertThat(runner.runDue()).isZero();

        assertThat(status(attemptId)).isEqualTo("PENDING");
        assertThat(jdbcTemplate.queryForObject(
                "SELECT next_try_at > now() + interval '30 seconds' FROM payment_attempts WHERE id = ?",
                Boolean.class, attemptId)).isTrue();
    }

    @Test
    void malformedCommand_goesToDlt() {
        send(UUID.randomUUID(), "ChargePayment", charge(attemptId, orderId, "buyer-1", "0"));

        assertThat(deadLettered(orderId)).hasSize(1);
        assertThat(attemptRows(attemptId)).isZero();
    }

    @Test
    void health_isOpen_andNothingElseIs() {
        assertThat(mvc.get().uri("/actuator/health")).hasStatusOk();
        assertThat(mvc.get().uri("/actuator/info")).hasStatus(403);
        assertThat(mvc.get().uri("/payments")).hasStatus(403);
    }

    // --- helpers

    record Event(String type, JsonNode body) {
    }

    private static String charge(UUID attempt, UUID order, String buyer, String amount) {
        return "{\"attemptId\":\"" + attempt + "\",\"orderId\":\"" + order + "\",\"buyerId\":\"" + buyer
                + "\",\"amount\":" + amount + "}";
    }

    private void send(UUID messageId, String type, String payload) {
        var order = json.readTree(payload).get("orderId").asString();
        var record = new ProducerRecord<>("payment-commands", order, payload);
        record.headers().add(new RecordHeader(MessageHeaderNames.MESSAGE_ID,
                messageId.toString().getBytes(StandardCharsets.UTF_8)));
        record.headers().add(new RecordHeader(MessageHeaderNames.MESSAGE_TYPE, type.getBytes(StandardCharsets.UTF_8)));
        kafkaTemplate.send(record).join();
    }

    private Integer attemptRows(UUID id) {
        return jdbcTemplate.queryForObject("SELECT count(*) FROM payment_attempts WHERE id = ?", Integer.class, id);
    }

    private Integer processedRows(UUID messageId) {
        return jdbcTemplate.queryForObject("SELECT count(*) FROM processed_messages WHERE message_id = ?",
                Integer.class, messageId);
    }

    private String status(UUID id) {
        return jdbcTemplate.queryForObject("SELECT status FROM payment_attempts WHERE id = ?", String.class, id);
    }

    /** Waits for {@code expected} events for the order, then lingers to catch extra ones. */
    private List<Event> eventsFor(UUID order, int expected) {
        return readTopic("payment-events", order.toString(), Duration.ofSeconds(30), expected).stream()
                .map(record -> new Event(
                        new String(record.headers().lastHeader(MessageHeaderNames.MESSAGE_TYPE).value(),
                                StandardCharsets.UTF_8),
                        json.readTree(record.value())))
                .toList();
    }

    private List<ConsumerRecord<String, String>> deadLettered(UUID order) {
        return readTopic("payment-commands-dlt", order.toString(), Duration.ofSeconds(30), 1);
    }

    private List<ConsumerRecord<String, String>> readTopic(String topic, String key, Duration wait, int expected) {
        Map<String, Object> props = new LinkedHashMap<>();
        props.put("bootstrap.servers", kafka.getBootstrapServers());
        props.put("group.id", "test-" + UUID.randomUUID());
        props.put("auto.offset.reset", "earliest");
        try (Consumer<String, String> consumer = new DefaultKafkaConsumerFactory<>(
                props, new StringDeserializer(), new StringDeserializer()).createConsumer()) {
            consumer.subscribe(List.of(topic));
            List<ConsumerRecord<String, String>> found = new ArrayList<>();
            long deadline = System.nanoTime() + wait.toNanos();
            while (found.size() < expected && System.nanoTime() < deadline) {
                KafkaTestUtils.getRecords(consumer, Duration.ofMillis(500)).forEach(record -> {
                    if (key.equals(record.key())) {
                        found.add(record);
                    }
                });
            }
            // Drain what is already there, to catch a duplicate.
            KafkaTestUtils.getRecords(consumer, Duration.ofSeconds(1)).forEach(record -> {
                if (key.equals(record.key())) {
                    found.add(record);
                }
            });
            return found;
        }
    }
}
