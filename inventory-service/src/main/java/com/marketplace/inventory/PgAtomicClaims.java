package com.marketplace.inventory;

import java.util.OptionalInt;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;

/** One conditional {@code UPDATE ... WHERE claimable > 0}: the database decides, nothing is read first. */
@Component
@ConditionalOnProperty(name = "marketplace.inventory.flash-sale.claim-strategy", havingValue = "pg-atomic")
class PgAtomicClaims extends PgClaims {

    PgAtomicClaims(JdbcClient jdbc, FlashSaleRepository sales, PlatformTransactionManager tm) {
        super(jdbc, sales, tm);
    }

    @Override
    protected Taken take(UUID saleId) {
        while (true) {
            int changed = jdbc.sql("UPDATE flash_sale_counters SET claimable = claimable - 1, version = version + 1 "
                    + "WHERE flash_sale_id = :sale AND claimable > 0").param("sale", saleId).update();
            if (changed == 1) {
                return Taken.TAKEN;
            }
            // No row changed: no counter, or none left. A counter that appeared since (another buyer's open)
            // with slots in it is simply tried again.
            OptionalInt left = counter(saleId);
            if (left.isEmpty()) {
                return Taken.MISSING;
            }
            if (left.getAsInt() == 0) {
                return Taken.SOLD_OUT;
            }
        }
    }
}
