package com.marketplace.catalog;

import static org.springframework.data.domain.Sort.Direction.DESC;

import com.marketplace.catalog.ProductDtos.CreateProductRequest;
import com.marketplace.catalog.ProductDtos.ProductResponse;
import com.marketplace.catalog.ProductDtos.UpdateProductRequest;
import com.marketplace.common.web.PageResponse;
import com.marketplace.common.web.SortAllowList;
import jakarta.validation.Valid;
import java.net.URI;
import java.util.Set;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.data.domain.Pageable;
import org.springframework.data.web.PageableDefault;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/products")
class ProductController {

    private static final Set<String> SORTABLE =
            Set.of("id", "shopId", "name", "description", "price", "createdAt", "updatedAt");

    private final ProductService productService;

    ProductController(ProductService productService) {
        this.productService = productService;
    }

    @PostMapping
    ResponseEntity<ProductResponse> create(@Valid @RequestBody CreateProductRequest request) {
        ProductResponse product = productService.create(request);
        return ResponseEntity.created(URI.create("/api/products/" + product.id())).body(product);
    }

    @GetMapping
    PageResponse<ProductResponse> list(@RequestParam(required = false) @Nullable UUID shopId,
            @PageableDefault(size = 20, sort = "createdAt", direction = DESC) Pageable pageable) {
        SortAllowList.check(pageable, SORTABLE);
        return productService.list(shopId, pageable);
    }

    @GetMapping("/{id}")
    ProductResponse get(@PathVariable UUID id) {
        return productService.get(id);
    }

    @PutMapping("/{id}")
    ProductResponse update(@PathVariable UUID id, @Valid @RequestBody UpdateProductRequest request) {
        return productService.update(id, request);
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void delete(@PathVariable UUID id) {
        productService.delete(id);
    }
}
