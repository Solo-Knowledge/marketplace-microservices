package com.marketplace.payment;

import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;
import org.hibernate.annotations.CreationTimestamp;
import org.jspecify.annotations.Nullable;

@Entity
@Table(name = "payments")
class Payment {

    enum Status {
        SUCCEEDED, DECLINED
    }

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    private UUID orderId;

    private String buyerId;

    private BigDecimal amount;

    @Enumerated(EnumType.STRING)
    private Status status;

    private String declineReason;

    @CreationTimestamp
    private Instant createdAt;

    protected Payment() {
    }

    Payment(UUID orderId, String buyerId, BigDecimal amount, @Nullable String declineReason) {
        this.orderId = orderId;
        this.buyerId = buyerId;
        this.amount = amount;
        this.status = declineReason == null ? Status.SUCCEEDED : Status.DECLINED;
        this.declineReason = declineReason;
    }

    UUID getId() {
        return id;
    }
}
