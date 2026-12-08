package com.marketplace.cart;

import jakarta.persistence.Embeddable;
import jakarta.persistence.EmbeddedId;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "cart_items")
class CartItem {

    @Embeddable
    record Key(String buyerId, UUID productId) {
    }

    @EmbeddedId
    private Key id;

    private int quantity;

    private Instant addedAt;

    protected CartItem() {
    }

    UUID getProductId() {
        return id.productId();
    }

    int getQuantity() {
        return quantity;
    }
}
