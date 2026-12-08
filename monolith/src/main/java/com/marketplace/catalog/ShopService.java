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

    ShopService(ShopRepository shopRepository) {
        this.shopRepository = shopRepository;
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
        shopRepository.delete(require(id));
    }

    Shop require(UUID id) {
        return shopRepository.findById(id).orElseThrow(() -> new NotFoundException("Shop", id));
    }
}
