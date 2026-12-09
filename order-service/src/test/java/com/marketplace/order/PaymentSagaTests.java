package com.marketplace.order;

import static com.marketplace.order.TestUsers.buyer;
import static com.marketplace.order.TestUsers.seller;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.http.MediaType.APPLICATION_PROBLEM_JSON;

import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.test.web.servlet.assertj.MockMvcTester;

/** The buyer starts a payment attempt; payment-service's results come in on {@code payment-events}. */
@SpringBootTest(properties = "marketplace.order.deadline-check-interval=1h")
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class PaymentSagaTests {

    @Autowired
    MockMvcTester mvc;

    @Autowired
    KafkaTemplate<String, String> kafkaTemplate;

    @Autowired
    JdbcTemplate jdbcTemplate;

    Orders orders;
    PaymentEvents payments;
    UUID shopId = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        orders = new Orders(jdbcTemplate);
        orders.clean();
        payments = new PaymentEvents(kafkaTemplate);
    }

    @Test
    void pay_reserved_returns202_movesToPaying_writesChargePaymentAndOrderPaymentStarted() {
        var orderId = reserved("now() + interval '10 minutes'");

        var result = mvc.post().uri("/api/orders/{id}/pay", orderId).with(buyer("b1")).exchange();

        assertThat(result).hasStatus(HttpStatus.ACCEPTED);
        assertThat(result).bodyJson().extractingPath("$.status").isEqualTo("PAYING");
        assertThat(status(orderId)).isEqualTo("PAYING");
        var attemptId = attemptId(orderId);
        assertThat(attemptId).isNotNull();
        var charge = orders.outbox("ChargePayment");
        assertThat(charge).hasSize(1);
        assertThat(charge.get(0).topic()).isEqualTo("payment-commands");
        assertThat(charge.get(0).key()).isEqualTo(orderId.toString());
        assertThat(charge.get(0).<String>read("$.attemptId")).isEqualTo(attemptId.toString());
        assertThat(charge.get(0).<String>read("$.orderId")).isEqualTo(orderId.toString());
        assertThat(charge.get(0).<String>read("$.buyerId")).isEqualTo("b1");
        assertThat(charge.get(0).<Number>read("$.amount").doubleValue()).isEqualTo(10.00);
        var started = orders.outbox("OrderPaymentStarted");
        assertThat(started).hasSize(1);
        assertThat(started.get(0).topic()).isEqualTo("order-events");
        assertThat(started.get(0).<String>read("$.status")).isEqualTo("PAYING");
        assertThat(started.get(0).<String>read("$.paymentAttemptId")).isEqualTo(attemptId.toString());
    }

    @Test
    void payTwice_startsOneAttempt() {
        var orderId = reserved("now() + interval '10 minutes'");
        mvc.post().uri("/api/orders/{id}/pay", orderId).with(buyer("b1")).exchange();
        var attemptId = attemptId(orderId);
        var outboxBefore = orders.outbox().size();

        var second = mvc.post().uri("/api/orders/{id}/pay", orderId).with(buyer("b1")).exchange();

        assertThat(second).hasStatus(HttpStatus.ACCEPTED);
        assertThat(second).bodyJson().extractingPath("$.status").isEqualTo("PAYING");
        assertThat(attemptId(orderId)).isEqualTo(attemptId);
        assertThat(orders.outbox("ChargePayment")).hasSize(1);
        assertThat(orders.outbox()).hasSize(outboxBefore).hasSize(2);
    }

    @Test
    void payTwiceConcurrently_startsOneAttempt_bothGet202() throws Exception {
        var orderId = reserved("now() + interval '10 minutes'");
        var ready = new CountDownLatch(2);
        var go = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var calls = List.of(1, 2).stream().map(i -> pool.submit(() -> {
                ready.countDown();
                go.await();
                return mvc.post().uri("/api/orders/{id}/pay", orderId).with(buyer("b1")).exchange().getResponse()
                        .getStatus();
            })).toList();
            ready.await();
            go.countDown();
            for (var call : calls) {
                assertThat(call.get(30, TimeUnit.SECONDS)).isEqualTo(202);
            }
        }

        assertThat(status(orderId)).isEqualTo("PAYING");
        assertThat(orders.outbox("ChargePayment")).hasSize(1);
        assertThat(orders.outbox("OrderPaymentStarted")).hasSize(1);
    }

    @Test
    void pay_afterDeadline_returns409_andWritesNothing() {
        var orderId = reserved("now() - interval '1 minute'");

        var result = mvc.post().uri("/api/orders/{id}/pay", orderId).with(buyer("b1")).exchange();

        assertThat(result).hasStatus(HttpStatus.CONFLICT).hasContentTypeCompatibleWith(APPLICATION_PROBLEM_JSON);
        assertThat(result).bodyJson().extractingPath("$.detail").isEqualTo("The payment deadline has passed");
        assertThat(status(orderId)).isEqualTo("RESERVED");
        assertThat(orders.outbox()).isEmpty();
    }

    @Test
    void pay_pendingOrder_returns409() {
        var orderId = orders.insert("b1", shopId, "s1", OrderStatus.PENDING);

        var result = mvc.post().uri("/api/orders/{id}/pay", orderId).with(buyer("b1")).exchange();

        assertThat(result).hasStatus(HttpStatus.CONFLICT).hasContentTypeCompatibleWith(APPLICATION_PROBLEM_JSON);
        assertThat(status(orderId)).isEqualTo("PENDING");
        assertThat(orders.outbox()).isEmpty();
    }

    @Test
    void pay_someoneElsesOrder_returns404() {
        var orderId = reserved("now() + interval '10 minutes'");

        var result = mvc.post().uri("/api/orders/{id}/pay", orderId).with(buyer("b2")).exchange();

        assertThat(result).hasStatus(HttpStatus.NOT_FOUND).hasContentTypeCompatibleWith(APPLICATION_PROBLEM_JSON);
        assertThat(status(orderId)).isEqualTo("RESERVED");
        assertThat(orders.outbox()).isEmpty();
    }

    @Test
    void pay_asSeller_returns403() {
        var orderId = reserved("now() + interval '10 minutes'");

        var result = mvc.post().uri("/api/orders/{id}/pay", orderId).with(seller("s1")).exchange();

        assertThat(result).hasStatus(HttpStatus.FORBIDDEN);
    }

    @Test
    void pay_withoutToken_returns401() {
        var result = mvc.post().uri("/api/orders/{id}/pay", UUID.randomUUID()).exchange();

        assertThat(result).hasStatus(HttpStatus.UNAUTHORIZED);
    }

    @Test
    void paymentSucceeded_movesToPaid_andWritesCommitStockInTheSameTransaction() {   // M2
        var orderId = paying("now() + interval '10 minutes'");
        var attemptId = attemptId(orderId);

        var messageId = payments.succeeded(orderId, attemptId);
        await().atMost(30, TimeUnit.SECONDS).until(() -> status(orderId).equals("PAID"));

        // The order, the command and the event are committed together with the mark of the message.
        var commit = orders.outbox("CommitStock");
        assertThat(commit).hasSize(1);
        assertThat(commit.get(0).topic()).isEqualTo("inventory-commands");
        assertThat(commit.get(0).key()).isEqualTo(orderId.toString());
        assertThat(commit.get(0).<String>read("$.orderId")).isEqualTo(orderId.toString());
        var paid = orders.outbox("OrderPaid");
        assertThat(paid).hasSize(1);
        assertThat(paid.get(0).<String>read("$.status")).isEqualTo("PAID");
        assertThat(processedRows(messageId)).isEqualTo(1);
    }

    @Test
    void paymentFailed_beforeDeadline_returnsToReservedWithFailure_andPublishesOrderPaymentFailed() {
        var orderId = paying("now() + interval '10 minutes'");

        payments.failed(orderId, attemptId(orderId), "INSUFFICIENT_FUNDS");
        await().atMost(30, TimeUnit.SECONDS).until(() -> status(orderId).equals("RESERVED"));

        assertThat(jdbcTemplate.queryForObject("SELECT payment_failure FROM orders WHERE id = ?", String.class,
                orderId)).isEqualTo("INSUFFICIENT_FUNDS");
        var failed = orders.outbox("OrderPaymentFailed");
        assertThat(failed).hasSize(1);
        assertThat(failed.get(0).topic()).isEqualTo("order-events");
        assertThat(failed.get(0).<String>read("$.status")).isEqualTo("RESERVED");
        assertThat(failed.get(0).<String>read("$.paymentFailure")).isEqualTo("INSUFFICIENT_FUNDS");
        assertThat(orders.outbox("ReleaseStock")).isEmpty();
        assertThat(orders.outbox("OrderCancelled")).isEmpty();
    }

    @Test
    void paymentFailed_afterDeadline_cancelsAsExpired_andWritesReleaseStock() {   // M3
        var orderId = paying("now() - interval '1 minute'");

        payments.failed(orderId, attemptId(orderId), "INSUFFICIENT_FUNDS");
        await().atMost(30, TimeUnit.SECONDS).until(() -> status(orderId).equals("CANCELLED"));

        assertThat(jdbcTemplate.queryForObject("SELECT cancel_reason FROM orders WHERE id = ?", String.class,
                orderId)).isEqualTo("PAYMENT_EXPIRED");
        var release = orders.outbox("ReleaseStock");
        assertThat(release).hasSize(1);
        assertThat(release.get(0).topic()).isEqualTo("inventory-commands");
        assertThat(release.get(0).<String>read("$.orderId")).isEqualTo(orderId.toString());
        var cancelled = orders.outbox("OrderCancelled");
        assertThat(cancelled).hasSize(1);
        assertThat(cancelled.get(0).<String>read("$.cancelReason")).isEqualTo("PAYMENT_EXPIRED");
        assertThat(orders.outbox("OrderPaymentFailed")).isEmpty();
    }

    @Test
    void stalePaymentResult_isIgnored() {   // K6
        var orderId = paying("now() + interval '10 minutes'");
        var staleResult = payments.failed(orderId, UUID.randomUUID(), "INSUFFICIENT_FUNDS");

        await().atMost(30, TimeUnit.SECONDS).until(() -> processedRows(staleResult) == 1);

        assertThat(status(orderId)).isEqualTo("PAYING");
        assertThat(orders.outbox()).isEmpty();
        // The current attempt is still answered normally afterwards.
        var current = payments.succeeded(orderId, attemptId(orderId));
        await().atMost(30, TimeUnit.SECONDS).until(() -> status(orderId).equals("PAID"));
        assertThat(processedRows(current)).isEqualTo(1);
    }

    @Test
    void paymentSucceeded_twice_writesOneCommitStock() {   // K6
        var orderId = paying("now() + interval '10 minutes'");
        var attemptId = attemptId(orderId);
        payments.succeeded(orderId, attemptId);
        await().atMost(30, TimeUnit.SECONDS).until(() -> status(orderId).equals("PAID"));

        var second = payments.succeeded(orderId, attemptId);
        await().atMost(30, TimeUnit.SECONDS).until(() -> processedRows(second) == 1);

        assertThat(orders.outbox("CommitStock")).hasSize(1);
        assertThat(orders.outbox("OrderPaid")).hasSize(1);
        assertThat(status(orderId)).isEqualTo("PAID");
    }

    @Test
    void resultForUnknownOrder_isIgnored() {
        var unknown = UUID.randomUUID();

        var messageId = payments.succeeded(unknown, UUID.randomUUID());

        await().atMost(30, TimeUnit.SECONDS).until(() -> processedRows(messageId) == 1);
        assertThat(orders.outbox()).isEmpty();
    }

    // --- helpers

    private UUID reserved(String deadlineSql) {
        var orderId = orders.insert("b1", shopId, "s1", OrderStatus.RESERVED);
        jdbcTemplate.update("UPDATE orders SET payment_deadline = " + deadlineSql + " WHERE id = ?", orderId);
        return orderId;
    }

    /** An order with a payment attempt under way. */
    private UUID paying(String deadlineSql) {
        var orderId = orders.insert("b1", shopId, "s1", OrderStatus.PAYING);
        jdbcTemplate.update("UPDATE orders SET payment_deadline = " + deadlineSql
                + ", payment_attempt_id = ? WHERE id = ?", UUID.randomUUID(), orderId);
        return orderId;
    }

    private String status(UUID orderId) {
        return jdbcTemplate.queryForObject("SELECT status FROM orders WHERE id = ?", String.class, orderId);
    }

    private UUID attemptId(UUID orderId) {
        return jdbcTemplate.queryForObject("SELECT payment_attempt_id FROM orders WHERE id = ?", UUID.class,
                orderId);
    }

    private Integer processedRows(UUID messageId) {
        return jdbcTemplate.queryForObject("SELECT count(*) FROM processed_messages WHERE message_id = ?",
                Integer.class, messageId);
    }
}
