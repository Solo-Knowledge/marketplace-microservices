package com.marketplace.inventory;

import com.marketplace.common.error.NotFoundException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Claims gated by PostgreSQL: {@code flash_sale_counters.claimable} holds the slots left and
 * {@code flash_sale_claims} holds each buyer's claim as CLAIMED, USED or RETURNED. What the three strategies
 * share is here; they differ only in {@link #take}, how one slot is taken off the counter. The SQL is kept in
 * the code on purpose, so the difference between the strategies is visible.
 *
 * <p>Every operation is one transaction, or joins the Saga's if one is running (propagation REQUIRED).
 */
abstract class PgClaims implements ClaimStrategy {

    private static final Logger log = LoggerFactory.getLogger(PgClaims.class);

    /** What {@link #take} found. */
    enum Taken {
        /** The counter went down by one. */
        TAKEN,
        SOLD_OUT,
        /** There is no counter row yet. */
        MISSING
    }

    protected final JdbcClient jdbc;
    private final FlashSaleRepository sales;
    private final TransactionTemplate transactions;

    PgClaims(JdbcClient jdbc, FlashSaleRepository sales, PlatformTransactionManager transactionManager) {
        this.jdbc = jdbc;
        this.sales = sales;
        this.transactions = new TransactionTemplate(transactionManager);
    }

    /** Takes one slot off the counter, inside the transaction of the claim. */
    protected abstract Taken take(UUID saleId);

    @Override
    public ClaimOutcome claim(UUID saleId, String buyerId, Instant now) {
        ClaimOutcome outcome = tryClaim(saleId, buyerId, now);
        if (outcome == null) {
            // No counter row (the sale opened before the job reached it): make it, once.
            open(sales.findById(saleId).orElseThrow(() -> new NotFoundException("Flash sale", saleId)));
            outcome = tryClaim(saleId, buyerId, now);
        }
        // Still no counter: only close leaves none that open would not make, so the sale is over.
        return outcome == null ? ClaimOutcome.SOLD_OUT : outcome;
    }

    /** @return null if there is no counter */
    private ClaimOutcome tryClaim(UUID saleId, String buyerId, Instant now) {
        try {
            return transactions.execute(status -> claimOnce(saleId, buyerId, now));
        } catch (DuplicateKeyException ex) {
            // The same buyer, on another thread, took a slot first; this transaction rolled back, slot and all.
            return transactions.execute(status -> existing(saleId, buyerId).orElseThrow(() -> ex));
        }
    }

    /** One transaction of one attempt; the optimistic strategy runs it again in a new transaction. */
    private ClaimOutcome claimOnce(UUID saleId, String buyerId, Instant now) {
        Optional<ClaimOutcome> held = existing(saleId, buyerId);
        if (held.isPresent()) {
            return held.get();
        }
        return switch (take(saleId)) {
            case TAKEN -> {
                jdbc.sql("INSERT INTO flash_sale_claims (flash_sale_id, buyer_id, status, claimed_at) "
                        + "VALUES (:sale, :buyer, 'CLAIMED', :at)")
                        .param("sale", saleId).param("buyer", buyerId).param("at", Timestamp.from(now)).update();
                yield ClaimOutcome.CLAIMED;
            }
            case SOLD_OUT -> ClaimOutcome.SOLD_OUT;
            case MISSING -> null;
        };
    }

    private Optional<ClaimOutcome> existing(UUID saleId, String buyerId) {
        return jdbc.sql("SELECT status FROM flash_sale_claims WHERE flash_sale_id = :sale AND buyer_id = :buyer")
                .param("sale", saleId).param("buyer", buyerId).query(String.class).optional()
                .map(status -> "RETURNED".equals(status) ? ClaimOutcome.ALREADY_USED : ClaimOutcome.CLAIMED);
    }

    @Override
    public void open(FlashSale sale) {
        UUID id = sale.getId();
        int created = transactions.execute(status -> jdbc.sql("""
                INSERT INTO flash_sale_counters (flash_sale_id, claimable, version)
                SELECT f.id, GREATEST(0, f.remaining - (SELECT count(*) FROM flash_sale_claims c
                                                         WHERE c.flash_sale_id = f.id AND c.status = 'CLAIMED')), 0
                FROM flash_sales f WHERE f.id = :sale
                ON CONFLICT DO NOTHING""").param("sale", id).update());
        if (created > 0) {
            log.info("Flash sale {} counter set to {}", id, counter(id).orElse(-1));
        }
    }

    @Override
    public void markUsed(UUID saleId, String buyerId) {
        transactions.executeWithoutResult(status -> {
            int changed = jdbc.sql("UPDATE flash_sale_claims SET status = 'USED' "
                    + "WHERE flash_sale_id = :sale AND buyer_id = :buyer AND status = 'CLAIMED'")
                    .param("sale", saleId).param("buyer", buyerId).update();
            if (changed == 0) {
                // No claim at all is recorded as USED too; USED and RETURNED stay.
                jdbc.sql("INSERT INTO flash_sale_claims (flash_sale_id, buyer_id, status, claimed_at) "
                        + "VALUES (:sale, :buyer, 'USED', now()) ON CONFLICT DO NOTHING")
                        .param("sale", saleId).param("buyer", buyerId).update();
            }
        });
    }

    @Override
    public void reopen(UUID saleId, String buyerId) {
        transactions.executeWithoutResult(status -> {
            int changed = jdbc.sql("UPDATE flash_sale_claims SET status = 'RETURNED' "
                    + "WHERE flash_sale_id = :sale AND buyer_id = :buyer AND status = 'USED'")
                    .param("sale", saleId).param("buyer", buyerId).update();
            if (changed == 1) {
                giveBack(saleId, 1);
            }
        });
    }

    @Override
    public void release(UUID saleId, String buyerId) {
        transactions.executeWithoutResult(status -> {
            int dropped = jdbc.sql("DELETE FROM flash_sale_claims "
                    + "WHERE flash_sale_id = :sale AND buyer_id = :buyer AND status = 'CLAIMED'")
                    .param("sale", saleId).param("buyer", buyerId).update();
            if (dropped == 1) {
                giveBack(saleId, 1);
            }
        });
    }

    @Override
    public int returnExpired(UUID saleId, Instant claimedBefore) {
        Integer returned = transactions.execute(status -> {
            int n = jdbc.sql("UPDATE flash_sale_claims SET status = 'RETURNED' "
                    + "WHERE flash_sale_id = :sale AND status = 'CLAIMED' AND claimed_at < :before RETURNING buyer_id")
                    .param("sale", saleId).param("before", Timestamp.from(claimedBefore))
                    .query(String.class).list().size();
            if (n > 0) {
                giveBack(saleId, n);
            }
            return n;
        });
        return returned == null ? 0 : returned;
    }

    @Override
    public void close(UUID saleId) {
        transactions.executeWithoutResult(status -> jdbc.sql(
                "UPDATE flash_sale_counters SET claimable = 0, version = version + 1 WHERE flash_sale_id = :sale")
                .param("sale", saleId).update());
    }

    @Override
    public OptionalInt counter(UUID saleId) {
        return jdbc.sql("SELECT claimable FROM flash_sale_counters WHERE flash_sale_id = :sale")
                .param("sale", saleId).query(Integer.class).optional()
                .map(OptionalInt::of).orElse(OptionalInt.empty());
    }

    /** A missing counter row is left missing: its creation reads the unit back from the database. */
    private void giveBack(UUID saleId, int slots) {
        jdbc.sql("UPDATE flash_sale_counters SET claimable = claimable + :n, version = version + 1 "
                + "WHERE flash_sale_id = :sale").param("n", slots).param("sale", saleId).update();
    }
}
