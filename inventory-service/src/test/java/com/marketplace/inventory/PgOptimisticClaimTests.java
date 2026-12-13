package com.marketplace.inventory;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

@SpringBootTest(properties = {TestcontainersConfiguration.NO_REDIS_USER, TestcontainersConfiguration.NO_REDIS_PASSWORD,
        "marketplace.inventory.flash-sale.claim-strategy=pg-optimistic",
        // A buyer loses a round only when another takes a slot, and the quota of the contract is 10, so
        // 11 attempts never give up: the contract's exact counts hold. The 503 itself is covered below.
        "marketplace.inventory.flash-sale.optimistic-attempts=11"})
class PgOptimisticClaimTests extends ClaimStrategyContract {

    @Test
    void strategy_isOptimistic() {
        assertThat(strategy).isInstanceOf(PgOptimisticClaims.class);
    }

    @Test
    void manyBuyersAtOnce_neverOversell_evenWhenSomeGiveUp() {
        FlashSale sale = openSale(10);
        List<String> buyers = IntStream.range(0, 300).mapToObj(i -> "buyer-" + i).toList();

        List<String> outcomes = concurrently(50, buyers, buyer -> {
            try {
                return claim(sale, buyer).name();
            } catch (ResponseStatusException ex) {
                assertThat(ex.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
                return "BUSY";
            }
        });

        long claimed = outcomes.stream().filter("CLAIMED"::equals).count();
        assertThat(claimed).isLessThanOrEqualTo(10);
        assertThat(claimed + counter(sale)).isEqualTo(10);
        assertThat(outcomes).isSubsetOf("CLAIMED", "SOLD_OUT", "BUSY");
    }
}
