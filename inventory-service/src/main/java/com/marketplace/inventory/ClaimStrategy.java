package com.marketplace.inventory;

import java.time.Instant;
import java.util.OptionalInt;
import java.util.UUID;

/**
 * How buyers claim the units of a flash sale: one slot per buyer, never more slots than the counter holds.
 * The semantics are the same for every strategy (plan 5b, claim semantics table).
 */
interface ClaimStrategy {

    /** Takes a slot for the buyer if they have none yet; the caller has already checked the sale is open. */
    ClaimOutcome claim(UUID saleId, String buyerId, Instant now);

    /** The sale has started (or inventory restarted while it runs): make its counter available, if missing. */
    void open(FlashSale sale);

    /** The buyer's order reserved its unit: CLAIMED becomes USED. Runs inside the Saga's transaction; repeatable. */
    void markUsed(UUID saleId, String buyerId);

    /** The buyer's unit came back while the sale runs: USED becomes RETURNED, freeing the slot once. Repeatable. */
    void reopen(UUID saleId, String buyerId);

    /**
     * Buy now failed after the claim, with no order for it: CLAIMED is dropped and the slot given back, so the
     * buyer (or anyone) can claim it again. USED, RETURNED and no claim stay as they are. Repeatable.
     */
    void release(UUID saleId, String buyerId);

    /** Claims made before {@code claimedBefore} that no order used are returned; @return how many */
    int returnExpired(UUID saleId, Instant claimedBefore);

    /** The sale has ended. */
    void close(UUID saleId);

    /** The live number of units left, if this strategy keeps one. */
    OptionalInt counter(UUID saleId);
}
