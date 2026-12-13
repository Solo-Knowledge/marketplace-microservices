package com.marketplace.inventory;

import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;
import org.hibernate.annotations.CreationTimestamp;

/** A limited run of one product at a sale price. Its quota is taken out of the product's available stock. */
@Entity
@Table(name = "flash_sales")
class FlashSale {

    enum Status {
        SCHEDULED, OPEN, ENDED
    }

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    private UUID productId;

    private UUID shopId;

    private BigDecimal price;

    private int quota;

    private int remaining;

    private Instant startsAt;

    private Instant endsAt;

    @Enumerated(EnumType.STRING)
    private Status status;

    @Version
    private Long version;

    @CreationTimestamp
    private Instant createdAt;

    protected FlashSale() {
    }

    FlashSale(UUID productId, UUID shopId, BigDecimal price, int quota, Instant startsAt, Instant endsAt) {
        this.productId = productId;
        this.shopId = shopId;
        this.price = price;
        this.quota = quota;
        this.remaining = quota;
        this.startsAt = startsAt;
        this.endsAt = endsAt;
        this.status = Status.SCHEDULED;
    }

    /** What readers see: decided by the clock, not by the column, which the job updates a little later. */
    Status effectiveStatus(Instant now) {
        if (status == Status.ENDED || !now.isBefore(endsAt)) {
            return Status.ENDED;
        }
        return now.isBefore(startsAt) ? Status.SCHEDULED : Status.OPEN;
    }

    void takeOne() {
        remaining -= 1;
    }

    void putBackOne() {
        remaining += 1;
    }

    /** @return the units that were still unclaimed, to be given back to available stock */
    int end() {
        int left = remaining;
        remaining = 0;
        status = Status.ENDED;
        return left;
    }

    void open() {
        status = Status.OPEN;
    }

    UUID getId() {
        return id;
    }

    UUID getProductId() {
        return productId;
    }

    UUID getShopId() {
        return shopId;
    }

    BigDecimal getPrice() {
        return price;
    }

    int getQuota() {
        return quota;
    }

    int getRemaining() {
        return remaining;
    }

    Instant getStartsAt() {
        return startsAt;
    }

    Instant getEndsAt() {
        return endsAt;
    }

    Status getStatus() {
        return status;
    }
}
