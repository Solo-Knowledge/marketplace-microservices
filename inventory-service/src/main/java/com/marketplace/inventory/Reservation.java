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
import org.jspecify.annotations.Nullable;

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

    // Set for a flash sale order: its one unit came out of the sale, not out of available stock.
    private UUID flashSaleId;

    private String buyerId;

    @Enumerated(EnumType.STRING)
    private Status status;

    @CreationTimestamp
    private Instant createdAt;

    protected Reservation() {
    }

    Reservation(UUID orderId, UUID productId, int quantity) {
        this(orderId, productId, quantity, null, null);
    }

    Reservation(UUID orderId, UUID productId, int quantity, @Nullable UUID flashSaleId, @Nullable String buyerId) {
        this.orderId = orderId;
        this.productId = productId;
        this.quantity = quantity;
        this.flashSaleId = flashSaleId;
        this.buyerId = buyerId;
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

    @Nullable
    UUID getFlashSaleId() {
        return flashSaleId;
    }

    @Nullable
    String getBuyerId() {
        return buyerId;
    }
}
