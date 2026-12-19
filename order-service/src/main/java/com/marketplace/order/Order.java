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

    private String shopName;

    private String sellerId;

    @Enumerated(EnumType.STRING)
    private OrderStatus status;

    @Enumerated(EnumType.STRING)
    private CancelReason cancelReason;

    private BigDecimal total;

    private @Nullable Instant paymentDeadline;

    private @Nullable UUID paymentAttemptId;

    private @Nullable String paymentFailure;

    private @Nullable String trackingCode;

    private @Nullable Long cartVersion;

    private @Nullable UUID flashSaleId;

    private @Nullable String traceContext;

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

    Order(UUID checkoutId, String buyerId, UUID shopId, String shopName, String sellerId,
            List<OrderLine> lines, @Nullable Long cartVersion) {
        this.checkoutId = checkoutId;
        this.buyerId = buyerId;
        this.shopId = shopId;
        this.shopName = shopName;
        this.sellerId = sellerId;
        this.cartVersion = cartVersion;
        this.status = OrderStatus.PENDING;
        this.lines.addAll(lines);
        this.total = lines.stream().map(OrderLine::lineTotal).reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    /**
     * A "Buy now" order: one line, quantity 1, at the sale price. It never came from a cart, so it has no cart
     * version, and its checkout id is its own.
     */
    static Order forFlashSale(UUID flashSaleId, String buyerId, UUID shopId, String shopName, String sellerId,
            OrderLine line) {
        Order order = new Order(UUID.randomUUID(), buyerId, shopId, shopName, sellerId, List.of(line), null);
        order.flashSaleId = flashSaleId;
        return order;
    }

    /** Remembers the trace of the request that placed the order; what happens to the order later joins it. */
    Order tracedBy(@Nullable String traceContext) {
        this.traceContext = traceContext;
        return this;
    }

    boolean isFlashSale() {
        return flashSaleId != null;
    }

    void confirmBySeller() {
        move(OrderStatus.SELLER_CONFIRMED, OrderStatus.PAID);
    }

    /** The carrier has picked the parcel up. */
    void shipped(String trackingCode) {
        move(OrderStatus.SHIPPING, OrderStatus.SELLER_CONFIRMED);
        this.trackingCode = trackingCode;
    }

    /** The parcel arrived; it may arrive before the dispatch was seen, so the code is kept if there is none yet. */
    void delivered(String trackingCode) {
        move(OrderStatus.DELIVERED, OrderStatus.SELLER_CONFIRMED, OrderStatus.SHIPPING);
        if (this.trackingCode == null) {
            this.trackingCode = trackingCode;
        }
    }

    void markReserved(Instant paymentDeadline) {
        move(OrderStatus.RESERVED, OrderStatus.PENDING);
        this.paymentDeadline = paymentDeadline;
    }

    /** A buyer-started attempt to pay: the order is held in PAYING until the attempt has a result. */
    void startPayment(UUID attemptId) {
        move(OrderStatus.PAYING, OrderStatus.RESERVED);
        this.paymentAttemptId = attemptId;
        this.paymentFailure = null;
    }

    boolean isCurrentAttempt(UUID attemptId) {
        return attemptId != null && attemptId.equals(paymentAttemptId);
    }

    void paymentSucceeded() {
        move(OrderStatus.PAID, OrderStatus.PAYING);
    }

    /** Back to RESERVED for another try while there is time left; past the deadline the order expires. */
    void paymentFailed(String reason, Instant now) {
        move(OrderStatus.RESERVED, OrderStatus.PAYING);
        if (paymentDeadline == null || now.isBefore(paymentDeadline)) {
            paymentFailure = reason;
        } else {
            status = OrderStatus.CANCELLED;
            cancelReason = CancelReason.PAYMENT_EXPIRED;
        }
    }

    /** A pending order can only be cancelled for lack of stock; a reserved one for any reason. */
    void cancel(CancelReason reason) {
        boolean allowed = status == OrderStatus.RESERVED
                || (status == OrderStatus.PENDING && reason == CancelReason.OUT_OF_STOCK);
        if (!allowed) {
            throw new ConflictException("Order %s is %s and cannot be cancelled as %s".formatted(id, status, reason));
        }
        status = OrderStatus.CANCELLED;
        cancelReason = reason;
    }

    boolean isPaymentOverdue(Instant now) {
        return status == OrderStatus.RESERVED && paymentDeadline != null && !paymentDeadline.isAfter(now);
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

    String getShopName() {
        return shopName;
    }

    String getSellerId() {
        return sellerId;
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

    @Nullable Instant getPaymentDeadline() {
        return paymentDeadline;
    }

    @Nullable UUID getPaymentAttemptId() {
        return paymentAttemptId;
    }

    @Nullable String getPaymentFailure() {
        return paymentFailure;
    }

    @Nullable String getTrackingCode() {
        return trackingCode;
    }

    @Nullable Long getCartVersion() {
        return cartVersion;
    }

    @Nullable UUID getFlashSaleId() {
        return flashSaleId;
    }

    @Nullable String getTraceContext() {
        return traceContext;
    }

    long getVersion() {
        return version;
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
