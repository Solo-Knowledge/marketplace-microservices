package com.marketplace.order;

import java.math.BigDecimal;
import java.time.Instant;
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

    record OrderSummary(UUID id, UUID checkoutId, @Nullable UUID flashSaleId, UUID shopId, String shopName,
            OrderStatus status, @Nullable CancelReason cancelReason, BigDecimal total,
            @Nullable Instant paymentDeadline, @Nullable String paymentFailure, @Nullable String trackingCode, Instant createdAt) {

        static OrderSummary from(Order order) {
            return new OrderSummary(order.getId(), order.getCheckoutId(), order.getFlashSaleId(), order.getShopId(),
                    order.getShopName(), order.getStatus(), order.getCancelReason(), order.getTotal(),
                    order.getPaymentDeadline(), order.getPaymentFailure(), order.getTrackingCode(), order.getCreatedAt());
        }
    }

    record OrderResponse(UUID id, UUID checkoutId, @Nullable UUID flashSaleId, UUID shopId, String shopName,
            OrderStatus status,
            @Nullable CancelReason cancelReason, BigDecimal total, @Nullable Instant paymentDeadline,
            @Nullable String paymentFailure, @Nullable String trackingCode, Instant createdAt, Instant updatedAt,
            List<LineResponse> lines) {

        static OrderResponse from(Order order) {
            return new OrderResponse(order.getId(), order.getCheckoutId(), order.getFlashSaleId(), order.getShopId(),
                    order.getShopName(), order.getStatus(), order.getCancelReason(), order.getTotal(),
                    order.getPaymentDeadline(), order.getPaymentFailure(), order.getTrackingCode(), order.getCreatedAt(),
                    order.getUpdatedAt(),
                    order.getLines().stream().map(LineResponse::from).toList());
        }
    }

    record LineResponse(UUID productId, String productName, BigDecimal unitPrice, int quantity,
            BigDecimal lineTotal) {

        static LineResponse from(OrderLine line) {
            return new LineResponse(line.getProductId(), line.getProductName(), line.getUnitPrice(),
                    line.getQuantity(), line.lineTotal());
        }
    }
}
