package com.marketplace.inventory;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;

@SpringBootTest(properties = {TestcontainersConfiguration.NO_REDIS_USER, TestcontainersConfiguration.NO_REDIS_PASSWORD,
        "marketplace.inventory.flash-sale.claim-strategy=pg-optimistic",
        // A buyer loses a round only when another takes a slot, and the contract's quota is 10, so 11 attempts
        // never give up and the contract's exact counts hold. Giving up is tested in PgOptimisticGiveUpTests.
        "marketplace.inventory.flash-sale.optimistic-attempts=11"})
class PgOptimisticClaimTests extends ClaimStrategyContract {

    @Test
    void strategy_isOptimistic() {
        assertThat(strategy).isInstanceOf(PgOptimisticClaims.class);
    }
}
