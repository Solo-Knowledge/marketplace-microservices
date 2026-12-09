package com.marketplace.order;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;

// The scheduled run is pushed out of the way, so only the direct calls below touch the orders.
@SpringBootTest(properties = "marketplace.order.deadline-check-interval=1h")
@Import(TestcontainersConfiguration.class)
class PaymentDeadlineTests {

    @Autowired
    PaymentDeadlineJob job;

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

    private UUID reservedWithDeadline(String deadlineSql, OrderStatus status) {
        var orderId = orders.insert("b1", shopId, "s1", status);
        jdbcTemplate.update("UPDATE orders SET payment_deadline = " + deadlineSql + " WHERE id = ?", orderId);
        return orderId;
    }

    private String status(UUID orderId) {
        return jdbcTemplate.queryForObject("SELECT status FROM orders WHERE id = ?", String.class, orderId);
    }
}
