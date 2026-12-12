package com.marketplace.order;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.marketplace.common.error.ConflictException;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class OrderTests {

    @Test
    void newOrder_isPending_andTotalsItsLines() {
        var order = new Order(UUID.randomUUID(), "b1", UUID.randomUUID(), "Shop", "s1", List.of(
                new OrderLine(UUID.randomUUID(), "P", new BigDecimal("15.00"), 2),
                new OrderLine(UUID.randomUUID(), "Q", new BigDecimal("2.50"), 4)), null);

        assertThat(order.getStatus()).isEqualTo(OrderStatus.PENDING);
        assertThat(order.getTotal()).isEqualByComparingTo("40.00");
    }

    @Test
    void confirmBySeller_outsidePaid_isRejected() {
        var order = new Order(UUID.randomUUID(), "b1", UUID.randomUUID(), "Shop", "s1",
                List.of(new OrderLine(UUID.randomUUID(), "P", new BigDecimal("15.00"), 2)), null);

        assertThatThrownBy(order::confirmBySeller).isInstanceOf(ConflictException.class);
        assertThat(order.getStatus()).isEqualTo(OrderStatus.PENDING);
    }

    @Test
    void markReserved_fromPending_setsDeadline_andIsOverdueOnlyAfterIt() {
        var order = pendingOrder();
        var deadline = Instant.parse("2026-12-09T08:15:00Z");

        order.markReserved(deadline);

        assertThat(order.getStatus()).isEqualTo(OrderStatus.RESERVED);
        assertThat(order.getPaymentDeadline()).isEqualTo(deadline);
        assertThat(order.isPaymentOverdue(deadline.minusSeconds(1))).isFalse();
        assertThat(order.isPaymentOverdue(deadline)).isTrue();
    }

    @Test
    void markReserved_twice_isRejected() {
        var order = pendingOrder();
        order.markReserved(Instant.now());

        assertThatThrownBy(() -> order.markReserved(Instant.now())).isInstanceOf(ConflictException.class);
    }

    @Test
    void cancel_pendingOnlyForOutOfStock_reservedForAnyReason() {
        var pending = pendingOrder();
        assertThatThrownBy(() -> pending.cancel(CancelReason.BUYER_CANCELLED)).isInstanceOf(ConflictException.class);
        assertThatThrownBy(() -> pending.cancel(CancelReason.PAYMENT_EXPIRED)).isInstanceOf(ConflictException.class);
        pending.cancel(CancelReason.OUT_OF_STOCK);
        assertThat(pending.getStatus()).isEqualTo(OrderStatus.CANCELLED);
        assertThat(pending.getCancelReason()).isEqualTo(CancelReason.OUT_OF_STOCK);

        var reserved = pendingOrder();
        reserved.markReserved(Instant.now());
        reserved.cancel(CancelReason.BUYER_CANCELLED);
        assertThat(reserved.getCancelReason()).isEqualTo(CancelReason.BUYER_CANCELLED);
    }

    @Test
    void cancel_cancelledOrder_isRejected() {
        var order = pendingOrder();
        order.cancel(CancelReason.OUT_OF_STOCK);

        assertThatThrownBy(() -> order.cancel(CancelReason.OUT_OF_STOCK)).isInstanceOf(ConflictException.class);
    }

    private static Order pendingOrder() {
        return new Order(UUID.randomUUID(), "b1", UUID.randomUUID(), "Shop", "s1",
                List.of(new OrderLine(UUID.randomUUID(), "P", new BigDecimal("15.00"), 2)), null);
    }
}
