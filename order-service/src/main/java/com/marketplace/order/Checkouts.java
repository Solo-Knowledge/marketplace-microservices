package com.marketplace.order;

import java.util.Optional;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * The record of checkouts that created orders. The unique constraints on (buyer, cart version) and
 * (buyer, Idempotency-Key) are what let only one of several concurrent checkouts succeed.
 */
@Component
class Checkouts {

    private final JdbcTemplate jdbc;

    Checkouts(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    Optional<UUID> byKey(String buyerId, String key) {
        return jdbc.queryForList("SELECT checkout_id FROM checkouts WHERE buyer_id = ? AND idempotency_key = ?",
                UUID.class, buyerId, key).stream().findFirst();
    }

    Optional<UUID> byCartVersion(String buyerId, long cartVersion) {
        return jdbc.queryForList("SELECT checkout_id FROM checkouts WHERE buyer_id = ? AND cart_version = ?",
                UUID.class, buyerId, cartVersion).stream().findFirst();
    }

    /** Throws {@code DuplicateKeyException} when this cart version or key already has a checkout. */
    void record(UUID checkoutId, String buyerId, long cartVersion, @Nullable String key) {
        jdbc.update("INSERT INTO checkouts (checkout_id, buyer_id, cart_version, idempotency_key) "
                + "VALUES (?, ?, ?, ?)", checkoutId, buyerId, cartVersion, key);
    }
}
