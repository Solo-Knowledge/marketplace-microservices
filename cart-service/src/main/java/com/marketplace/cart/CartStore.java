package com.marketplace.cart;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

/**
 * The cart as Redis keeps it: {@code cart:{buyer}:lines} is a hash of {@code productId ->
 * "quantity:addedAtMillis:changedAtVersion"} and {@code cart:{buyer}:version} a counter. Every change
 * is one Lua script, so the line and the version move together. The version never goes backwards: a
 * missing counter restarts from the clock in milliseconds, which is above any earlier version.
 */
@Component
class CartStore {

    record StoredLine(UUID productId, int quantity, Instant addedAt, long changedAtVersion) {
    }

    record StoredCart(long version, List<StoredLine> lines) {
    }

    private final StringRedisTemplate redis;
    private final Clock clock;
    private final DefaultRedisScript<Long> setQuantity = script("set-quantity", Long.class);
    private final DefaultRedisScript<Long> remove = script("remove", Long.class);
    private final DefaultRedisScript<Long> removeOrdered = script("remove-ordered", Long.class);
    @SuppressWarnings("rawtypes")
    private final DefaultRedisScript<List> read = script("read", List.class);

    CartStore(StringRedisTemplate redis, Clock clock) {
        this.redis = redis;
        this.clock = clock;
    }

    /** Sets the quantity of a line, adding it if needed; returns the new cart version. */
    long setQuantity(String buyerId, UUID productId, int quantity) {
        return number(redis.execute(setQuantity, keys(buyerId), productId.toString(),
                Integer.toString(quantity), now()));
    }

    /** Returns the version after the removal; unchanged if the line was not there. */
    long remove(String buyerId, UUID productId) {
        return number(redis.execute(remove, keys(buyerId), productId.toString(), now()));
    }

    /**
     * Removes the lines of an order placed from {@code cartVersion}, except those the buyer changed
     * since. Returns how many were removed; the version bumps if any was, and stays if none was.
     */
    int removeOrdered(String buyerId, long cartVersion, Collection<UUID> productIds) {
        if (productIds.isEmpty()) {
            return 0;
        }
        List<String> args = new ArrayList<>();
        args.add(Long.toString(cartVersion));
        args.add(now());
        productIds.forEach(id -> args.add(id.toString()));
        return (int) number(redis.execute(removeOrdered, keys(buyerId), args.toArray()));
    }

    /** The version and the lines from one read, oldest line first. */
    StoredCart read(String buyerId) {
        List<?> reply = redis.execute(read, keys(buyerId));
        long version = Long.parseLong(reply.getFirst().toString());
        List<StoredLine> lines = new ArrayList<>();
        for (int i = 1; i + 1 < reply.size(); i += 2) {
            lines.add(line(reply.get(i).toString(), reply.get(i + 1).toString()));
        }
        lines.sort(Comparator.comparing(StoredLine::addedAt).thenComparing(StoredLine::productId));
        return new StoredCart(version, List.copyOf(lines));
    }

    private static StoredLine line(String productId, String value) {
        String[] parts = value.split(":");
        return new StoredLine(UUID.fromString(productId), Integer.parseInt(parts[0]),
                Instant.ofEpochMilli(Long.parseLong(parts[1])), Long.parseLong(parts[2]));
    }

    private String now() {
        return Long.toString(clock.millis());
    }

    private static long number(Long value) {
        return value == null ? 0 : value;
    }

    private static List<String> keys(String buyerId) {
        return List.of(linesKey(buyerId), "cart:" + buyerId + ":version");
    }

    private static String linesKey(String buyerId) {
        return "cart:" + buyerId + ":lines";
    }

    private static <T> DefaultRedisScript<T> script(String name, Class<T> type) {
        var script = new DefaultRedisScript<T>();
        script.setLocation(new ClassPathResource("redis/" + name + ".lua"));
        script.setResultType(type);
        return script;
    }
}
