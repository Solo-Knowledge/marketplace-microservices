package com.marketplace.order.remote;

import java.util.List;
import java.util.UUID;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.service.annotation.GetExchange;

/** The part of the catalog service's internal API that checkout uses. Defined here, by the caller. */
interface CatalogClient {

    @GetExchange("/internal/products")
    CatalogDtos.ProductsView products(@RequestParam List<UUID> ids);
}
