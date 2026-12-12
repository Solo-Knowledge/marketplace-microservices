package com.marketplace.order.remote;

import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.service.annotation.GetExchange;

/** The part of the cart service's internal API that checkout uses. Defined here, by the caller. */
interface CartClient {

    @GetExchange("/internal/carts/{buyerId}")
    CartDtos.CartView cart(@PathVariable String buyerId);
}
