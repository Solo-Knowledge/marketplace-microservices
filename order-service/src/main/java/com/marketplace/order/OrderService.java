package com.marketplace.order;

import com.marketplace.common.error.NotFoundException;
import com.marketplace.common.web.PageResponse;
import com.marketplace.order.OrderDtos.OrderResponse;
import com.marketplace.order.OrderDtos.OrderSummary;
import java.util.UUID;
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

    private final OrderRepository orders;
    private final OrderEvents events;

    OrderService(OrderRepository orders, OrderEvents events) {
        this.orders = orders;
        this.events = events;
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

    private static Pageable newestFirst(Pageable pageable) {
        return PageRequest.of(pageable.getPageNumber(), pageable.getPageSize(), NEWEST_FIRST);
    }
}
