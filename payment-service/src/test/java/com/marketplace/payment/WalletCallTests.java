package com.marketplace.payment;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.anyRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.anyUrl;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.equalToJson;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathMatching;
import static com.github.tomakehurst.wiremock.stubbing.Scenario.STARTED;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;
import static org.awaitility.Awaitility.await;

import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.http.Fault;
import com.github.tomakehurst.wiremock.verification.LoggedRequest;
import com.marketplace.common.messaging.MessageHeaderNames;
import io.micrometer.core.instrument.MeterRegistry;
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
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.core.DefaultKafkaConsumerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.test.utils.KafkaTestUtils;
import org.testcontainers.kafka.KafkaContainer;
import org.wiremock.spring.ConfigureWireMock;
import org.wiremock.spring.EnableWireMock;
import org.wiremock.spring.InjectWireMock;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

// The runner polls once an hour, so the tests decide when it runs. A short read timeout keeps the
// timeout test fast.
@SpringBootTest(properties = {
        "marketplace.payment.poll-interval=1h",
        "marketplace.kafka.retry-interval=100ms",
        "spring.http.serviceclient.wallet.read-timeout=500ms"
})
@EnableWireMock(@ConfigureWireMock(name = "wallet", baseUrlProperties = "spring.http.serviceclient.wallet.base-url"))
@Import(TestcontainersConfiguration.class)
class WalletCallTests {

    private static final String DEBITS = "/wallets/buyer-1/debits";

    static final String STORED = "{\"traceparent\":\"00-0af7651916cd43dd8448eb211c80319c-b7ad6b7169203331-01\"}";
    static final String TRACE_ID = "0af7651916cd43dd8448eb211c80319c";

    @InjectWireMock("wallet")
    WireMockServer wallet;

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
    MeterRegistry meters;

    final UUID attemptId = UUID.randomUUID();
    final UUID orderId = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        // Ids are random, so what other tests left on the topics cannot be mistaken for this test's.
        jdbcTemplate.execute("TRUNCATE payment_attempts");
    }

    @Test
    void walletSucceeds_attemptSucceeds_andPublishesPaymentSucceeded() {
        walletAnswers("SUCCEEDED");
        insertDueAttempt();

        assertThat(runner.runDue()).isEqualTo(1);

        assertThat(status()).isEqualTo("SUCCEEDED");
        var events = eventsFor(orderId, 1);
        assertThat(events).hasSize(1);
        assertThat(events.get(0).type()).isEqualTo("PaymentSucceeded");
        assertThat(events.get(0).body().get("attemptId").asString()).isEqualTo(attemptId.toString());
        assertThat(events.get(0).body().get("orderId").asString()).isEqualTo(orderId.toString());
    }

    @Test
    void walletSaysInsufficientFunds_attemptFails_andPublishesPaymentFailed() {
        walletAnswers("INSUFFICIENT_FUNDS");
        insertDueAttempt();

        runner.runDue();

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
    void apiKeyAndBodyAreSent() {
        walletAnswers("SUCCEEDED");
        insertDueAttempt();

        runner.runDue();

        wallet.verify(1, postRequestedFor(urlEqualTo(DEBITS))
                .withHeader("X-Api-Key", equalTo("wallet-dev-key"))
                .withRequestBody(equalToJson("{\"merchantTxnId\":\"" + attemptId + "\",\"amount\":25.00}")));
    }

    @Test
    void walletAnswersAfterTimeout_sameMerchantTxnIdResent_chargedOnce() {
        // The wallet debits on the first call but answers after the read timeout; then it answers at once.
        wallet.stubFor(post(DEBITS).inScenario("slow").whenScenarioStateIs(STARTED)
                .willReturn(answer("SUCCEEDED").withFixedDelay(1500)).willSetStateTo("answered"));
        wallet.stubFor(post(DEBITS).inScenario("slow").whenScenarioStateIs("answered")
                .willReturn(answer("SUCCEEDED")));
        insertDueAttempt();

        runner.runDue();

        assertThat(status()).isEqualTo("PENDING");
        assertThat(tries()).isEqualTo(1);
        assertThat(secondsUntilNextTry()).isBetween(0.5, 1.5);

        makeDue();
        runner.runDue();

        assertThat(status()).isEqualTo("SUCCEEDED");
        assertThat(tries()).isEqualTo(2);
        await().atMost(5, TimeUnit.SECONDS).until(() -> debitRequests().size() == 2);
        assertThat(debitRequests()).extracting(request -> json.readTree(request.getBodyAsString())
                .get("merchantTxnId").asString()).containsExactly(attemptId.toString(), attemptId.toString());
        var events = eventsFor(orderId, 1);
        assertThat(events).extracting(Event::type).containsExactly("PaymentSucceeded");
    }

    @Test
    void walletDown_isRetriedWithGrowingBackoff() {
        wallet.stubFor(post(DEBITS).willReturn(aResponse().withFault(Fault.CONNECTION_RESET_BY_PEER)));
        insertDueAttempt();

        for (double expected : new double[] {1, 2, 4}) {
            makeDue();
            runner.runDue();
            assertThat(secondsUntilNextTry()).isCloseTo(expected, within(0.5));
        }

        assertThat(status()).isEqualTo("PENDING");
        assertThat(tries()).isEqualTo(3);
        assertThat(outboxRows()).isZero();
    }

    @ParameterizedTest
    @ValueSource(ints = {500, 503, 401})
    void wallet500Or401_isRetried(int code) {
        wallet.stubFor(post(DEBITS).willReturn(aResponse().withStatus(code)));
        insertDueAttempt();

        runner.runDue();

        assertThat(status()).isEqualTo("PENDING");
        assertThat(tries()).isEqualTo(1);
        assertThat(outboxRows()).isZero();
    }

    @Test
    void wallet409_needsReview_andPublishesNothing() {
        wallet.stubFor(post(DEBITS).willReturn(aResponse().withStatus(409)
                .withHeader("Content-Type", "application/problem+json")
                .withBody("{\"status\":409,\"detail\":\"merchantTxnId reused with another amount\"}")));
        insertDueAttempt();

        runner.runDue();

        assertThat(status()).isEqualTo("NEEDS_REVIEW");
        assertThat(outboxRows()).isZero();

        makeDue();
        runner.runDue();
        assertThat(debitRequests()).hasSize(1);
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "{\"merchantTxnId\":\"x\",\"status\":\"MAYBE\"} | NEEDS_REVIEW",
            // A proxy's error page, say: the wallet may still answer, and asking again is safe.
            "not json                                       | PENDING"
    })
    void walletAnswersUnknownStatus_needsReview(String body, String expected) {
        wallet.stubFor(post(DEBITS).willReturn(aResponse().withStatus(200)
                .withHeader("Content-Type", "application/json").withBody(body)));
        insertDueAttempt();

        runner.runDue();

        assertThat(status()).isEqualTo(expected);
        assertThat(outboxRows()).isZero();
    }

    @Test
    void backoff_isCappedAt30s_evenAfterManyTries() {
        Duration max = Duration.ofSeconds(30);
        assertThat(AttemptRunner.backoff(1, max)).isEqualTo(Duration.ofSeconds(1));
        assertThat(AttemptRunner.backoff(2, max)).isEqualTo(Duration.ofSeconds(2));
        assertThat(AttemptRunner.backoff(3, max)).isEqualTo(Duration.ofSeconds(4));
        assertThat(AttemptRunner.backoff(5, max)).isEqualTo(Duration.ofSeconds(16));
        assertThat(AttemptRunner.backoff(6, max)).isEqualTo(max);
        assertThat(AttemptRunner.backoff(1000, max)).isEqualTo(max);
        assertThat(AttemptRunner.backoff(Integer.MAX_VALUE, max)).isEqualTo(max);
    }

    @Test
    void settle_twice_publishesOnce() {
        insertDueAttempt();

        assertThat(runner.settle(attemptId, new WalletAnswer.Succeeded())).isTrue();
        assertThat(runner.settle(attemptId, new WalletAnswer.Succeeded())).isFalse();

        assertThat(status()).isEqualTo("SUCCEEDED");
        assertThat(eventsFor(orderId, 1)).extracting(Event::type).containsExactly("PaymentSucceeded");
    }

    @Test
    void sameAttemptIdUnderNewMessageId_afterItWasCharged_chargesOnce() {
        walletAnswers("SUCCEEDED");
        var first = UUID.randomUUID();
        var second = UUID.randomUUID();
        var payload = charge(attemptId, orderId, "buyer-1", "25.00");
        send(first, payload);
        await().atMost(30, TimeUnit.SECONDS).until(() -> attemptRows() == 1);
        runner.runDue();
        assertThat(status()).isEqualTo("SUCCEEDED");

        // The saga repeats the command under a new message id after the attempt was settled.
        send(second, payload);
        await().atMost(30, TimeUnit.SECONDS).until(() -> processedRows(second) == 1);
        runner.runDue();

        assertThat(status()).isEqualTo("SUCCEEDED");
        assertThat(attemptRows()).isEqualTo(1);
        assertThat(debitRequests()).hasSize(1);
        assertThat(eventsFor(orderId, 1)).hasSize(1);
    }

    @Test
    void attemptWhoseLeaseExpired_isCalledAgainWithTheSameAttemptId() {
        walletAnswers("SUCCEEDED");
        // A runner took the attempt (tries = 1) and died; its lease is over.
        jdbcTemplate.update("""
                INSERT INTO payment_attempts (id, order_id, buyer_id, amount, status, tries, next_try_at,
                                              created_at, updated_at)
                VALUES (?, ?, 'buyer-1', 25.00, 'PENDING', 1, now() - interval '1 minute', now(), now())
                """, attemptId, orderId);

        assertThat(runner.runDue()).isEqualTo(1);

        wallet.verify(1, postRequestedFor(urlEqualTo(DEBITS))
                .withRequestBody(equalToJson("{\"merchantTxnId\":\"" + attemptId + "\",\"amount\":25.00}")));
        assertThat(status()).isEqualTo("SUCCEEDED");
        assertThat(tries()).isEqualTo(2);
    }

    @Test
    void charge_callsTheWalletAndAnswersInTheTraceOfTheCommand() {
        walletAnswers("SUCCEEDED");
        var messageId = UUID.randomUUID();
        send(messageId, charge(attemptId, orderId, "buyer-1", "25.00"),
                "00-" + TRACE_ID + "-b7ad6b7169203331-01");
        await().atMost(30, TimeUnit.SECONDS).until(() -> attemptRows() == 1);

        assertThat(jdbcTemplate.queryForObject("SELECT trace_context FROM payment_attempts WHERE id = ?",
                String.class, attemptId)).contains(TRACE_ID);

        assertThat(runner.runDue()).isEqualTo(1);

        assertThat(status()).isEqualTo("SUCCEEDED");
        assertThat(debitRequests()).singleElement()
                .satisfies(request -> assertThat(request.getHeader("traceparent")).contains(TRACE_ID));
        assertThat(outboxTraceContext("PaymentSucceeded")).contains(TRACE_ID);
    }

    @Test
    void walletDownThenUp_everyTryIsInTheSameTrace() {
        wallet.stubFor(post(DEBITS).inScenario("down").whenScenarioStateIs(STARTED)
                .willReturn(aResponse().withFault(Fault.CONNECTION_RESET_BY_PEER)).willSetStateTo("up"));
        wallet.stubFor(post(DEBITS).inScenario("down").whenScenarioStateIs("up")
                .willReturn(answer("SUCCEEDED")));
        insertDueAttempt(STORED);

        runner.runDue();
        assertThat(status()).isEqualTo("PENDING");
        makeDue();
        runner.runDue();

        assertThat(status()).isEqualTo("SUCCEEDED");
        assertThat(debitRequests()).hasSize(2)
                .allSatisfy(request -> assertThat(request.getHeader("traceparent")).contains(TRACE_ID));
    }

    @Test
    void attemptWithoutTrace_isStillCharged() {
        walletAnswers("SUCCEEDED");
        insertDueAttempt(null);

        assertThat(runner.runDue()).isEqualTo(1);

        assertThat(status()).isEqualTo("SUCCEEDED");
        assertThat(debitRequests()).hasSize(1);
    }

    @Test
    void openAttempts_areReportedByStatus() {
        insertDueAttempt();
        jdbcTemplate.update("""
                INSERT INTO payment_attempts (id, order_id, buyer_id, amount, status, tries, next_try_at,
                                              created_at, updated_at)
                VALUES (?, ?, 'buyer-1', 25.00, 'NEEDS_REVIEW', 1, now(), now(), now())
                """, UUID.randomUUID(), UUID.randomUUID());

        assertThat(meters.get("marketplace.payments.open").tag("status", "PENDING").gauge().value()).isEqualTo(1.0);
        assertThat(meters.get("marketplace.payments.open").tag("status", "NEEDS_REVIEW").gauge().value())
                .isEqualTo(1.0);
    }

    // --- helpers

    record Event(String type, JsonNode body) {
    }

    private void walletAnswers(String status) {
        wallet.stubFor(post(urlPathMatching("/wallets/[^/]+/debits")).willReturn(answer(status)));
    }

    private com.github.tomakehurst.wiremock.client.ResponseDefinitionBuilder answer(String status) {
        return okJson("{\"merchantTxnId\":\"" + attemptId + "\",\"status\":\"" + status + "\"}");
    }

    private void insertDueAttempt() {
        insertDueAttempt(null);
    }

    private void insertDueAttempt(String traceContext) {
        jdbcTemplate.update("""
                INSERT INTO payment_attempts (id, order_id, buyer_id, amount, status, tries, next_try_at,
                                              created_at, updated_at, trace_context)
                VALUES (?, ?, 'buyer-1', 25.00, 'PENDING', 0, now(), now(), now(), ?)
                """, attemptId, orderId, traceContext);
    }

    private String outboxTraceContext(String type) {
        return jdbcTemplate.queryForObject("SELECT tracingspancontext FROM outbox WHERE aggregateid = ? AND type = ?",
                String.class, orderId.toString(), type);
    }

    private void makeDue() {
        jdbcTemplate.update("UPDATE payment_attempts SET next_try_at = now() WHERE id = ?", attemptId);
    }

    private List<LoggedRequest> debitRequests() {
        return wallet.findAll(anyRequestedFor(anyUrl()));
    }

    private String status() {
        return jdbcTemplate.queryForObject("SELECT status FROM payment_attempts WHERE id = ?", String.class,
                attemptId);
    }

    private Integer tries() {
        return jdbcTemplate.queryForObject("SELECT tries FROM payment_attempts WHERE id = ?", Integer.class,
                attemptId);
    }

    private double secondsUntilNextTry() {
        return jdbcTemplate.queryForObject(
                "SELECT EXTRACT(EPOCH FROM next_try_at - now())::float8 FROM payment_attempts WHERE id = ?",
                Double.class, attemptId);
    }

    private Integer outboxRows() {
        return jdbcTemplate.queryForObject("SELECT count(*) FROM outbox WHERE aggregateid = ?", Integer.class,
                orderId.toString());
    }

    private Integer attemptRows() {
        return jdbcTemplate.queryForObject("SELECT count(*) FROM payment_attempts WHERE id = ?", Integer.class,
                attemptId);
    }

    private Integer processedRows(UUID messageId) {
        return jdbcTemplate.queryForObject("SELECT count(*) FROM processed_messages WHERE message_id = ?",
                Integer.class, messageId);
    }

    private static String charge(UUID attempt, UUID order, String buyer, String amount) {
        return "{\"attemptId\":\"" + attempt + "\",\"orderId\":\"" + order + "\",\"buyerId\":\"" + buyer
                + "\",\"amount\":" + amount + "}";
    }

    private void send(UUID messageId, String payload) {
        send(messageId, payload, null);
    }

    private void send(UUID messageId, String payload, String traceparent) {
        var record = new ProducerRecord<>("payment-commands", orderId.toString(), payload);
        record.headers().add(new RecordHeader(MessageHeaderNames.MESSAGE_ID,
                messageId.toString().getBytes(StandardCharsets.UTF_8)));
        record.headers().add(new RecordHeader(MessageHeaderNames.MESSAGE_TYPE,
                "ChargePayment".getBytes(StandardCharsets.UTF_8)));
        if (traceparent != null) {
            record.headers().add(new RecordHeader("traceparent", traceparent.getBytes(StandardCharsets.UTF_8)));
        }
        kafkaTemplate.send(record).join();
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
