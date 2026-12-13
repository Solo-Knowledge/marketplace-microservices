package com.marketplace.inventory;

import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.time.Instant;
import java.util.UUID;
import org.hibernate.annotations.UpdateTimestamp;

@Entity
@Table(name = "stock_items")
class StockItem {

    @Id
    private UUID productId;

    private UUID shopId;

    private int available;

    private int reserved;

    // A wrapper, so that null marks a new row although the id is assigned by us.
    @Version
    private Long version;

    @UpdateTimestamp
    private Instant updatedAt;

    protected StockItem() {
    }

    StockItem(UUID productId, UUID shopId) {
        this.productId = productId;
        this.shopId = shopId;
    }

    void setAvailable(int available) {
        this.available = available;
    }

    void reserve(int quantity) {
        available -= quantity;
        reserved += quantity;
    }

    void commit(int quantity) {
        reserved -= quantity;
    }

    void release(int quantity) {
        reserved -= quantity;
        available += quantity;
    }

    void moveToSale(int quantity) {
        available -= quantity;
    }

    void returnFromSale(int quantity) {
        available += quantity;
    }

    void reserveFromSale() {
        reserved += 1;
    }

    void releaseToSale() {
        reserved -= 1;
    }

    UUID getProductId() {
        return productId;
    }

    UUID getShopId() {
        return shopId;
    }

    int getAvailable() {
        return available;
    }

    int getReserved() {
        return reserved;
    }
}
