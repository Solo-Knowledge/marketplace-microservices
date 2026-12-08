package com.marketplace.inventory;

import java.util.UUID;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.service.annotation.GetExchange;

/** The part of the catalog's internal API that inventory uses. Defined here, by the caller. */
interface CatalogClient {

    @GetExchange("/internal/products/{id}")
    ProductOwner product(@PathVariable UUID id);

    /** Only the fields inventory reads; anything else the catalog sends is ignored. */
    record ProductOwner(UUID productId, UUID shopId, String ownerId) {
    }
}
