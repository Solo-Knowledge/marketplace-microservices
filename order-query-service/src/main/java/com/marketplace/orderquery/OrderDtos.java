package com.marketplace.orderquery;

import com.fasterxml.jackson.annotation.JsonUnwrapped;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/** The same JSON as order-service's order API, so clients do not notice which service answers. */
final class OrderDtos {

    private OrderDtos() {
    }

    record OrderSummary(UUID id, UUID checkoutId, @Nullable UUID flashSaleId, UUID shopId, String shopName,
            String status, @Nullable String cancelReason, BigDecimal total, @Nullable Instant paymentDeadline,
            @Nullable String paymentFailure, @Nullable String trackingCode, Instant createdAt) {
    }

    record OrderResponse(UUID id, UUID checkoutId, @Nullable UUID flashSaleId, UUID shopId, String shopName,
            String status, @Nullable String cancelReason, BigDecimal total, @Nullable Instant paymentDeadline,
            @Nullable String paymentFailure, @Nullable String trackingCode, Instant createdAt, Instant updatedAt,
            List<LineResponse> lines) {
    }

    record LineResponse(UUID productId, String productName, BigDecimal unitPrice, int quantity,
            BigDecimal lineTotal) {
    }

    record TimelineEntry(String type, String status, @Nullable String cancelReason, @Nullable String paymentFailure,
            @Nullable String trackingCode, Instant at) {
    }

    /** The order plus its history; only the buyer's single-order read has it. */
    record BuyerOrderResponse(@JsonUnwrapped OrderResponse order, List<TimelineEntry> timeline) {
    }
}
