package com.marketplace.inventory;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;

@SpringBootTest(properties = {TestcontainersConfiguration.NO_REDIS_USER, TestcontainersConfiguration.NO_REDIS_PASSWORD,
        "marketplace.inventory.flash-sale.claim-strategy=pg-atomic"})
class PgAtomicClaimTests extends ClaimStrategyContract {

    @Test
    void strategy_isAtomic() {
        assertThat(strategy).isInstanceOf(PgAtomicClaims.class);
    }
}
