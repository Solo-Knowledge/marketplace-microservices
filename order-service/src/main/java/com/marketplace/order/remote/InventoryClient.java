package com.marketplace.order.remote;

import java.util.UUID;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.service.annotation.DeleteExchange;
import org.springframework.web.service.annotation.PostExchange;

/** The part of the inventory service's internal API that "Buy now" uses. Defined here, by the caller. */
interface InventoryClient {

    @PostExchange("/internal/flash-sales/{saleId}/claims")
    InventoryDtos.Claim claim(@PathVariable UUID saleId, @RequestBody InventoryDtos.ClaimRequest request);

    @DeleteExchange("/internal/flash-sales/{saleId}/claims/{buyerId}")
    void release(@PathVariable UUID saleId, @PathVariable String buyerId);
}
