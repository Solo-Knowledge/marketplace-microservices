package com.marketplace.catalog;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.UUID;

final class ShopDtos {

    private ShopDtos() {
    }

    record CreateShopRequest(
            @NotBlank @Size(max = 100) String name,
            @NotBlank @Size(min = 3, max = 50) @Pattern(regexp = "^[a-z0-9]+(-[a-z0-9]+)*$") String slug) {
    }

    record UpdateShopRequest(@NotBlank @Size(max = 100) String name) {
    }

    record ShopResponse(UUID id, String name, String slug, String ownerId, Instant createdAt,
            Instant updatedAt) {

        static ShopResponse from(Shop shop) {
            return new ShopResponse(shop.getId(), shop.getName(), shop.getSlug(), shop.getOwnerId(),
                    shop.getCreatedAt(), shop.getUpdatedAt());
        }
    }
}
