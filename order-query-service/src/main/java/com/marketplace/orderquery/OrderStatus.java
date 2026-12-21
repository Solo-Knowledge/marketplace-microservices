package com.marketplace.orderquery;

/** Only validates the {@code status} filter; the read model itself keeps the status as sent. */
enum OrderStatus {
    PENDING, RESERVED, PAYING, PAID, SELLER_CONFIRMED, SHIPPING, DELIVERED, CANCELLED
}
