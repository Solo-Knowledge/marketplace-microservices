package com.marketplace.inventory;

import static org.assertj.core.api.Assertions.assertThat;

import com.marketplace.inventory.ReservationResult.Insufficient;
import com.marketplace.inventory.ReservationResult.Released;
import com.marketplace.inventory.ReservationResult.Reserved;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import java.util.stream.IntStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;

@SpringBootTest(properties = {TestcontainersConfiguration.NO_REDIS_USER, TestcontainersConfiguration.NO_REDIS_PASSWORD})
@Import(TestcontainersConfiguration.class)
class ReservationServiceTests {

    @Autowired
    ReservationService inventory;

    @Autowired
    ReservationExpiry expiry;

    @Autowired
    TransactionTemplate transactions;

    @Autowired
    JdbcTemplate jdbcTemplate;

    final UUID productA = UUID.randomUUID();
    final UUID productB = UUID.randomUUID();
    final UUID orderId = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        jdbcTemplate.execute("TRUNCATE stock_items, reservations, released_orders, outbox");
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

    // Commands are delivered at least once, so the same reserve can arrive twice.
    @Test
    void reserve_sameOrderTwice_reservesOnce() {
        assertThat(reserve(orderId, new ReservationLine(productA, 2))).isEqualTo(new Reserved());
        assertThat(reserve(orderId, new ReservationLine(productA, 2))).isEqualTo(new Reserved());

        assertStock(productA, 3, 2);
        assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM reservations WHERE order_id = ?",
                Integer.class, orderId)).isEqualTo(1);
    }

    @Test
    void commit_clearsReserved() {
        reserve(orderId, new ReservationLine(productA, 2));

        commit(orderId);

        assertStock(productA, 3, 0);
    }

    @Test
    void release_returnsStock() {
        reserve(orderId, new ReservationLine(productA, 2));

        release(orderId);

        assertStock(productA, 5, 0);
    }

    @Test
    void releaseTwice_isNoOp() {
        reserve(orderId, new ReservationLine(productA, 2));

        release(orderId);
        release(orderId);
        commit(orderId);

        assertStock(productA, 5, 0);
    }

    @Test
    void release_unknownOrder_isNoOp() {
        release(UUID.randomUUID());

        assertStock(productA, 5, 0);
        assertStock(productB, 1, 0);
    }

    // The order was cancelled and released; the reserve then arrives. It must hold nothing,
    // or the stock stays reserved for a cancelled order.
    @Test
    void reserve_arrivingAfterReleaseOfSameOrder_holdsNothing() {
        release(orderId);

        assertThat(reserve(orderId, new ReservationLine(productA, 2))).isEqualTo(new Released());

        assertStock(productA, 5, 0);
    }

    // Commits for different orders write the same stock row; a lost race is retried, not reported.
    @Test
    void concurrentCommits_onSameRow_allSucceed() {
        jdbcTemplate.update("UPDATE stock_items SET available = 1000");
        var orders = IntStream.range(0, 10).mapToObj(i -> UUID.randomUUID()).toList();
        orders.forEach(order -> reserve(order, new ReservationLine(productA, 1)));

        var failures = runConcurrently(orders.stream().<Supplier<Void>>map(order -> () -> {
            commit(order);
            return null;
        }).toList());

        assertThat(failures).isEmpty();
        assertStock(productA, 990, 0);
    }

    // Rows must be locked in one order, whatever order the caller lists them in.
    @Test
    void concurrentReserve_withLinesInOppositeOrder_neverDeadlocks() {
        jdbcTemplate.update("UPDATE stock_items SET available = 1000");
        var ab = List.of(new ReservationLine(productA, 1), new ReservationLine(productB, 1));
        var ba = List.of(new ReservationLine(productB, 1), new ReservationLine(productA, 1));
        var failures = new ArrayList<Throwable>();

        for (int round = 0; round < 50; round++) {
            failures.addAll(runConcurrently(List.of(
                    () -> reserveList(UUID.randomUUID(), ab), () -> reserveList(UUID.randomUUID(), ba))));
        }

        assertThat(failures).allSatisfy(failure -> assertThat(failure).isInstanceOf(OptimisticLockingFailureException.class));
    }

    // Java compares UUIDs as signed numbers, PostgreSQL as unsigned bytes: these two sort differently in
    // each, so reserve and release must agree on one order themselves, not each take their own.
    @Test
    void concurrentReserveAndRelease_ofProductsTheDatabaseSortsDifferently_neverDeadlock() {
        var low = new UUID(0x0000000000000001L, 1);
        var high = new UUID(0x8000000000000000L, 1);
        stock(low, 1000);
        stock(high, 1000);
        var both = List.of(new ReservationLine(low, 1), new ReservationLine(high, 1));
        var failures = new ArrayList<Throwable>();

        for (int round = 0; round < 50; round++) {
            var reserved = UUID.randomUUID();
            reserve(reserved, both.toArray(ReservationLine[]::new));
            failures.addAll(runConcurrently(List.of(
                    () -> {
                        release(reserved);
                        return null;
                    },
                    () -> reserveList(UUID.randomUUID(), both))));
        }

        assertThat(failures).allSatisfy(failure -> assertThat(failure).isInstanceOf(OptimisticLockingFailureException.class));
    }

    @Test
    void releaseExpired_releasesOnlyReservationsOlderThanTtl() {
        var fresh = UUID.randomUUID();
        reserve(orderId, new ReservationLine(productA, 2));
        reserve(fresh, new ReservationLine(productA, 1));
        jdbcTemplate.update("UPDATE reservations SET created_at = now() - interval '25 hours' WHERE order_id = ?",
                orderId);

        assertThat(expiry.releaseExpired()).isEqualTo(1);

        assertStock(productA, 4, 1);
        assertThat(jdbcTemplate.queryForList("SELECT status FROM reservations WHERE order_id = ?", String.class,
                orderId)).containsExactly("RELEASED");
        assertThat(jdbcTemplate.queryForList("SELECT status FROM reservations WHERE order_id = ?", String.class,
                fresh)).containsExactly("RESERVED");
        assertThat(expiry.releaseExpired()).isZero();
    }

    // The sale came too late: the TTL already gave the stock back. Flag it, do not touch the stock.
    @Test
    void commitAfterTtlRelease_changesNothing() {
        reserve(orderId, new ReservationLine(productA, 2));
        jdbcTemplate.update("UPDATE reservations SET created_at = now() - interval '25 hours'");
        expiry.releaseExpired();

        commit(orderId);

        assertStock(productA, 5, 0);
        assertThat(jdbcTemplate.queryForList("SELECT status FROM reservations WHERE order_id = ?", String.class,
                orderId)).containsExactly("RELEASED");
    }

    // The TTL release and a late commit of the same order race: the commit must see the reservation as
    // released and leave the stock alone, not take the order's quantity off `reserved` a second time.
    @Test
    void commitWaitingOnAConcurrentRelease_ofTheSameOrder_changesNothing() throws Exception {
        var other = UUID.randomUUID();
        reserve(orderId, new ReservationLine(productA, 2));
        reserve(other, new ReservationLine(productA, 3));
        var releaseHolds = new CountDownLatch(1);
        var finishRelease = new CountDownLatch(1);

        try (var executor = Executors.newFixedThreadPool(2)) {
            var releasing = CompletableFuture.runAsync(() -> transactions.executeWithoutResult(status -> {
                inventory.release(orderId);
                releaseHolds.countDown();
                await(finishRelease);
            }), executor);
            await(releaseHolds);
            var committing = CompletableFuture.runAsync(() -> commit(orderId), executor);
            waitUntilABackendWaitsOnALock();
            finishRelease.countDown();
            releasing.get(30, TimeUnit.SECONDS);
            committing.get(30, TimeUnit.SECONDS);
        }

        assertStock(productA, 2, 3);
        assertThat(jdbcTemplate.queryForList("SELECT status FROM reservations WHERE order_id = ?", String.class,
                orderId)).containsExactly("RELEASED");
    }

    private void waitUntilABackendWaitsOnALock() throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (jdbcTemplate.queryForObject("SELECT count(*) FROM pg_stat_activity WHERE wait_event_type = 'Lock'",
                Integer.class) == 0) {
            if (System.nanoTime() > deadline) {
                throw new AssertionError("the commit never waited on a lock");
            }
            Thread.sleep(20);
        }
    }

    private static void await(CountDownLatch latch) {
        try {
            if (!latch.await(30, TimeUnit.SECONDS)) {
                throw new IllegalStateException("timed out");
            }
        } catch (InterruptedException ex) {
            throw new IllegalStateException(ex);
        }
    }

    private Void reserveList(UUID order, List<ReservationLine> lines) {
        reserve(order, lines.toArray(ReservationLine[]::new));
        return null;
    }

    private static List<Throwable> runConcurrently(List<Supplier<Void>> tasks) {
        var failures = new ArrayList<Throwable>();
        var start = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(tasks.size())) {
            var running = tasks.stream().map(task -> CompletableFuture.supplyAsync(() -> {
                try {
                    start.await();
                } catch (InterruptedException ex) {
                    throw new IllegalStateException(ex);
                }
                return task.get();
            }, executor)).toList();
            start.countDown();
            for (var future : running) {
                try {
                    future.join();
                } catch (CompletionException ex) {
                    failures.add(ex.getCause());
                }
            }
        }
        return failures;
    }

    // Commands run inside the listener's transaction; a lost race is the listener's to retry.
    private ReservationResult reserve(UUID order, ReservationLine... lines) {
        return transactions.execute(status -> inventory.reserve(order, List.of(lines)));
    }

    private void commit(UUID order) {
        transactions.executeWithoutResult(status -> inventory.commit(order));
    }

    private void release(UUID order) {
        transactions.executeWithoutResult(status -> inventory.release(order));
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
