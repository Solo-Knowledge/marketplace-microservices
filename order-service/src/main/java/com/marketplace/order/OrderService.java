package com.marketplace.order;

import com.marketplace.common.error.NotFoundException;
import com.marketplace.common.web.PageResponse;
import com.marketplace.order.OrderDtos.OrderResponse;
import com.marketplace.order.OrderDtos.OrderSummary;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.jspecify.annotations.Nullable;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional(readOnly = true)
class OrderService {

    private static final Sort NEWEST_FIRST = Sort.by(Sort.Direction.DESC, "createdAt", "id");

    private static final Logger log = LoggerFactory.getLogger(OrderService.class);

    private final OrderRepository orders;
    private final OrderEvents events;
    private final SagaCommands commands;

    OrderService(OrderRepository orders, OrderEvents events, SagaCommands commands) {
        this.orders = orders;
        this.events = events;
        this.commands = commands;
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

    /** Inventory holds the stock: an order still waiting for it is now reserved, with a time limit to pay. */
    @Transactional
    void stockReserved(UUID orderId, Instant paymentDeadline) {
        pendingOrder(orderId, "StockReserved").ifPresent(order -> {
            order.markReserved(paymentDeadline);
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
