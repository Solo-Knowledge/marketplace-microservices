package com.marketplace.notification;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/** The part of order-service's snapshot this service reads; unknown fields are ignored. */
record OrderEvent(UUID orderId, String buyerId, String sellerId, String shopName, String status,
        @Nullable String cancelReason, BigDecimal total, @Nullable Instant paymentDeadline,
        @Nullable String paymentFailure, @Nullable String trackingCode, List<Line> lines) {

    record Line(String productName, int quantity) {
    }
}
