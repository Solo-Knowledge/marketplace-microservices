package com.marketplace.inventory;

import com.marketplace.common.error.ConflictException;
import com.marketplace.inventory.FlashSaleTerms.Terms;
import java.time.Instant;
import java.util.UUID;
import org.springframework.stereotype.Service;

/** A buyer claims one slot of a flash sale, before order-service creates the order for it. */
@Service
class FlashSaleClaims {

    static final String SOLD_OUT = "SOLD_OUT";
    static final String SALE_NOT_OPEN = "SALE_NOT_OPEN";
    static final String ALREADY_USED = "ALREADY_USED";

    private final FlashSaleTerms terms;
    private final ClaimStrategy strategy;

    FlashSaleClaims(FlashSaleTerms terms, ClaimStrategy strategy) {
        this.terms = terms;
        this.strategy = strategy;
    }

    /** @return the terms the order is placed on; throws {@link ConflictException} with a code if no slot */
    Terms claim(UUID saleId, String buyerId) {
        Terms sale = terms.of(saleId);
        Instant now = Instant.now();
        // Decided by the clock, before the strategy: the job that opens and ends sales runs a little later.
        if (!sale.isOpenAt(now)) {
            throw new ConflictException("The flash sale is not open", SALE_NOT_OPEN);
        }
        return switch (strategy.claim(saleId, buyerId, now)) {
            case CLAIMED -> sale;
            case SOLD_OUT -> throw new ConflictException("The flash sale is sold out", SOLD_OUT);
            case ALREADY_USED -> throw new ConflictException("You already used your claim on this flash sale",
                    ALREADY_USED);
        };
    }

    /** Buy now failed after the claim: the slot goes back unless an order already used it. Repeatable. */
    void release(UUID saleId, String buyerId) {
        strategy.release(saleId, buyerId);
    }
}
