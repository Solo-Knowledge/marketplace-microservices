package com.marketplace.inventory;

import com.marketplace.catalog.CatalogApi;
import com.marketplace.common.error.NotFoundException;
import com.marketplace.inventory.InventoryDtos.StockResponse;
import java.util.UUID;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
class InventoryService {

    private final StockItemRepository stockItems;
    private final CatalogApi catalog;

    InventoryService(StockItemRepository stockItems, CatalogApi catalog) {
        this.stockItems = stockItems;
        this.catalog = catalog;
    }

    StockResponse get(UUID productId) {
        return StockResponse.from(require(productId));
    }

    @Transactional
    StockResponse setAvailable(UUID productId, int available, String userId) {
        StockItem item = require(productId);
        if (!catalog.isShopOwner(item.getShopId(), userId)) {
            throw new AccessDeniedException("Product %s belongs to another seller".formatted(productId));
        }
        item.setAvailable(available);
        return StockResponse.from(item);
    }

    // Safe to run twice: the event registry redelivers what it could not mark as completed.
    @Transactional
    void createIfAbsent(UUID productId, UUID shopId) {
        if (!stockItems.existsById(productId)) {
            stockItems.save(new StockItem(productId, shopId));
        }
    }

    private StockItem require(UUID productId) {
        return stockItems.findById(productId).orElseThrow(() -> new NotFoundException("Stock item", productId));
    }
}
