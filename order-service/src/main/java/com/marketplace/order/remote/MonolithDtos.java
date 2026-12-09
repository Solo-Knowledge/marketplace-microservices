package com.marketplace.order.remote;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

/** Only the fields checkout reads; anything else the monolith sends is ignored. */
public final class MonolithDtos {

    private MonolithDtos() {
    }

    record CartView(List<CartLine> lines) {
    }

    public record CartLine(UUID productId, int quantity) {
    }

    record ProductsView(List<Product> products) {
    }

    public record Product(UUID productId, String name, BigDecimal price, UUID shopId, String shopName,
            String ownerId) {
    }
}
