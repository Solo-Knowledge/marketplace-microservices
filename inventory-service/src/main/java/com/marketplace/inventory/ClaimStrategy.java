package com.marketplace.inventory;

import java.util.OptionalInt;
import java.util.UUID;

/** How buyers claim the units of a flash sale. */
interface ClaimStrategy {

    /** The sale has started (or inventory restarted while it runs): make its counter available. */
    void open(FlashSale sale);

    /** The sale has ended. */
    void close(UUID saleId);

    /** The live number of units left, if this strategy keeps one. */
    OptionalInt counter(UUID saleId);
}
