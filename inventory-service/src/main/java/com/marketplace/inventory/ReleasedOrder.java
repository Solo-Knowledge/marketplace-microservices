package com.marketplace.inventory;

import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;
import org.hibernate.annotations.CreationTimestamp;

/** Marks an order as released, so a reserve for it that arrives later holds nothing. */
@Entity
@Table(name = "released_orders")
class ReleasedOrder {

    @Id
    private UUID orderId;

    @CreationTimestamp
    private Instant releasedAt;

    protected ReleasedOrder() {
    }

    ReleasedOrder(UUID orderId) {
        this.orderId = orderId;
    }
}
