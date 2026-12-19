package com.marketplace.payment;

import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

@Entity
@Table(name = "payment_attempts")
class PaymentAttempt {

    static final String PENDING = "PENDING";
    static final String SUCCEEDED = "SUCCEEDED";
    static final String FAILED = "FAILED";
    static final String NEEDS_REVIEW = "NEEDS_REVIEW";

    @Id
    private UUID id;

    private UUID orderId;

    private String buyerId;

    private BigDecimal amount;

    private String status;

    private String failureReason;

    private int tries;

    private Instant nextTryAt;

    private Instant createdAt;

    private Instant updatedAt;

    private @Nullable String traceContext;

    protected PaymentAttempt() {
    }

    /** @param traceContext the trace of the command; the wallet is called in it, later, by a job */
    PaymentAttempt(UUID id, UUID orderId, String buyerId, BigDecimal amount, Instant now,
                   @Nullable String traceContext) {
        this.id = id;
        this.orderId = orderId;
        this.buyerId = buyerId;
        this.amount = amount;
        this.status = PENDING;
        this.nextTryAt = now;
        this.createdAt = now;
        this.updatedAt = now;
        this.traceContext = traceContext;
    }

    UUID getId() {
        return id;
    }

    UUID getOrderId() {
        return orderId;
    }

    String getBuyerId() {
        return buyerId;
    }

    BigDecimal getAmount() {
        return amount;
    }

    String getStatus() {
        return status;
    }

    int getTries() {
        return tries;
    }

    @Nullable String getTraceContext() {
        return traceContext;
    }
}
