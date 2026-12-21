package com.marketplace.order;

import com.marketplace.common.security.CurrentUser;
import com.marketplace.order.OrderDtos.OrderResponse;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
class OrderController {

    private final OrderService orders;

    OrderController(OrderService orders) {
        this.orders = orders;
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
