package com.marketplace.inventory;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.marketplace.common.error.ConflictException;
import com.marketplace.common.error.NotFoundException;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.function.Function;
import java.util.stream.IntStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * What every claim strategy must do (the claim semantics table of plan 5b). Each subclass is a
 * {@code @SpringBootTest} that picks its strategy with {@code marketplace.inventory.flash-sale.claim-strategy}.
 */
@Import(TestcontainersConfiguration.class)
abstract class ClaimStrategyContract {

    @Autowired
    FlashSaleClaims claims;

    @Autowired
    ClaimStrategy strategy;

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    FlashSaleRepository saleRepository;

    FlashSales sales;

    @BeforeEach
    void setUpSales() {
        sales = new FlashSales(jdbc, saleRepository);
    }

    @Test
    void concurrentClaims_exactlyQuotaSucceed() {
        FlashSale sale = openSale(10);
        List<String> buyers = IntStream.range(0, 300).mapToObj(i -> "buyer-" + i).toList();

        List<ClaimOutcome> outcomes = concurrently(50, buyers, buyer -> claim(sale, buyer));

        assertThat(outcomes).filteredOn(ClaimOutcome.CLAIMED::equals).hasSize(10);
        assertThat(outcomes).filteredOn(ClaimOutcome.SOLD_OUT::equals).hasSize(290);
        assertThat(counter(sale)).isZero();
    }

    @Test
    void sameBuyerAtOnce_claimsOneSlot() {
        FlashSale sale = openSale(10);
        List<String> buyers = IntStream.range(0, 20).mapToObj(i -> "only-buyer").toList();

        List<ClaimOutcome> outcomes = concurrently(20, buyers, buyer -> claim(sale, buyer));

        assertThat(outcomes).containsOnly(ClaimOutcome.CLAIMED);
        assertThat(counter(sale)).isEqualTo(9);
    }

    @Test
    void claimAgain_whileClaimedOrUsed_succeedsWithoutTakingASlot() {
        FlashSale sale = openSale(10);

        assertThat(claim(sale, "a")).isEqualTo(ClaimOutcome.CLAIMED);
        assertThat(claim(sale, "a")).isEqualTo(ClaimOutcome.CLAIMED);
        strategy.markUsed(sale.getId(), "a");
        assertThat(claim(sale, "a")).isEqualTo(ClaimOutcome.CLAIMED);
        assertThat(counter(sale)).isEqualTo(9);
    }

    @Test
    void claimAgain_afterReturned_isAlreadyUsed() {
        FlashSale sale = openSale(10);
        assertThat(claim(sale, "a")).isEqualTo(ClaimOutcome.CLAIMED);

        assertThat(strategy.returnExpired(sale.getId(), Instant.now().plusSeconds(1))).isEqualTo(1);

        assertThat(claim(sale, "a")).isEqualTo(ClaimOutcome.ALREADY_USED);
        assertThat(counter(sale)).isEqualTo(10);
    }

    @Test
    void claimAgain_afterReopen_isAlreadyUsed() {
        FlashSale sale = openSale(10);
        assertThat(claim(sale, "a")).isEqualTo(ClaimOutcome.CLAIMED);
        strategy.markUsed(sale.getId(), "a");

        strategy.reopen(sale.getId(), "a");

        assertThat(counter(sale)).isEqualTo(10);
        assertThat(claim(sale, "a")).isEqualTo(ClaimOutcome.ALREADY_USED);
    }

    @Test
    void reopen_twice_addsOneSlot() {
        FlashSale sale = openSale(10);
        assertThat(claim(sale, "a")).isEqualTo(ClaimOutcome.CLAIMED);
        strategy.markUsed(sale.getId(), "a");

        strategy.reopen(sale.getId(), "a");
        strategy.reopen(sale.getId(), "a");

        assertThat(counter(sale)).isEqualTo(10);
    }

    @Test
    void returnExpired_returnsOnlyClaimedOnes_once() {
        FlashSale sale = openSale(10);
        assertThat(claim(sale, "a")).isEqualTo(ClaimOutcome.CLAIMED);
        assertThat(claim(sale, "b")).isEqualTo(ClaimOutcome.CLAIMED);
        strategy.markUsed(sale.getId(), "b");

        assertThat(strategy.returnExpired(sale.getId(), Instant.now().plusSeconds(1))).isEqualTo(1);
        assertThat(strategy.returnExpired(sale.getId(), Instant.now().plusSeconds(1))).isZero();

        assertThat(counter(sale)).isEqualTo(9);
    }

    @Test
    void release_whileClaimed_givesTheSlotBack_andTheBuyerMayClaimAgain() {
        FlashSale sale = openSale(1);
        assertThat(claim(sale, "a")).isEqualTo(ClaimOutcome.CLAIMED);

        strategy.release(sale.getId(), "a");

        assertThat(counter(sale)).isEqualTo(1);
        assertThat(claim(sale, "a")).isEqualTo(ClaimOutcome.CLAIMED);
        assertThat(counter(sale)).isZero();
    }

    @Test
    void release_twice_addsOneSlot() {
        FlashSale sale = openSale(10);
        assertThat(claim(sale, "a")).isEqualTo(ClaimOutcome.CLAIMED);

        strategy.release(sale.getId(), "a");
        strategy.release(sale.getId(), "a");

        assertThat(counter(sale)).isEqualTo(10);
    }

    @Test
    void release_afterUsed_changesNothing() {
        FlashSale sale = openSale(10);
        assertThat(claim(sale, "a")).isEqualTo(ClaimOutcome.CLAIMED);
        strategy.markUsed(sale.getId(), "a");

        strategy.release(sale.getId(), "a");

        assertThat(counter(sale)).isEqualTo(9);
        assertThat(claim(sale, "a")).isEqualTo(ClaimOutcome.CLAIMED);
        assertThat(counter(sale)).isEqualTo(9);
    }

    @Test
    void release_withoutAClaim_changesNothing() {
        FlashSale sale = openSale(10);
        assertThat(claim(sale, "a")).isEqualTo(ClaimOutcome.CLAIMED);

        strategy.release(sale.getId(), "nobody");

        assertThat(counter(sale)).isEqualTo(9);
    }

    @Test
    void soldOut_whenCounterIsZero() {
        FlashSale sale = openSale(1);

        assertThat(claim(sale, "a")).isEqualTo(ClaimOutcome.CLAIMED);
        assertThat(claim(sale, "b")).isEqualTo(ClaimOutcome.SOLD_OUT);
    }

    @Test
    void beforeStartOrAfterEnd_isSaleNotOpen() {
        UUID productId = sales.stockedProduct(50);
        Instant now = Instant.now();
        FlashSale notYet = sales.sale(productId, 5, now.plus(1, ChronoUnit.HOURS), now.plus(2, ChronoUnit.HOURS));
        FlashSale over = sales.sale(sales.stockedProduct(50), 5, now.minus(2, ChronoUnit.HOURS),
                now.minus(1, ChronoUnit.SECONDS));

        assertSaleNotOpen(notYet);
        assertSaleNotOpen(over);
    }

    @Test
    void unknownSale_is404() {
        assertThatThrownBy(() -> claims.claim(UUID.randomUUID(), "a")).isInstanceOf(NotFoundException.class);
    }

    FlashSale openSale(int quota) {
        return sales.openSale(sales.stockedProduct(quota + 10), quota);
    }

    /** The outcome as the claim API reports it: claimed, or the code of the 409. */
    ClaimOutcome claim(FlashSale sale, String buyerId) {
        try {
            claims.claim(sale.getId(), buyerId);
            return ClaimOutcome.CLAIMED;
        } catch (ConflictException ex) {
            return ClaimOutcome.valueOf(ex.code());
        }
    }

    int counter(FlashSale sale) {
        return strategy.counter(sale.getId()).orElseThrow();
    }

    private void assertSaleNotOpen(FlashSale sale) {
        assertThatThrownBy(() -> claims.claim(sale.getId(), "a"))
                .isInstanceOfSatisfying(ConflictException.class, ex -> {
                    assertThat(ex.code()).isEqualTo("SALE_NOT_OPEN");
                    assertThat(ex.getMessage()).isEqualTo("The flash sale is not open");
                });
    }

    static <T> List<T> concurrently(int threads, List<String> buyers, Function<String, T> action) {
        var start = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(threads)) {
            List<CompletableFuture<T>> futures = buyers.stream().map(buyer -> CompletableFuture.supplyAsync(() -> {
                try {
                    start.await();
                } catch (InterruptedException ex) {
                    throw new IllegalStateException(ex);
                }
                return action.apply(buyer);
            }, executor)).toList();
            start.countDown();
            return futures.stream().map(CompletableFuture::join).toList();
        }
    }
}
