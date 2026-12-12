package com.marketplace.cart;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.service.annotation.GetExchange;

/** The part of the catalog's internal API that the cart uses. Defined here, by the caller. */
interface CatalogClient {

    @GetExchange("/internal/products")
    ProductsView products(@RequestParam List<UUID> ids);

    record ProductsView(List<Product> products) {
    }

    /** Only the fields the cart reads; anything else the catalog sends is ignored. */
    record Product(UUID productId, String name, BigDecimal price, UUID shopId) {
    }
}
