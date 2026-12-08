package com.marketplace.catalog;

import java.util.Collection;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.stereotype.Component;

@Component
class CatalogApiImpl implements CatalogApi {

    private final ProductRepository productRepository;
    private final ShopRepository shopRepository;

    CatalogApiImpl(ProductRepository productRepository, ShopRepository shopRepository) {
        this.productRepository = productRepository;
        this.shopRepository = shopRepository;
    }

    @Override
    public Map<UUID, ProductSnapshot> findProducts(Collection<UUID> ids) {
        return productRepository.findAllById(ids).stream()
                .map(product -> new ProductSnapshot(product.getId(), product.getShopId(), product.getName(),
                        product.getPrice()))
                .collect(Collectors.toMap(ProductSnapshot::productId, Function.identity()));
    }

    @Override
    public boolean isShopOwner(UUID shopId, String userId) {
        return shopRepository.findById(shopId).map(shop -> shop.getOwnerId().equals(userId)).orElse(false);
    }
}
