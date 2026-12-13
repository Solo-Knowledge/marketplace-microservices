package com.marketplace.inventory;

import java.util.OptionalInt;
import java.util.UUID;
import org.springframework.stereotype.Component;

/** Placeholder until a real claim strategy exists; the task that adds one deletes this class. */
@Component
class NoClaimStrategy implements ClaimStrategy {

    @Override
    public void open(FlashSale sale) {
    }

    @Override
    public void close(UUID saleId) {
    }

    @Override
    public OptionalInt counter(UUID saleId) {
        return OptionalInt.empty();
    }
}
