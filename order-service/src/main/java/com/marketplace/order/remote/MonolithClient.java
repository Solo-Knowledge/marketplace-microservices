package com.marketplace.order.remote;

import java.util.List;
import java.util.UUID;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.service.annotation.GetExchange;

/** The part of the monolith's internal API that checkout uses. Defined here, by the caller. */
interface MonolithClient {

    @GetExchange("/internal/carts/{buyerId}")
    MonolithDtos.CartView cart(@PathVariable String buyerId);

    @GetExchange("/internal/products")
    MonolithDtos.ProductsView products(@RequestParam List<UUID> ids);
}
