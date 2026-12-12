package com.marketplace.cart;

import com.marketplace.cart.CartDtos.InternalCartResponse;
import com.marketplace.cart.CartDtos.InternalLine;
import com.marketplace.cart.CartStore.StoredCart;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

/** A buyer's cart as it is stored, for the order service (role {@code service}). Not routed by the gateway. */
@RestController
class InternalCartController {

    private final CartService cart;

    InternalCartController(CartService cart) {
        this.cart = cart;
    }

    @GetMapping("/internal/carts/{buyerId}")
    InternalCartResponse cart(@PathVariable String buyerId) {
        StoredCart stored = cart.stored(buyerId);
        return new InternalCartResponse(stored.version(),
                stored.lines().stream().map(line -> new InternalLine(line.productId(), line.quantity())).toList());
    }
}
