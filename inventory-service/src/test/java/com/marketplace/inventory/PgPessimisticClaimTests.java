package com.marketplace.inventory;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;

@SpringBootTest(properties = {TestcontainersConfiguration.NO_REDIS_USER, TestcontainersConfiguration.NO_REDIS_PASSWORD,
        "marketplace.inventory.flash-sale.claim-strategy=pg-pessimistic"})
class PgPessimisticClaimTests extends ClaimStrategyContract {

    @Test
    void strategy_isPessimistic() {
        assertThat(strategy).isInstanceOf(PgPessimisticClaims.class);
    }
}
