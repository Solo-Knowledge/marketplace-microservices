package com.marketplace.inventory;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import java.util.UUID;

final class InventoryDtos {

    private InventoryDtos() {
    }

    record SetStockRequest(@NotNull @Min(0) @Max(1_000_000) Integer available) {
    }

    record StockResponse(UUID productId, UUID shopId, int available) {

        static StockResponse from(StockItem item) {
            return new StockResponse(item.getProductId(), item.getShopId(), item.getAvailable());
        }
    }
}
