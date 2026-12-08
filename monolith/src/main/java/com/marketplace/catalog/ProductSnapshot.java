package com.marketplace.catalog;

import java.math.BigDecimal;
import java.util.UUID;

/** A product as it is right now. Callers that need it to stay fixed must copy the values. */
public record ProductSnapshot(UUID productId, UUID shopId, String name, BigDecimal price) {
}
