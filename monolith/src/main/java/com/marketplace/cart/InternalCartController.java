package com.marketplace.cart;

import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

/** A buyer's cart as it is stored, for the order service (role {@code service}). Not routed by the gateway. */
@RestController
class InternalCartController {

    record CartLinesResponse(List<CartLine> lines) {
    }

    private final CartApi cart;

    InternalCartController(CartApi cart) {
        this.cart = cart;
    }

    @GetMapping("/internal/carts/{buyerId}")
    CartLinesResponse cart(@PathVariable String buyerId) {
        return new CartLinesResponse(cart.linesOf(buyerId));
    }
}
