package com.marketplace.orderquery;

import com.marketplace.common.error.NotFoundException;
import com.marketplace.common.security.CurrentUser;
import com.marketplace.common.web.PageResponse;
import com.marketplace.orderquery.OrderDtos.BuyerOrderResponse;
import com.marketplace.orderquery.OrderDtos.OrderResponse;
import com.marketplace.orderquery.OrderDtos.OrderSummary;
import com.marketplace.orderquery.SummaryDtos.ShopSummary;
import java.time.LocalDate;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.RequestParam;
import jakarta.validation.Valid;
import org.springdoc.core.annotations.ParameterObject;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.data.domain.Pageable;
import org.springframework.data.web.PageableDefault;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

@RestController
class OrderController {

    private final OrderViews views;

    private final ShopSummaries summaries;

    OrderController(OrderViews views, ShopSummaries summaries) {
        this.views = views;
        this.summaries = summaries;
    }

    @GetMapping("/api/orders")
    PageResponse<OrderSummary> list(@PageableDefault(size = 20) Pageable pageable) {
        return views.forBuyer(CurrentUser.id(), pageable);
    }

    // Someone else's order is reported as missing, so ids cannot be probed.
    @GetMapping("/api/orders/{id}")
    BuyerOrderResponse get(@PathVariable UUID id) {
        return views.oneForBuyer(id, CurrentUser.id()).orElseThrow(() -> new NotFoundException("Order", id));
    }

    @GetMapping("/api/seller/shops/{shopId}/orders/summary")
    ShopSummary summary(@PathVariable UUID shopId,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) @Nullable LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) @Nullable LocalDate to) {
        return summaries.of(shopId, CurrentUser.id(), DayRange.forSummary(from, to, LocalDate.now(DayRange.ZONE)));
    }

    @GetMapping("/api/seller/shops/{shopId}/orders")
    PageResponse<OrderResponse> listForSeller(@PathVariable UUID shopId,
            @Valid @ModelAttribute @ParameterObject OrderFilter filter,
            @PageableDefault(size = 20) Pageable pageable) {
        if (filter.minTotal() != null && filter.maxTotal() != null
                && filter.minTotal().compareTo(filter.maxTotal()) > 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "minTotal must not be above maxTotal");
        }
        return views.forSeller(shopId, CurrentUser.id(), filter, pageable);
    }
}
