package com.marketplace.inventory;

import static org.assertj.core.api.Assertions.assertThat;

import com.marketplace.common.error.ConflictException;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;

@SpringBootTest
@Import(TestcontainersConfiguration.class)
class ConcurrentReserveTests {

    private static final int ORDERS = 10;

    @Autowired
    ReservationService inventory;

    @Autowired
    JdbcTemplate jdbcTemplate;

    @Test
    void concurrentReserves_neverOversell() {
        jdbcTemplate.execute("TRUNCATE stock_items, reservations");
        var product = UUID.randomUUID();
        jdbcTemplate.update("INSERT INTO stock_items VALUES (?, ?, 3, 0, 0, now())", product, UUID.randomUUID());

        var start = new CountDownLatch(1);
        List<Object> outcomes;
        try (var executor = Executors.newFixedThreadPool(ORDERS)) {
            var running = IntStream.range(0, ORDERS).mapToObj(i -> CompletableFuture.supplyAsync(() -> {
                try {
                    start.await();
                    return (Object) inventory.reserve(UUID.randomUUID(), List.of(new ReservationLine(product, 1)));
                } catch (ConflictException ex) {
                    return ex;
                } catch (InterruptedException ex) {
                    throw new IllegalStateException(ex);
                }
            }, executor)).toList();
            start.countDown();
            outcomes = running.stream().map(CompletableFuture::join).toList();
        }

        assertThat(outcomes).filteredOn(ReservationResult.Reserved.class::isInstance).hasSize(3);
        assertThat(outcomes).filteredOn(outcome -> !(outcome instanceof ReservationResult.Reserved))
                .hasSize(7)
                .allSatisfy(outcome -> assertThat(outcome)
                        .isInstanceOfAny(ReservationResult.Insufficient.class, ConflictException.class));
        var row = jdbcTemplate.queryForMap("SELECT available, reserved FROM stock_items WHERE product_id = ?",
                product);
        assertThat(row).containsEntry("available", 0).containsEntry("reserved", 3);
    }
}
