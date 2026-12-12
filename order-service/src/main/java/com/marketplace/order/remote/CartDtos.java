package com.marketplace.order.remote;

import java.util.List;
import java.util.UUID;

/** Only the fields checkout reads; anything else the cart service sends is ignored. */
public final class CartDtos {

    private CartDtos() {
    }

    public record CartView(long version, List<CartLine> lines) {
    }

    public record CartLine(UUID productId, int quantity) {
    }
}
