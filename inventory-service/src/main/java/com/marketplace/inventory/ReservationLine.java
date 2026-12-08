package com.marketplace.inventory;

import java.util.UUID;

public record ReservationLine(UUID productId, int quantity) {
}
