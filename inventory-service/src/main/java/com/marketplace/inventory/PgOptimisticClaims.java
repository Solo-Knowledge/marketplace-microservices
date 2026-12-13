package com.marketplace.inventory;

import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.web.server.ResponseStatusException;

/**
 * Reads the counter and its version without a lock, then updates {@code WHERE version = ?}. A buyer who loses
 * the race starts again in a new transaction, up to {@code optimistic-attempts} times, then gets a 503.
 */
@Component
@ConditionalOnProperty(name = "marketplace.inventory.flash-sale.claim-strategy", havingValue = "pg-optimistic")
class PgOptimisticClaims extends PgClaims {

    private final int attempts;

    PgOptimisticClaims(JdbcClient jdbc, FlashSaleRepository sales, PlatformTransactionManager tm,
            @Value("${marketplace.inventory.flash-sale.optimistic-attempts:5}") int attempts) {
        super(jdbc, sales, tm);
        this.attempts = attempts;
    }

    @Override
    public ClaimOutcome claim(UUID saleId, String buyerId, Instant now) {
        // Each try of the parent is one transaction; a lost race rolls it back and the next try is a new one.
        for (int attempt = 1; attempt <= attempts; attempt++) {
            try {
                return super.claim(saleId, buyerId, now);
            } catch (LostRace ex) {
                // try again
            }
        }
        throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "The flash sale is busy, try again");
    }

    @Override
    protected Taken take(UUID saleId) {
        Optional<Map<String, Object>> row = jdbc.sql(
                "SELECT claimable, version FROM flash_sale_counters WHERE flash_sale_id = :sale")
                .param("sale", saleId).query().listOfRows().stream().findFirst();
        if (row.isEmpty()) {
            return Taken.MISSING;
        }
        if (((Number) row.get().get("claimable")).intValue() == 0) {
            return Taken.SOLD_OUT;
        }
        int changed = jdbc.sql("UPDATE flash_sale_counters SET claimable = claimable - 1, version = version + 1 "
                + "WHERE flash_sale_id = :sale AND version = :version")
                .param("sale", saleId).param("version", ((Number) row.get().get("version")).longValue()).update();
        if (changed == 0) {
            throw new LostRace();
        }
        return Taken.TAKEN;
    }

    /** Thrown inside the transaction so it rolls back before the next attempt. */
    private static final class LostRace extends RuntimeException {
        LostRace() {
            super(null, null, false, false);
        }
    }
}
