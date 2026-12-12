package com.marketplace.cart;

import com.marketplace.cart.CartDtos.CartResponse;
import com.marketplace.cart.CartDtos.SetQuantityRequest;
import com.marketplace.common.security.CurrentUser;
import jakarta.validation.Valid;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/cart")
class CartController {

    private final CartService cart;

    CartController(CartService cart) {
        this.cart = cart;
    }

    @GetMapping
    CartResponse get() {
        return cart.view(CurrentUser.id());
    }

    @PutMapping("/items/{productId}")
    CartResponse setQuantity(@PathVariable UUID productId, @Valid @RequestBody SetQuantityRequest request) {
        return cart.setQuantity(CurrentUser.id(), productId, request.quantity());
    }

    @DeleteMapping("/items/{productId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void remove(@PathVariable UUID productId) {
        cart.remove(CurrentUser.id(), productId);
    }
}
