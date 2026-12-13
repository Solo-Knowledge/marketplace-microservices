package com.marketplace.inventory;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.server.ResponseStatusException;

/** One attempt only, so buyers who lose the race give up with a 503; nothing is oversold or lost meanwhile. */
@SpringBootTest(properties = {TestcontainersConfiguration.NO_REDIS_USER, TestcontainersConfiguration.NO_REDIS_PASSWORD,
        "marketplace.inventory.flash-sale.claim-strategy=pg-optimistic",
        "marketplace.inventory.flash-sale.optimistic-attempts=1"})
@Import(TestcontainersConfiguration.class)
class PgOptimisticGiveUpTests {

    @Autowired
    FlashSaleClaims claims;

    @Autowired
    ClaimStrategy strategy;

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    FlashSaleRepository saleRepository;

    @Test
    void manyBuyersAtOnce_someGiveUpWith503_neverOversellNorLoseASlot() {
        var sales = new FlashSales(jdbc, saleRepository);
        FlashSale sale = sales.openSale(sales.stockedProduct(20), 10);
        List<String> buyers = IntStream.range(0, 300).mapToObj(i -> "buyer-" + i).toList();

        List<String> outcomes = ClaimStrategyContract.concurrently(50, buyers, buyer -> {
            try {
                claims.claim(sale.getId(), buyer);
                return "CLAIMED";
            } catch (ResponseStatusException ex) {
                assertThat(ex.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
                assertThat(ex.getReason()).isEqualTo("The flash sale is busy, try again");
                return "BUSY";
            } catch (com.marketplace.common.error.ConflictException ex) {
                return ex.code();
            }
        });

        long claimed = outcomes.stream().filter("CLAIMED"::equals).count();
        assertThat(outcomes).filteredOn("BUSY"::equals).isNotEmpty();
        assertThat(claimed).isLessThanOrEqualTo(10);
        assertThat(claimed + strategy.counter(sale.getId()).orElseThrow()).isEqualTo(10);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM flash_sale_claims WHERE flash_sale_id = ?",
                Long.class, sale.getId())).isEqualTo(claimed);
    }
}
