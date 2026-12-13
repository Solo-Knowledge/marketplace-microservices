package com.marketplace.order;

import com.marketplace.common.error.NotFoundException;
import com.marketplace.common.web.PageResponse;
import com.marketplace.order.OrderDtos.OrderResponse;
import com.marketplace.order.OrderDtos.OrderSummary;
import com.marketplace.common.error.ConflictException;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

@Service
@Transactional(readOnly = true)
class OrderService {

    private static final Sort NEWEST_FIRST = Sort.by(Sort.Direction.DESC, "createdAt", "id");

    private static final Logger log = LoggerFactory.getLogger(OrderService.class);

    private final OrderRepository orders;
    private final OrderEvents events;
    private final SagaCommands commands;
    private final TransactionTemplate tx;
    private final Duration paymentDeadline;
    private final Duration flashSalePaymentDeadline;

    OrderService(OrderRepository orders, OrderEvents events, SagaCommands commands,
            PlatformTransactionManager txManager,
            @Value("${marketplace.order.payment-deadline:15m}") Duration paymentDeadline,
            @Value("${marketplace.order.flash-sale-payment-deadline:5m}") Duration flashSalePaymentDeadline) {
        this.orders = orders;
        this.events = events;
        this.commands = commands;
        this.tx = new TransactionTemplate(txManager);
        this.paymentDeadline = paymentDeadline;
        this.flashSalePaymentDeadline = flashSalePaymentDeadline;
    }

    PageResponse<OrderSummary> listForBuyer(String buyerId, Pageable pageable) {
        return PageResponse.from(orders.findByBuyerId(buyerId, newestFirst(pageable)).map(OrderSummary::from));
    }

    // Someone else's order is reported as missing, so ids cannot be probed.
    OrderResponse getForBuyer(UUID orderId, String buyerId) {
        return orders.findById(orderId)
                .filter(order -> order.getBuyerId().equals(buyerId))
                .map(OrderResponse::from)
                .orElseThrow(() -> new NotFoundException("Order", orderId));
    }

    // Filtered by the seller copied onto the order, so someone else's shop simply has no orders for them.
    PageResponse<OrderResponse> listForSeller(UUID shopId, @Nullable OrderStatus status, String sellerId,
            Pageable pageable) {
        Page<Order> page = status == null
                ? orders.findByShopIdAndSellerId(shopId, sellerId, newestFirst(pageable))
                : orders.findByShopIdAndSellerIdAndStatus(shopId, sellerId, status, newestFirst(pageable));
        return PageResponse.from(page.map(OrderResponse::from));
    }

    @Transactional
    OrderResponse confirm(UUID orderId, String sellerId) {
        Order order = orders.findById(orderId)
                .filter(found -> found.getSellerId().equals(sellerId))
                .orElseThrow(() -> new NotFoundException("Order", orderId));
        order.confirmBySeller();
        events.publish(order, "OrderSellerConfirmed");
        return OrderResponse.from(order);
    }

    @Transactional
    OrderResponse cancelByBuyer(UUID orderId, String buyerId) {
        Order order = orders.findById(orderId)
                .filter(found -> found.getBuyerId().equals(buyerId))
                .orElseThrow(() -> new NotFoundException("Order", orderId));
        if (order.getStatus() == OrderStatus.CANCELLED && order.getCancelReason() == CancelReason.BUYER_CANCELLED) {
            return OrderResponse.from(order);
        }
        order.cancel(CancelReason.BUYER_CANCELLED);
        commands.releaseStock(order.getId());
        events.publish(order, "OrderCancelled");
        return OrderResponse.from(order);
    }

    /**
     * Starts a payment attempt for a reserved order; an order already being paid just comes back unchanged. When
     * a concurrent change wins the race on the order's version, the order is read again: it is being paid, or
     * the request conflicts. Runs without a transaction of its own so the failed commit can be caught here.
     */
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    OrderResponse pay(UUID orderId, String buyerId) {
        try {
            return tx.execute(status -> startPayment(orderId, buyerId));
        } catch (OptimisticLockingFailureException ex) {
            log.debug("Order {} changed while starting its payment, reading it again", orderId);
            return tx.execute(status -> {
                Order order = ownOrder(orderId, buyerId);
                if (order.getStatus() == OrderStatus.PAYING) {
                    return OrderResponse.from(order);
                }
                throw new ConflictException("Order %s is %s and cannot be paid".formatted(orderId, order.getStatus()));
            });
        }
    }

    private OrderResponse startPayment(UUID orderId, String buyerId) {
        Order order = ownOrder(orderId, buyerId);
        if (order.getStatus() == OrderStatus.PAYING) {
            return OrderResponse.from(order);
        }
        if (order.getStatus() == OrderStatus.RESERVED && order.isPaymentOverdue(Instant.now())) {
            throw new ConflictException("The payment deadline has passed");
        }
        order.startPayment(UUID.randomUUID());
        commands.chargePayment(order);
        events.publish(order, "OrderPaymentStarted");
        return OrderResponse.from(order);
    }

    /** The payment attempt succeeded: the order is paid and inventory is told to make the reservation final. */
    @Transactional
    void paymentSucceeded(UUID orderId, UUID attemptId) {
        currentAttempt(orderId, attemptId, "PaymentSucceeded").ifPresent(order -> {
            order.paymentSucceeded();
            commands.commitStock(order.getId());
            events.publish(order, "OrderPaid");
        });
    }

    /** The payment attempt failed: the buyer may try again until the deadline, after which the order expires. */
    @Transactional
    void paymentFailed(UUID orderId, UUID attemptId, String reason, Instant now) {
        currentAttempt(orderId, attemptId, "PaymentFailed").ifPresent(order -> {
            order.paymentFailed(reason, now);
            if (order.getStatus() == OrderStatus.CANCELLED) {
                commands.releaseStock(order.getId());
                events.publish(order, "OrderCancelled");
            } else {
                events.publish(order, "OrderPaymentFailed");
            }
        });
    }

    /** The carrier picked the parcel up: only an order waiting for it moves to SHIPPING; anything else is skipped. */
    @Transactional
    void shipmentDispatched(UUID orderId, String trackingCode) {
        Order order = orders.findById(orderId).orElse(null);
        if (order == null || order.getStatus() != OrderStatus.SELLER_CONFIRMED) {
            log.warn("ShipmentDispatched for order {} which is {}, ignoring", orderId,
                    order == null ? "unknown" : order.getStatus());
            return;
        }
        order.shipped(trackingCode);
        events.publish(order, "OrderShipped");
    }

    /** The parcel arrived, even if its dispatch was never seen; an order in any other state is skipped. */
    @Transactional
    void shipmentDelivered(UUID orderId, String trackingCode) {
        Order order = orders.findById(orderId).orElse(null);
        if (order == null
                || (order.getStatus() != OrderStatus.SELLER_CONFIRMED && order.getStatus() != OrderStatus.SHIPPING)) {
            log.warn("ShipmentDelivered for order {} which is {}, ignoring", orderId,
                    order == null ? "unknown" : order.getStatus());
            return;
        }
        order.delivered(trackingCode);
        events.publish(order, "OrderDelivered");
    }

    // Someone else's order is reported as missing, so ids cannot be probed.
    private Order ownOrder(UUID orderId, String buyerId) {
        return orders.findById(orderId)
                .filter(order -> order.getBuyerId().equals(buyerId))
                .orElseThrow(() -> new NotFoundException("Order", orderId));
    }

    // A result for an attempt that is not the current one (a duplicate, a late answer) is skipped.
    private Optional<Order> currentAttempt(UUID orderId, UUID attemptId, String messageType) {
        Order order = orders.findById(orderId).orElse(null);
        if (order == null) {
            log.warn("{} for unknown order {}, ignoring", messageType, orderId);
            return Optional.empty();
        }
        if (order.getStatus() != OrderStatus.PAYING || !order.isCurrentAttempt(attemptId)) {
            log.info("{} for attempt {} of order {} which is {}, ignoring", messageType, attemptId, orderId,
                    order.getStatus());
            return Optional.empty();
        }
        return Optional.of(order);
    }

    /**
     * Inventory holds the stock: an order still waiting for it is now reserved, with a time limit to pay. A flash
     * sale order gets less time, so an unpaid slot goes back to the sale sooner.
     */
    @Transactional
    void stockReserved(UUID orderId, Instant now) {
        pendingOrder(orderId, "StockReserved").ifPresent(order -> {
            order.markReserved(now.plus(order.isFlashSale() ? flashSalePaymentDeadline : paymentDeadline));
            events.publish(order, "OrderReserved");
        });
    }

    /** Inventory has not enough stock: an order still waiting for it is cancelled. Nothing was held to release. */
    @Transactional
    void stockReservationFailed(UUID orderId) {
        pendingOrder(orderId, "StockReservationFailed").ifPresent(order -> {
            order.cancel(CancelReason.OUT_OF_STOCK);
            events.publish(order, "OrderCancelled");
        });
    }

    /** Cancels one order whose time to pay has run out. Meant to run in its own transaction per order. */
    @Transactional
    boolean expirePayment(UUID orderId, Instant now) {
        Order order = orders.findById(orderId).orElse(null);
        if (order == null || !order.isPaymentOverdue(now)) {
            return false;
        }
        order.cancel(CancelReason.PAYMENT_EXPIRED);
        commands.releaseStock(order.getId());
        events.publish(order, "OrderCancelled");
        return true;
    }

    // Results that do not apply any more (a duplicate, a late answer for a cancelled order) are skipped.
    private Optional<Order> pendingOrder(UUID orderId, String messageType) {
        Order order = orders.findById(orderId).orElse(null);
        if (order == null) {
            log.warn("{} for unknown order {}, ignoring", messageType, orderId);
            return Optional.empty();
        }
        if (order.getStatus() != OrderStatus.PENDING) {
            log.info("{} for order {} which is {}, ignoring", messageType, orderId, order.getStatus());
            return Optional.empty();
        }
        return Optional.of(order);
    }

    private static Pageable newestFirst(Pageable pageable) {
        return PageRequest.of(pageable.getPageNumber(), pageable.getPageSize(), NEWEST_FIRST);
    }
}
