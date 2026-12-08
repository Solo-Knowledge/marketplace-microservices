package com.marketplace.inventory;

import com.marketplace.catalog.ProductCreated;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.stereotype.Component;

@Component
class ProductCreatedListener {

    private final InventoryService inventory;

    ProductCreatedListener(InventoryService inventory) {
        this.inventory = inventory;
    }

    // Runs after the catalog transaction commits, in its own transaction.
    @ApplicationModuleListener
    void on(ProductCreated event) {
        inventory.createIfAbsent(event.productId(), event.shopId());
    }
}
