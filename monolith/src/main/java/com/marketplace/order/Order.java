package com.marketplace.order;

import com.marketplace.common.error.ConflictException;
import jakarta.persistence.CascadeType;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.OneToMany;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.hibernate.annotations.BatchSize;
import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.UpdateTimestamp;
import org.jspecify.annotations.Nullable;

/** One buyer's order with one shop. The status only moves through the methods below. */
@Entity
@Table(name = "orders")
class Order {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    private UUID checkoutId;

    private String buyerId;

    private UUID shopId;

    @Enumerated(EnumType.STRING)
    private OrderStatus status;

    @Enumerated(EnumType.STRING)
    private CancelReason cancelReason;

    private BigDecimal total;

    @Version
    private long version;

    @CreationTimestamp
    private Instant createdAt;

    @UpdateTimestamp
    private Instant updatedAt;

    @OneToMany(cascade = CascadeType.ALL)
    @JoinColumn(name = "order_id", nullable = false)
    @BatchSize(size = 100) // one query for the lines of a whole page of orders
    private List<OrderLine> lines = new ArrayList<>();

    protected Order() {
    }

    Order(UUID checkoutId, String buyerId, UUID shopId, List<OrderLine> lines) {
        this.checkoutId = checkoutId;
        this.buyerId = buyerId;
        this.shopId = shopId;
        this.status = OrderStatus.PENDING;
        this.lines.addAll(lines);
        this.total = lines.stream().map(OrderLine::lineTotal).reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    void markReserved() {
        move(OrderStatus.RESERVED, OrderStatus.PENDING);
    }

    void markPaid() {
        move(OrderStatus.PAID, OrderStatus.RESERVED);
    }

    void cancel(CancelReason reason) {
        move(OrderStatus.CANCELLED, OrderStatus.PENDING, OrderStatus.RESERVED);
        this.cancelReason = reason;
    }

    void confirmBySeller() {
        move(OrderStatus.SELLER_CONFIRMED, OrderStatus.PAID);
    }

    private void move(OrderStatus target, OrderStatus... allowedFrom) {
        if (!List.of(allowedFrom).contains(status)) {
            throw new ConflictException("Order %s is %s and cannot become %s".formatted(id, status, target));
        }
        status = target;
    }

    UUID getId() {
        return id;
    }

    UUID getCheckoutId() {
        return checkoutId;
    }

    String getBuyerId() {
        return buyerId;
    }

    UUID getShopId() {
        return shopId;
    }

    OrderStatus getStatus() {
        return status;
    }

    @Nullable CancelReason getCancelReason() {
        return cancelReason;
    }

    BigDecimal getTotal() {
        return total;
    }

    Instant getCreatedAt() {
        return createdAt;
    }

    Instant getUpdatedAt() {
        return updatedAt;
    }

    List<OrderLine> getLines() {
        return lines;
    }
}
