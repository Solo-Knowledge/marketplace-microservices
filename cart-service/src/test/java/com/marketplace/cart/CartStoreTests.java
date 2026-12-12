package com.marketplace.cart;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import com.marketplace.cart.CartStore.StoredCart;
import com.marketplace.cart.CartStore.StoredLine;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.core.StringRedisTemplate;

@SpringBootTest(properties = {TestcontainersConfiguration.NO_REDIS_USER, TestcontainersConfiguration.NO_REDIS_PASSWORD})
@Import(TestcontainersConfiguration.class)
class CartStoreTests {

    // Ordered ids: lines added in the same millisecond are listed by product id.
    static final UUID P1 = new UUID(0, 1);
    static final UUID P2 = new UUID(0, 2);

    @Autowired
    CartStore store;

    @Autowired
    StringRedisTemplate redis;

    String b = "buyer-" + UUID.randomUUID();

    @Test
    void setQuantity_bumpsTheVersion_andStampsTheLine() {
        long v1 = store.setQuantity(b, P1, 2);
        long v2 = store.setQuantity(b, P2, 1);

        assertThat(v2).isGreaterThan(v1);
        var cart = store.read(b);
        assertThat(cart.version()).isEqualTo(v2);
        assertThat(cart.lines()).extracting(StoredLine::productId, StoredLine::quantity, StoredLine::changedAtVersion)
                .containsExactly(tuple(P1, 2, v1), tuple(P2, 1, v2));
    }

    @Test
    void setQuantity_again_keepsTheFirstAddedAt_andOrder() throws InterruptedException {
        store.setQuantity(b, P1, 1);
        Thread.sleep(5);
        store.setQuantity(b, P2, 1);
        var addedAt = store.read(b).lines().getFirst().addedAt();
        Thread.sleep(5);

        long v3 = store.setQuantity(b, P1, 5);

        assertThat(store.read(b).lines()).extracting(StoredLine::productId, StoredLine::quantity,
                        StoredLine::addedAt, StoredLine::changedAtVersion)
                .contains(tuple(P1, 5, addedAt, v3));
        assertThat(store.read(b).lines()).extracting(StoredLine::productId).containsExactly(P1, P2);
    }

    @Test
    void remove_deletesTheLine_andBumpsTheVersion() {
        long v1 = store.setQuantity(b, P1, 1);

        long v2 = store.remove(b, P1);

        assertThat(v2).isGreaterThan(v1);
        assertThat(store.read(b)).isEqualTo(new StoredCart(v2, List.of()));
    }

    @Test
    void remove_absentLine_keepsTheVersion() {
        long v = store.setQuantity(b, P1, 1);

        assertThat(store.remove(b, P2)).isEqualTo(v);
        assertThat(store.read(b).version()).isEqualTo(v);
    }

    @Test
    void read_unknownBuyer_isVersionZeroAndEmpty() {
        assertThat(store.read(b)).isEqualTo(new StoredCart(0, List.of()));
    }

    @Test
    void version_afterVersionKeyLost_isStillGreater() {
        long before = store.setQuantity(b, P1, 1);
        redis.delete("cart:" + b + ":version");

        assertThat(store.setQuantity(b, P2, 1)).isGreaterThan(before);
    }

    @Test
    void removeOrdered_removesUnchangedLines_andKeepsLinesChangedSince() {
        UUID p3 = new UUID(0, 3);
        store.setQuantity(b, P1, 1);
        long ordered = store.setQuantity(b, P2, 1);
        store.setQuantity(b, p3, 1);
        long changed = store.setQuantity(b, P2, 4);

        int removed = store.removeOrdered(b, ordered, List.of(P1, P2, p3));
        long afterRemoval = store.read(b).version();

        // P1 is unchanged since the order and goes; P2 was changed after it and p3 was added after it.
        assertThat(store.read(b).lines()).extracting(StoredLine::productId, StoredLine::changedAtVersion)
                .containsExactly(tuple(P2, changed), tuple(p3, changed - 1));
        assertThat(afterRemoval).isGreaterThan(changed);

        assertThat(store.removeOrdered(b, ordered, List.of(P1, P2, p3))).isZero();
        assertThat(store.read(b).version()).isEqualTo(afterRemoval);
    }

    @Test
    void removeOrdered_noProducts_removesNothing() {
        store.setQuantity(b, P1, 1);

        assertThat(store.removeOrdered(b, Long.MAX_VALUE, List.of())).isZero();
        assertThat(store.read(b).lines()).hasSize(1);
    }

    @Test
    void setQuantity_concurrentOnOneCart_neverLosesAVersion() {
        int threads = 20;
        var start = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(threads)) {
            var versions = IntStream.range(0, threads).mapToObj(i -> CompletableFuture.supplyAsync(() -> {
                try {
                    start.await();
                } catch (InterruptedException ex) {
                    throw new IllegalStateException(ex);
                }
                return store.setQuantity(b, new UUID(1, i), 1);
            }, executor)).toList();
            start.countDown();

            var returned = versions.stream().map(CompletableFuture::join).toList();

            assertThat(Set.copyOf(returned)).hasSize(threads);
            var cart = store.read(b);
            assertThat(cart.version()).isEqualTo(returned.stream().mapToLong(Long::longValue).max().orElseThrow());
            assertThat(cart.lines()).hasSize(threads);
        }
    }
}
