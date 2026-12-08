package com.marketplace.order;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.marketplace.common.error.ConflictException;
import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class OrderTests {

    @Test
    void followsTheHappyPath() {
        var order = newOrder();
        order.markReserved();
        order.markPaid();
        order.confirmBySeller();

        assertThat(order.getStatus()).isEqualTo(OrderStatus.SELLER_CONFIRMED);
        assertThat(order.getTotal()).isEqualByComparingTo("30.00");
    }

    @Test
    void rejectsSkippingAStep() {
        var order = newOrder();

        assertThatThrownBy(order::markPaid).isInstanceOf(ConflictException.class);
        assertThatThrownBy(order::confirmBySeller).isInstanceOf(ConflictException.class);
    }

    @Test
    void aPaidOrderCannotBeCancelled() {
        var order = newOrder();
        order.markReserved();
        order.markPaid();

        assertThatThrownBy(() -> order.cancel(CancelReason.PAYMENT_DECLINED)).isInstanceOf(ConflictException.class);
        assertThat(order.getStatus()).isEqualTo(OrderStatus.PAID);
    }

    private static Order newOrder() {
        return new Order(UUID.randomUUID(), "b1", UUID.randomUUID(),
                List.of(new OrderLine(UUID.randomUUID(), "P", new BigDecimal("15.00"), 2)));
    }
}
