package com.marketplace.order;

import static org.assertj.core.api.Assertions.assertThat;

import static org.awaitility.Awaitility.await;

import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.core.KafkaTemplate;

// The scheduled run is pushed out of the way, so only the direct calls below touch the orders.
@SpringBootTest(properties = "marketplace.order.deadline-check-interval=1h")
@Import(TestcontainersConfiguration.class)
class PaymentDeadlineTests {

    @Autowired
    PaymentDeadlineJob job;

    @Autowired
    OrderService orderService;

    @Autowired
    KafkaTemplate<String, String> kafkaTemplate;

    @Autowired
    JdbcTemplate jdbcTemplate;

    Orders orders;
    UUID shopId = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        orders = new Orders(jdbcTemplate);
        orders.clean();
    }

    @Test
    void overdueReservedOrder_isCancelledAsPaymentExpired_andReleaseStockWritten() {
        var orderId = reservedWithDeadline("now() - interval '1 minute'", OrderStatus.RESERVED);

        assertThat(job.expireOverdue()).isEqualTo(1);

        assertThat(jdbcTemplate.queryForMap("SELECT status, cancel_reason FROM orders WHERE id = ?", orderId))
                .containsEntry("status", "CANCELLED").containsEntry("cancel_reason", "PAYMENT_EXPIRED");
        var release = orders.outbox("ReleaseStock");
        assertThat(release).hasSize(1);
        assertThat(release.get(0).topic()).isEqualTo("inventory-commands");
        assertThat(release.get(0).key()).isEqualTo(orderId.toString());
        assertThat(release.get(0).<String>read("$.orderId")).isEqualTo(orderId.toString());
        var cancelled = orders.outbox("OrderCancelled");
        assertThat(cancelled).hasSize(1);
        assertThat(cancelled.get(0).<String>read("$.cancelReason")).isEqualTo("PAYMENT_EXPIRED");

        // Nothing is left to expire.
        assertThat(job.expireOverdue()).isZero();
        assertThat(orders.outbox("ReleaseStock")).hasSize(1);
    }

    @Test
    void reservedOrderBeforeDeadline_isUntouched() {
        var orderId = reservedWithDeadline("now() + interval '10 minutes'", OrderStatus.RESERVED);

        assertThat(job.expireOverdue()).isZero();

        assertThat(status(orderId)).isEqualTo("RESERVED");
        assertThat(orders.outbox()).isEmpty();
    }

    @Test
    void payingOrderPastDeadline_isNeverCancelled() {
        var orderId = reservedWithDeadline("now() - interval '1 hour'", OrderStatus.PAYING);

        assertThat(job.expireOverdue()).isZero();

        assertThat(status(orderId)).isEqualTo("PAYING");
        assertThat(orders.outbox()).isEmpty();
    }

    @Test
    void paying_pastDeadline_isNeverCancelled_thenPaid() {   // M1, the order's side
        var orderId = reservedWithDeadline("now() - interval '1 hour'", OrderStatus.PAYING);
        var attemptId = UUID.randomUUID();
        jdbcTemplate.update("UPDATE orders SET payment_attempt_id = ? WHERE id = ?", attemptId, orderId);

        assertThat(job.expireOverdue()).isZero();
        assertThat(status(orderId)).isEqualTo("PAYING");

        var messageId = new PaymentEvents(kafkaTemplate).succeeded(orderId, attemptId);
        await().atMost(30, TimeUnit.SECONDS).until(() -> status(orderId).equals("PAID"));

        assertThat(orders.outbox("ReleaseStock")).isEmpty();
        assertThat(orders.outbox("CommitStock")).hasSize(1);
        assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM processed_messages WHERE message_id = ?",
                Integer.class, messageId)).isEqualTo(1);
    }

    // Pay and the job both act at the deadline. Either may win; what must never happen is an order that was
    // charged and then cancelled, or one cancelled and left without its stock released.
    @Test
    void deadlineJob_racingWithPay_neverCancelsAPayingOrder() throws Exception {
        try (var pool = Executors.newFixedThreadPool(2)) {
            for (int i = 0; i < 50; i++) {
                var orderId = orders.insert("b1", shopId, "s1", OrderStatus.RESERVED);
                var deadline = Instant.now().plus(Duration.ofMillis(200));
                jdbcTemplate.update("UPDATE orders SET payment_deadline = ? WHERE id = ?",
                        java.sql.Timestamp.from(deadline), orderId);
                var ready = new CountDownLatch(2);
                var pay = pool.submit(() -> {
                    ready.countDown();
                    sleepUntil(deadline.minusMillis(3));
                    try {
                        orderService.pay(orderId, "b1");
                    } catch (RuntimeException lostTheRace) {
                        // 409: the deadline passed, or the job cancelled the order first.
                    }
                    return null;
                });
                var expire = pool.submit(() -> {
                    ready.countDown();
                    sleepUntil(deadline);
                    return job.expireOverdue();
                });
                ready.await();
                pay.get(30, TimeUnit.SECONDS);
                expire.get(30, TimeUnit.SECONDS);

                var charges = orders.outbox("ChargePayment").stream()
                        .filter(row -> row.key().equals(orderId.toString())).count();
                var releases = orders.outbox("ReleaseStock").stream()
                        .filter(row -> row.key().equals(orderId.toString())).count();
                switch (status(orderId)) {
                    case "PAYING" -> assertThat(new long[] {charges, releases}).as("pay won, iteration %d", i)
                            .containsExactly(1, 0);
                    case "CANCELLED" -> assertThat(new long[] {charges, releases}).as("job won, iteration %d", i)
                            .containsExactly(0, 1);
                    default -> throw new AssertionError("Unexpected status " + status(orderId) + " in iteration " + i);
                }
            }
        }
    }

    private static void sleepUntil(Instant instant) throws InterruptedException {
        var wait = Duration.between(Instant.now(), instant);
        if (wait.isPositive()) {
            Thread.sleep(wait);
        }
    }

    private UUID reservedWithDeadline(String deadlineSql, OrderStatus status) {
        var orderId = orders.insert("b1", shopId, "s1", status);
        jdbcTemplate.update("UPDATE orders SET payment_deadline = " + deadlineSql + " WHERE id = ?", orderId);
        return orderId;
    }

    private String status(UUID orderId) {
        return jdbcTemplate.queryForObject("SELECT status FROM orders WHERE id = ?", String.class, orderId);
    }
}
