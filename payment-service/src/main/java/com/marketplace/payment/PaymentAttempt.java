package com.marketplace.payment;

import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "payment_attempts")
class PaymentAttempt {

    static final String PENDING = "PENDING";
    static final String SUCCEEDED = "SUCCEEDED";
    static final String FAILED = "FAILED";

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

    protected PaymentAttempt() {
    }

    PaymentAttempt(UUID id, UUID orderId, String buyerId, BigDecimal amount, Instant now) {
        this.id = id;
        this.orderId = orderId;
        this.buyerId = buyerId;
        this.amount = amount;
        this.status = PENDING;
        this.nextTryAt = now;
        this.createdAt = now;
        this.updatedAt = now;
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

    boolean isPending() {
        return PENDING.equals(status);
    }

    void succeed(Instant now) {
        status = SUCCEEDED;
        updatedAt = now;
    }

    void fail(String reason, Instant now) {
        status = FAILED;
        failureReason = reason;
        updatedAt = now;
    }
}
