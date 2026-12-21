package com.marketplace.orderquery;

import com.marketplace.common.messaging.InvalidMessageException;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/** An {@code order-events} payload reduced to the fields this service stores; unknown fields are ignored. */
record OrderEvent(@Nullable UUID orderId, @Nullable UUID checkoutId, @Nullable UUID flashSaleId,
        @Nullable String buyerId, @Nullable UUID shopId, @Nullable String shopName, @Nullable String sellerId,
        @Nullable String status, @Nullable String cancelReason, @Nullable BigDecimal total,
        @Nullable Instant paymentDeadline, @Nullable String paymentFailure, @Nullable String trackingCode,
        @Nullable List<Line> lines, @Nullable Instant createdAt, @Nullable Instant updatedAt,
        @Nullable Long version) {

    record Line(UUID productId, String productName, BigDecimal unitPrice, int quantity) {
    }

    /** @throws InvalidMessageException if a field the read model cannot do without is missing */
    void requireComplete(String type, UUID messageId) {
        String missing = null;
        if (orderId == null) {
            missing = "orderId";
        } else if (buyerId == null) {
            missing = "buyerId";
        } else if (shopId == null) {
            missing = "shopId";
        } else if (sellerId == null) {
            missing = "sellerId";
        } else if (status == null) {
            missing = "status";
        } else if (total == null) {
            missing = "total";
        } else if (lines == null || lines.isEmpty()) {
            missing = "lines";
        } else if (createdAt == null) {
            missing = "createdAt";
        } else if (updatedAt == null) {
            missing = "updatedAt";
        } else if (version == null) {
            missing = "version";
        }
        if (missing != null) {
            throw new InvalidMessageException(type + " " + messageId + " has no " + missing);
        }
    }
}
