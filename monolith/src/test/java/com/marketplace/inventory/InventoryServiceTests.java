package com.marketplace.inventory;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.marketplace.TestcontainersConfiguration;
import com.marketplace.inventory.ReservationResult.Insufficient;
import com.marketplace.inventory.ReservationResult.Reserved;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.function.Supplier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

@SpringBootTest
@Import(TestcontainersConfiguration.class)
class InventoryServiceTests {

    @Autowired
    InventoryApi inventory;

    @Autowired
    StockItemRepository stockItems;

    @Autowired
    JdbcTemplate jdbcTemplate;

    @Autowired
    TransactionTemplate transactions;

    @Autowired
    PlatformTransactionManager transactionManager;

    final UUID productA = UUID.randomUUID();
    final UUID productB = UUID.randomUUID();
    final UUID orderId = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        jdbcTemplate.execute("TRUNCATE stock_items, reservations");
        stock(productA, 5);
        stock(productB, 1);
    }

    @Test
    void reserve_decrementsAvailableAndIncrementsReserved() {
        var result = reserve(orderId, new ReservationLine(productA, 2));

        assertThat(result).isEqualTo(new Reserved());
        assertStock(productA, 3, 2);
    }

    @Test
    void reserve_whenAnyLineShort_changesNothing() {
        var result = reserve(orderId, new ReservationLine(productA, 2), new ReservationLine(productB, 2));

        assertThat(result).isEqualTo(new Insufficient(List.of(productB)));
        assertStock(productA, 5, 0);
        assertStock(productB, 1, 0);
    }

    @Test
    void reserve_unknownProduct_isInsufficient() {
        var unknown = UUID.randomUUID();

        assertThat(reserve(orderId, new ReservationLine(unknown, 1)))
                .isEqualTo(new Insufficient(List.of(unknown)));
    }

    @Test
    void commit_clearsReserved() {
        reserve(orderId, new ReservationLine(productA, 2));

        transactions.executeWithoutResult(status -> inventory.commit(orderId));

        assertStock(productA, 3, 0);
    }

    @Test
    void release_returnsStock() {
        reserve(orderId, new ReservationLine(productA, 2));

        transactions.executeWithoutResult(status -> inventory.release(orderId));

        assertStock(productA, 5, 0);
    }

    @Test
    void releaseTwice_isNoOp() {
        reserve(orderId, new ReservationLine(productA, 2));

        transactions.executeWithoutResult(status -> inventory.release(orderId));
        transactions.executeWithoutResult(status -> inventory.release(orderId));
        transactions.executeWithoutResult(status -> inventory.commit(orderId));

        assertStock(productA, 5, 0);
    }

    @Test
    void reserveAndCommit_inOneTransaction_works() {
        transactions.executeWithoutResult(status -> {
            inventory.reserve(orderId, List.of(new ReservationLine(productA, 2)));
            inventory.commit(orderId);
        });

        assertStock(productA, 3, 0);
    }

    @Test
    void concurrentReserve_onSameRow_oneFailsWithOptimisticLock() {
        var other = new TransactionTemplate(transactionManager);
        other.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);

        assertThatThrownBy(() -> transactions.executeWithoutResult(status -> {
            stockItems.findById(productA).orElseThrow(); // both transactions have read this version
            other.executeWithoutResult(inner -> inventory.reserve(UUID.randomUUID(),
                    List.of(new ReservationLine(productA, 1))));
            inventory.reserve(orderId, List.of(new ReservationLine(productA, 1)));
        })).isInstanceOf(ObjectOptimisticLockingFailureException.class);

        assertStock(productA, 4, 1);
    }

    // Rows must be locked in one order, whatever order the caller lists them in.
    @Test
    void concurrentReserve_withLinesInOppositeOrder_neverDeadlocks() {
        jdbcTemplate.update("UPDATE stock_items SET available = 1000");
        var ab = List.of(new ReservationLine(productA, 1), new ReservationLine(productB, 1));
        var ba = List.of(new ReservationLine(productB, 1), new ReservationLine(productA, 1));
        var failures = new ArrayList<Throwable>();

        try (var executor = Executors.newFixedThreadPool(2)) {
            for (int round = 0; round < 100; round++) {
                var start = new CountDownLatch(1);
                Supplier<Void> first = () -> reserveAfter(start, ab);
                Supplier<Void> second = () -> reserveAfter(start, ba);
                var running = List.of(CompletableFuture.supplyAsync(first, executor),
                        CompletableFuture.supplyAsync(second, executor));
                start.countDown();
                for (var future : running) {
                    try {
                        future.join();
                    } catch (CompletionException ex) {
                        failures.add(ex.getCause());
                    }
                }
            }
        }

        assertThat(failures).allSatisfy(failure ->
                assertThat(failure).isInstanceOf(ObjectOptimisticLockingFailureException.class));
    }

    @Test
    void reserve_outsideTransaction_fails() {
        assertThatThrownBy(() -> inventory.reserve(orderId, List.of(new ReservationLine(productA, 1))))
                .isInstanceOf(IllegalTransactionStateException.class);
    }

    private Void reserveAfter(CountDownLatch start, List<ReservationLine> lines) {
        try {
            start.await();
        } catch (InterruptedException ex) {
            throw new IllegalStateException(ex);
        }
        transactions.executeWithoutResult(status -> inventory.reserve(UUID.randomUUID(), lines));
        return null;
    }

    private ReservationResult reserve(UUID order, ReservationLine... lines) {
        return transactions.execute(status -> inventory.reserve(order, List.of(lines)));
    }

    private void stock(UUID productId, int available) {
        jdbcTemplate.update("INSERT INTO stock_items VALUES (?, ?, ?, 0, 0, now())",
                productId, UUID.randomUUID(), available);
    }

    private void assertStock(UUID productId, int available, int reserved) {
        var row = jdbcTemplate.queryForMap("SELECT available, reserved FROM stock_items WHERE product_id = ?",
                productId);
        assertThat(row).containsEntry("available", available).containsEntry("reserved", reserved);
    }
}
