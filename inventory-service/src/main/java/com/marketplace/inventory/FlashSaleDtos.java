package com.marketplace.inventory;

import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

final class FlashSaleDtos {

    private FlashSaleDtos() {
    }

    record CreateFlashSaleRequest(
            @NotNull UUID productId,
            @NotNull @DecimalMin("0.01") @Digits(integer = 12, fraction = 2) BigDecimal price,
            @NotNull @Min(1) @Max(1000) Integer quota,
            @NotNull Instant startsAt,
            @NotNull Instant endsAt) {
    }

    /** {@code remaining} is an estimate: the live counter when there is one, else the column; 0 once ended. */
    record FlashSaleResponse(UUID id, UUID productId, UUID shopId, BigDecimal price, int quota, int remaining,
            Instant startsAt, Instant endsAt, FlashSale.Status status) {
    }
}
