package com.marketplace.order;

import com.marketplace.catalog.CatalogApi;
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
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional(readOnly = true)
class OrderService {

    private static final Sort NEWEST_FIRST = Sort.by(Sort.Direction.DESC, "createdAt", "id");

    private final OrderRepository orders;
    private final CatalogApi catalog;

    OrderService(OrderRepository orders, CatalogApi catalog) {
        this.orders = orders;
        this.catalog = catalog;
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

    PageResponse<OrderResponse> listForShop(UUID shopId, @Nullable OrderStatus status, String sellerId,
            Pageable pageable) {
        requireShopOwner(shopId, sellerId);
        Page<Order> page = status == null
                ? orders.findByShopId(shopId, newestFirst(pageable))
                : orders.findByShopIdAndStatus(shopId, status, newestFirst(pageable));
        return PageResponse.from(page.map(OrderResponse::from));
    }

    @Transactional
    OrderResponse confirm(UUID orderId, String sellerId) {
        Order order = orders.findById(orderId).orElseThrow(() -> new NotFoundException("Order", orderId));
        requireShopOwner(order.getShopId(), sellerId);
        order.confirmBySeller();
        // Flush so @UpdateTimestamp is set before the response is built.
        orders.flush();
        return OrderResponse.from(order);
    }

    private void requireShopOwner(UUID shopId, String userId) {
        if (!catalog.isShopOwner(shopId, userId)) {
            throw new AccessDeniedException("Shop %s belongs to another seller".formatted(shopId));
        }
    }

    private static Pageable newestFirst(Pageable pageable) {
        return PageRequest.of(pageable.getPageNumber(), pageable.getPageSize(), NEWEST_FIRST);
    }
}
