package com.marketplace.order;

import static com.marketplace.order.Shopping.read;
import static org.assertj.core.api.Assertions.assertThat;

import com.marketplace.TestcontainersConfiguration;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class ConcurrentCheckoutTests {

    private static final int BUYERS = 10;

    @Autowired
    MockMvcTester mvc;

    @Autowired
    JdbcTemplate jdbcTemplate;

    @RepeatedTest(3)
    void concurrentCheckouts_neverOversell() {
        var shopping = new Shopping(mvc, jdbcTemplate);
        shopping.clean();
        var product = shopping.product("s1", shopping.shop("s1"), "10.00", 3);
        IntStream.range(0, BUYERS).forEach(i -> shopping.addToCart("b" + i, product, 1));

        var start = new CountDownLatch(1);
        List<MvcTestResult> results;
        try (var executor = Executors.newFixedThreadPool(BUYERS)) {
            var running = IntStream.range(0, BUYERS).mapToObj(i -> CompletableFuture.supplyAsync(() -> {
                try {
                    start.await();
                } catch (InterruptedException ex) {
                    throw new IllegalStateException(ex);
                }
                return shopping.checkout("b" + i);
            }, executor)).toList();
            start.countDown();
            results = running.stream().map(CompletableFuture::join).toList();
        }

        assertThat(results).allSatisfy(result -> assertThat(result).hasStatusOk());
        var statuses = results.stream().map(result -> Shopping.<String>read(result, "$.orders[0].status")).toList();
        assertThat(statuses).filteredOn("PAID"::equals).hasSize(3);
        assertThat(statuses).filteredOn("CANCELLED"::equals).hasSize(7);
        assertThat(results).filteredOn(result -> "CANCELLED".equals(read(result, "$.orders[0].status")))
                .allSatisfy(result -> assertThat(Shopping.<String>read(result, "$.orders[0].cancelReason"))
                        .isIn("OUT_OF_STOCK", "CONTENTION"));
        assertThat(shopping.available(product)).isZero();
        assertThat(shopping.reserved(product)).isZero();
    }

    // Enable this when checkout becomes idempotent. Today both requests read the full cart and both pay.
    @Disabled("Known issue: scenario K3, planned for phase 5")
    @Test
    void sameBuyerCheckingOutTwiceAtOnce_paysOnce() {
        var shopping = new Shopping(mvc, jdbcTemplate);
        shopping.clean();
        var product = shopping.product("s1", shopping.shop("s1"), "10.00", 100);
        shopping.addToCart("b1", product, 1);

        var start = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(2)) {
            var running = IntStream.range(0, 2).mapToObj(i -> CompletableFuture.supplyAsync(() -> {
                try {
                    start.await();
                } catch (InterruptedException ex) {
                    throw new IllegalStateException(ex);
                }
                return shopping.checkout("b1");
            }, executor)).toList();
            start.countDown();
            running.forEach(CompletableFuture::join);
        }

        assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM payments WHERE status = 'SUCCEEDED'",
                Integer.class)).isEqualTo(1);
        assertThat(shopping.available(product)).isEqualTo(99);
    }
}
