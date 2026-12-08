package com.marketplace.cart;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

final class CartDtos {

    private CartDtos() {
    }

    record SetQuantityRequest(@NotNull @Min(1) @Max(99) Integer quantity) {
    }

    /** A product deleted since it was added has {@code available = false} and no price. */
    record CartItemResponse(UUID productId, @Nullable UUID shopId, @Nullable String name,
            @Nullable BigDecimal unitPrice, int quantity, @Nullable BigDecimal lineTotal, boolean available) {
    }

    record CartResponse(List<CartItemResponse> items, BigDecimal total) {
    }
}
