package com.marketplace.orderquery;

import com.marketplace.common.error.NotFoundException;
import com.marketplace.common.security.CurrentUser;
import com.marketplace.common.web.PageResponse;
import com.marketplace.orderquery.OrderDtos.OrderResponse;
import com.marketplace.orderquery.OrderDtos.OrderSummary;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.data.domain.Pageable;
import org.springframework.data.web.PageableDefault;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
class OrderController {

    private final OrderViews views;

    OrderController(OrderViews views) {
        this.views = views;
    }

    @GetMapping("/api/orders")
    PageResponse<OrderSummary> list(@PageableDefault(size = 20) Pageable pageable) {
        return views.forBuyer(CurrentUser.id(), pageable);
    }

    // Someone else's order is reported as missing, so ids cannot be probed.
    @GetMapping("/api/orders/{id}")
    OrderResponse get(@PathVariable UUID id) {
        return views.oneForBuyer(id, CurrentUser.id()).orElseThrow(() -> new NotFoundException("Order", id));
    }

    @GetMapping("/api/seller/shops/{shopId}/orders")
    PageResponse<OrderResponse> listForSeller(@PathVariable UUID shopId,
            @RequestParam(required = false) @Nullable OrderStatus status,
            @PageableDefault(size = 20) Pageable pageable) {
        return views.forSeller(shopId, status, CurrentUser.id(), pageable);
    }
}
