package com.marketplace.inventory;

import com.marketplace.common.security.CurrentUser;
import com.marketplace.inventory.InventoryDtos.SetStockRequest;
import com.marketplace.inventory.InventoryDtos.StockResponse;
import jakarta.validation.Valid;
import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/inventory")
class InventoryController {

    private final InventoryService inventory;

    InventoryController(InventoryService inventory) {
        this.inventory = inventory;
    }

    @GetMapping("/{productId}")
    StockResponse get(@PathVariable UUID productId) {
        return inventory.get(productId);
    }

    @PutMapping("/{productId}")
    StockResponse setAvailable(@PathVariable UUID productId, @Valid @RequestBody SetStockRequest request) {
        return inventory.setAvailable(productId, request.available(), CurrentUser.id());
    }
}
