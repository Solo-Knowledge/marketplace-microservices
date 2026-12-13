package com.marketplace.order;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/**
 * The payload of every {@code order-events} message: the whole order as it is after the change. The
 * instants are written as ISO-8601 strings by the application's JSON mapper.
 */
record OrderSnapshot(UUID orderId, UUID checkoutId, String buyerId, UUID shopId, String shopName, String sellerId,
        OrderStatus status, @Nullable CancelReason cancelReason, BigDecimal total,
        @Nullable Instant paymentDeadline, @Nullable UUID paymentAttemptId, @Nullable String paymentFailure,
        @Nullable String trackingCode, @Nullable Long cartVersion, @Nullable UUID flashSaleId, List<Line> lines, Instant createdAt, Instant updatedAt, long version) {

    record Line(UUID productId, String productName, BigDecimal unitPrice, int quantity) {
    }

    static OrderSnapshot of(Order order) {
        return new OrderSnapshot(order.getId(), order.getCheckoutId(), order.getBuyerId(), order.getShopId(),
                order.getShopName(), order.getSellerId(), order.getStatus(), order.getCancelReason(),
                order.getTotal(), order.getPaymentDeadline(), order.getPaymentAttemptId(),
                order.getPaymentFailure(), order.getTrackingCode(),
                order.getCartVersion(), order.getFlashSaleId(),
                order.getLines().stream()
                        .map(line -> new Line(line.getProductId(), line.getProductName(), line.getUnitPrice(),
                                line.getQuantity()))
                        .toList(),
                order.getCreatedAt(), order.getUpdatedAt(), order.getVersion());
    }
}
