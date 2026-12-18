package com.marketplace.catalog;

import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

final class ProductDtos {

    private ProductDtos() {
    }

    record CreateProductRequest(
            @NotNull UUID shopId,
            @NotBlank @Size(max = 200) String name,
            @Size(max = 2000) String description,
            @NotNull @DecimalMin("0.01") @Digits(integer = 12, fraction = 2) BigDecimal price) {
    }

    record UpdateProductRequest(
            @NotBlank @Size(max = 200) String name,
            @Size(max = 2000) String description,
            @NotNull @DecimalMin("0.01") @Digits(integer = 12, fraction = 2) BigDecimal price) {
    }

    record ProductResponse(UUID id, UUID shopId, String name, String description, BigDecimal price,
            Instant createdAt, Instant updatedAt) {

        static ProductResponse from(Product product) {
            return new ProductResponse(product.getId(), product.getShopId(), product.getName(),
                    product.getDescription(), product.getPrice(), product.getCreatedAt(), product.getUpdatedAt());
        }
    }
}
