package com.marketplace.catalog;

import com.marketplace.catalog.ShopDtos.CreateShopRequest;
import com.marketplace.catalog.ShopDtos.ShopResponse;
import com.marketplace.catalog.ShopDtos.UpdateShopRequest;
import com.marketplace.common.error.ConflictException;
import com.marketplace.common.error.NotFoundException;
import com.marketplace.common.web.PageResponse;
import java.util.UUID;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
class ShopService {

    private final ShopRepository shopRepository;
    private final ProductRepository productRepository;

    ShopService(ShopRepository shopRepository, ProductRepository productRepository) {
        this.shopRepository = shopRepository;
        this.productRepository = productRepository;
    }

    // No "slug exists?" check first: two concurrent requests would both pass it.
    // The unique constraint is the source of truth.
    ShopResponse create(CreateShopRequest request) {
        try {
            return ShopResponse.from(shopRepository.saveAndFlush(new Shop(request.name(), request.slug())));
        } catch (DataIntegrityViolationException ex) {
            throw new ConflictException("Slug '%s' is already taken".formatted(request.slug()));
        }
    }

    ShopResponse get(UUID id) {
        return ShopResponse.from(require(id));
    }

    PageResponse<ShopResponse> list(Pageable pageable) {
        return PageResponse.from(shopRepository.findAll(pageable).map(ShopResponse::from));
    }

    @Transactional
    ShopResponse rename(UUID id, UpdateShopRequest request) {
        Shop shop = require(id);
        shop.rename(request.name());
        // Flush so @UpdateTimestamp is set before the response is built.
        shopRepository.flush();
        return ShopResponse.from(shop);
    }

    @Transactional
    void delete(UUID id) {
        Shop shop = require(id);
        // The ON DELETE RESTRICT foreign key is the last line of defence.
        if (productRepository.existsByShopId(id)) {
            throw new ConflictException("Shop %s still has products; delete them first".formatted(id));
        }
        shopRepository.delete(shop);
    }

    Shop require(UUID id) {
        return shopRepository.findById(id).orElseThrow(() -> new NotFoundException("Shop", id));
    }
}
