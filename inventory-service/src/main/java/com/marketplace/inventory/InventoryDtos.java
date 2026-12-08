package com.marketplace.inventory;

import com.fasterxml.jackson.annotation.JsonInclude;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

final class InventoryDtos {

    private InventoryDtos() {
    }

    record SetStockRequest(@NotNull @Min(0) @Max(1_000_000) Integer available) {
    }

    record StockResponse(UUID productId, UUID shopId, int available) {

        static StockResponse from(StockItem item) {
            return new StockResponse(item.getProductId(), item.getShopId(), item.getAvailable());
        }
    }

    record ReserveRequest(@NotNull UUID orderId, @NotEmpty @Size(max = 100) List<@Valid @NotNull Line> lines) {

        List<ReservationLine> toLines() {
            return lines.stream().map(line -> new ReservationLine(line.productId(), line.quantity())).toList();
        }
    }

    record Line(@NotNull UUID productId, @NotNull @Min(1) @Max(1_000_000) Integer quantity) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record ReserveResponse(String status, @Nullable List<UUID> shortOf) {

        static ReserveResponse from(ReservationResult result) {
            return switch (result) {
                case ReservationResult.Reserved reserved -> new ReserveResponse("RESERVED", null);
                case ReservationResult.Insufficient insufficient ->
                        new ReserveResponse("INSUFFICIENT", insufficient.productIds());
            };
        }
    }
}
