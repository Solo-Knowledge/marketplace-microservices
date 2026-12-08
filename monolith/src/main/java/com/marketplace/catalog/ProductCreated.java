package com.marketplace.catalog;

import java.util.UUID;

/** Published in the transaction that creates a product. */
public record ProductCreated(UUID productId, UUID shopId) {
}
