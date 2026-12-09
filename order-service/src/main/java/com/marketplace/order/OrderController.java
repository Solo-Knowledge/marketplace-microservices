package com.marketplace.order;

import com.marketplace.common.security.CurrentUser;
import com.marketplace.common.web.PageResponse;
import com.marketplace.order.OrderDtos.OrderResponse;
import com.marketplace.order.OrderDtos.OrderSummary;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.data.domain.Pageable;
import org.springframework.http.HttpStatus;
import org.springframework.data.web.PageableDefault;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
class OrderController {

    private final OrderService orders;

    OrderController(OrderService orders) {
        this.orders = orders;
    }

    @GetMapping("/api/orders")
    PageResponse<OrderSummary> list(@PageableDefault(size = 20) Pageable pageable) {
        return orders.listForBuyer(CurrentUser.id(), pageable);
    }

    @GetMapping("/api/orders/{id}")
    OrderResponse get(@PathVariable UUID id) {
        return orders.getForBuyer(id, CurrentUser.id());
    }

    @GetMapping("/api/seller/shops/{shopId}/orders")
    PageResponse<OrderResponse> listForSeller(@PathVariable UUID shopId,
            @RequestParam(required = false) @Nullable OrderStatus status,
            @PageableDefault(size = 20) Pageable pageable) {
        return orders.listForSeller(shopId, status, CurrentUser.id(), pageable);
    }

    @PostMapping("/api/orders/{id}/confirm")
    OrderResponse confirm(@PathVariable UUID id) {
        return orders.confirm(id, CurrentUser.id());
    }

    @PostMapping("/api/orders/{id}/cancel")
    OrderResponse cancel(@PathVariable UUID id) {
        return orders.cancelByBuyer(id, CurrentUser.id());
    }

    @PostMapping("/api/orders/{id}/pay")
    @ResponseStatus(HttpStatus.ACCEPTED)
    OrderResponse pay(@PathVariable UUID id) {
        return orders.pay(id, CurrentUser.id());
    }
}
