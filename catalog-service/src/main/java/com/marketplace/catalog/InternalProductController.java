package com.marketplace.catalog;

import com.marketplace.common.error.NotFoundException;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/**
 * Product lookups for the inventory and order services (role {@code service}). Not routed by the gateway.
 */
@RestController
class InternalProductController {

    record ProductOwnerResponse(UUID productId, UUID shopId, String ownerId) {
    }

    record ProductDetails(UUID productId, String name, BigDecimal price, UUID shopId, String shopName,
                          String ownerId) {
    }

    record ProductsResponse(List<ProductDetails> products) {
    }

    private static final int MAX_IDS = 100;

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

    /** Ids that do not exist are left out of the answer. */
    @GetMapping("/internal/products")
    ProductsResponse products(@RequestParam List<UUID> ids) {
        if (ids.isEmpty() || ids.size() > MAX_IDS) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "ids must hold 1 to " + MAX_IDS + " ids");
        }
        Map<UUID, Product> found = products.findAllById(ids).stream()
                .collect(Collectors.toMap(Product::getId, Function.identity()));
        Map<UUID, Shop> shopsById = shops.findAllById(
                found.values().stream().map(Product::getShopId).distinct().toList()).stream()
                .collect(Collectors.toMap(Shop::getId, Function.identity()));
        return new ProductsResponse(ids.stream().distinct()
                .map(found::get)
                .filter(product -> product != null && shopsById.containsKey(product.getShopId()))
                .map(product -> {
                    Shop shop = shopsById.get(product.getShopId());
                    return new ProductDetails(product.getId(), product.getName(), product.getPrice(),
                            shop.getId(), shop.getName(), shop.getOwnerId());
                })
                .toList());
    }
}
