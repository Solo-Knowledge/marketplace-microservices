package com.marketplace.order.remote;

import java.math.BigDecimal;
import java.util.UUID;

/** Only the fields "Buy now" reads; anything else the inventory service sends is ignored. */
public final class InventoryDtos {

    private InventoryDtos() {
    }

    record ClaimRequest(String buyerId) {
    }

    /** The slot is the buyer's: the sale's product and price. */
    public record Claim(UUID flashSaleId, UUID productId, BigDecimal price) {
    }
}
