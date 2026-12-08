package com.marketplace.catalog;

import com.marketplace.common.error.NotFoundException;
import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

/**
 * Who owns a product, for the inventory service (role {@code service}). Not routed by the gateway.
 */
@RestController
class InternalProductController {

    record ProductOwnerResponse(UUID productId, UUID shopId, String ownerId) {
    }

    private final ProductRepository products;
    private final ShopRepository shops;

    InternalProductController(ProductRepository products, ShopRepository shops) {
        this.products = products;
        this.shops = shops;
    }

    @GetMapping("/internal/products/{id}")
    ProductOwnerResponse product(@PathVariable UUID id) {
        var product = products.findById(id).orElseThrow(() -> new NotFoundException("Product", id));
        // A product cannot outlive its shop (a shop with products cannot be deleted), so this only
        // misses if the shop went away between the two reads.
        var shop = shops.findById(product.getShopId()).orElseThrow(() -> new NotFoundException("Product", id));
        return new ProductOwnerResponse(product.getId(), shop.getId(), shop.getOwnerId());
    }
}
