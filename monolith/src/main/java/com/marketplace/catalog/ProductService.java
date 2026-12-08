package com.marketplace.catalog;

import com.marketplace.catalog.ProductDtos.CreateProductRequest;
import com.marketplace.catalog.ProductDtos.ProductResponse;
import com.marketplace.catalog.ProductDtos.UpdateProductRequest;
import com.marketplace.common.error.NotFoundException;
import com.marketplace.common.security.CurrentUser;
import com.marketplace.common.web.PageResponse;
import java.util.UUID;
import org.hibernate.exception.ConstraintViolationException;
import org.jspecify.annotations.Nullable;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
class ProductService {

    private final ProductRepository productRepository;
    private final ShopService shopService;

    private final ApplicationEventPublisher events;

    ProductService(ProductRepository productRepository, ShopService shopService, ApplicationEventPublisher events) {
        this.events = events;
        this.productRepository = productRepository;
        this.shopService = shopService;
    }

    @Transactional
    ProductResponse create(CreateProductRequest request) {
        shopService.requireOwned(request.shopId(), CurrentUser.id());
        Product product = new Product(request.shopId(), request.name(), request.description(), request.price());
        try {
            productRepository.saveAndFlush(product);
        } catch (DataIntegrityViolationException ex) {
            // The shop was deleted after the check above.
            if (ex.getCause() instanceof ConstraintViolationException violation
                    && "fk_products_shop".equals(violation.getConstraintName())) {
                throw new NotFoundException("Shop", request.shopId());
            }
            throw ex;
        }
        events.publishEvent(new ProductCreated(product.getId(), product.getShopId()));
        return ProductResponse.from(product);
    }

    ProductResponse get(UUID id) {
        return ProductResponse.from(require(id));
    }

    PageResponse<ProductResponse> list(@Nullable UUID shopId, Pageable pageable) {
        Page<Product> products = shopId == null
                ? productRepository.findAll(pageable)
                : productRepository.findByShopId(shopId, pageable);
        return PageResponse.from(products.map(ProductResponse::from));
    }

    @Transactional
    ProductResponse update(UUID id, UpdateProductRequest request) {
        Product product = requireOwned(id);
        product.update(request.name(), request.description(), request.price());
        // Flush so @UpdateTimestamp is set before the response is built.
        productRepository.flush();
        return ProductResponse.from(product);
    }

    @Transactional
    void delete(UUID id) {
        productRepository.delete(requireOwned(id));
    }

    private Product requireOwned(UUID id) {
        Product product = require(id);
        shopService.requireOwned(product.getShopId(), CurrentUser.id());
        return product;
    }

    private Product require(UUID id) {
        return productRepository.findById(id).orElseThrow(() -> new NotFoundException("Product", id));
    }
}
