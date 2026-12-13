package com.marketplace.inventory;

import java.util.Optional;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;

/** Locks the counter row ({@code FOR UPDATE}) so buyers take their slot one at a time. */
@Component
@ConditionalOnProperty(name = "marketplace.inventory.flash-sale.claim-strategy", havingValue = "pg-pessimistic")
class PgPessimisticClaims extends PgClaims {

    PgPessimisticClaims(JdbcClient jdbc, FlashSaleRepository sales, PlatformTransactionManager tm) {
        super(jdbc, sales, tm);
    }

    @Override
    protected Taken take(UUID saleId) {
        Optional<Integer> claimable = jdbc.sql(
                "SELECT claimable FROM flash_sale_counters WHERE flash_sale_id = :sale FOR UPDATE")
                .param("sale", saleId).query(Integer.class).optional();
        if (claimable.isEmpty()) {
            return Taken.MISSING;
        }
        if (claimable.get() == 0) {
            return Taken.SOLD_OUT;
        }
        jdbc.sql("UPDATE flash_sale_counters SET claimable = claimable - 1, version = version + 1 "
                + "WHERE flash_sale_id = :sale").param("sale", saleId).update();
        return Taken.TAKEN;
    }
}
