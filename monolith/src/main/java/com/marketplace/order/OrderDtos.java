package com.marketplace.order;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

final class OrderDtos {

    private OrderDtos() {
    }

    record CheckoutResponse(UUID checkoutId, List<CheckoutOrder> orders) {
    }

    record CheckoutOrder(UUID orderId, UUID shopId, OrderStatus status, @Nullable CancelReason cancelReason,
            BigDecimal total) {

        static CheckoutOrder from(Order order) {
            return new CheckoutOrder(order.getId(), order.getShopId(), order.getStatus(), order.getCancelReason(),
                    order.getTotal());
        }
    }
}
