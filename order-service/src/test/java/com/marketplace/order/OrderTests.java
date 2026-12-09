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
    void newOrder_isPending_andTotalsItsLines() {
        var order = new Order(UUID.randomUUID(), "b1", UUID.randomUUID(), "Shop", "s1", List.of(
                new OrderLine(UUID.randomUUID(), "P", new BigDecimal("15.00"), 2),
                new OrderLine(UUID.randomUUID(), "Q", new BigDecimal("2.50"), 4)));

        assertThat(order.getStatus()).isEqualTo(OrderStatus.PENDING);
        assertThat(order.getTotal()).isEqualByComparingTo("40.00");
    }

    @Test
    void confirmBySeller_outsidePaid_isRejected() {
        var order = new Order(UUID.randomUUID(), "b1", UUID.randomUUID(), "Shop", "s1",
                List.of(new OrderLine(UUID.randomUUID(), "P", new BigDecimal("15.00"), 2)));

        assertThatThrownBy(order::confirmBySeller).isInstanceOf(ConflictException.class);
        assertThat(order.getStatus()).isEqualTo(OrderStatus.PENDING);
    }
}
