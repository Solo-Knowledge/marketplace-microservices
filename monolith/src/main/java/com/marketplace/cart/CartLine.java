package com.marketplace.cart;

import java.util.UUID;

public record CartLine(UUID productId, int quantity) {
}
