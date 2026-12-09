package com.marketplace.order;

import com.marketplace.common.security.CurrentUser;
import com.marketplace.order.OrderDtos.CheckoutResponse;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
class CheckoutController {

    private final CheckoutService checkout;

    CheckoutController(CheckoutService checkout) {
        this.checkout = checkout;
    }

    @PostMapping("/api/checkout")
    CheckoutResponse checkout() {
        return checkout.checkout(CurrentUser.id());
    }
}
