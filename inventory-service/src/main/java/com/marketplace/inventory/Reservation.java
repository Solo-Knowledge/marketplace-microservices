package com.marketplace.inventory;

import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;
import org.hibernate.annotations.CreationTimestamp;

@Entity
@Table(name = "reservations")
class Reservation {

    enum Status {
        RESERVED, COMMITTED, RELEASED
    }

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    private UUID orderId;

    private UUID productId;

    private int quantity;

    @Enumerated(EnumType.STRING)
    private Status status;

    @CreationTimestamp
    private Instant createdAt;

    protected Reservation() {
    }

    Reservation(UUID orderId, UUID productId, int quantity) {
        this.orderId = orderId;
        this.productId = productId;
        this.quantity = quantity;
        this.status = Status.RESERVED;
    }

    void markCommitted() {
        this.status = Status.COMMITTED;
    }

    void markReleased() {
        this.status = Status.RELEASED;
    }

    UUID getOrderId() {
        return orderId;
    }

    UUID getProductId() {
        return productId;
    }

    int getQuantity() {
        return quantity;
    }
}
