package com.marketplace.inventory;

/** What a claim strategy answers when a buyer asks for a slot of a flash sale. */
enum ClaimOutcome {
    /** The buyer holds a slot: taken now, or already held (claiming again is idempotent). */
    CLAIMED,
    /** No slot left. */
    SOLD_OUT,
    /** The buyer had a slot and gave it back (lease expired or order returned): one per buyer. */
    ALREADY_USED
}
