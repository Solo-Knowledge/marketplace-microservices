package com.marketplace.inventory;

import com.marketplace.common.error.NotFoundException;
import java.time.Instant;
import java.util.List;
import java.util.OptionalInt;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.io.ClassPathResource;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

/**
 * Claims gated by Redis: {@code inventory:flash-sale:{id}:counter} holds the slots left and
 * {@code inventory:flash-sale:{id}:claims} maps each buyer to {@code C:<claimedAtMillis>}, {@code U} or
 * {@code R} (claimed, used by an order, returned). Every change is one Lua script that touches only the keys
 * it is given and takes the time as an argument, so the {@code ~inventory:*} ACL holds.
 *
 * <p>A missing counter (Redis lost it, or the sale opened before the job loaded it) is rebuilt as the
 * database's {@code remaining} minus the claims still CLAIMED, set only if still missing.
 */
@Component
@ConditionalOnProperty(name = "marketplace.inventory.flash-sale.claim-strategy", havingValue = "redis",
        matchIfMissing = true)
class RedisClaimStrategy implements ClaimStrategy {

    private static final Logger log = LoggerFactory.getLogger(RedisClaimStrategy.class);
    private static final String MISSING = "MISSING";

    private final StringRedisTemplate redis;
    private final FlashSaleRepository sales;
    private final DefaultRedisScript<String> claim = script("claim", String.class);
    private final DefaultRedisScript<Long> markUsed = script("mark-used", Long.class);
    private final DefaultRedisScript<Long> reopen = script("reopen", Long.class);
    private final DefaultRedisScript<Long> release = script("release", Long.class);
    private final DefaultRedisScript<Long> returnExpired = script("return-expired", Long.class);

    RedisClaimStrategy(StringRedisTemplate redis, FlashSaleRepository sales) {
        this.redis = redis;
        this.sales = sales;
    }

    @Override
    public ClaimOutcome claim(UUID saleId, String buyerId, Instant now) {
        String result = runClaim(saleId, buyerId, now);
        if (MISSING.equals(result)) {
            open(sales.findById(saleId).orElseThrow(() -> new NotFoundException("Flash sale", saleId)));
            result = runClaim(saleId, buyerId, now);
        }
        if (MISSING.equals(result)) {
            // Deleted again right after the rebuild: only close does that, so the sale is over.
            return ClaimOutcome.SOLD_OUT;
        }
        return ClaimOutcome.valueOf(result);
    }

    @Override
    public void open(FlashSale sale) {
        UUID id = sale.getId();
        // Claims first, then the database: an order that moves a claim to USED and takes it off remaining in
        // between is then counted twice (one slot too few) rather than not at all (one slot too many).
        List<String> states = redis.<String, String>opsForHash().values(claimsKey(id));
        long claimed = states.stream().filter(state -> state.startsWith("C:")).count();
        int remaining = sales.findById(id).map(FlashSale::getRemaining).orElse(sale.getRemaining());
        long counter = Math.max(0, remaining - claimed);
        if (Boolean.TRUE.equals(redis.opsForValue().setIfAbsent(counterKey(id), Long.toString(counter)))) {
            log.info("Flash sale {} counter set to {} ({} remaining, {} claimed)", id, counter, remaining, claimed);
        }
    }

    @Override
    public void markUsed(UUID saleId, String buyerId) {
        redis.execute(markUsed, List.of(claimsKey(saleId)), buyerId);
    }

    @Override
    public void reopen(UUID saleId, String buyerId) {
        redis.execute(reopen, keys(saleId), buyerId);
    }

    @Override
    public void release(UUID saleId, String buyerId) {
        redis.execute(release, keys(saleId), buyerId);
    }

    @Override
    public int returnExpired(UUID saleId, Instant claimedBefore) {
        Long returned = redis.execute(returnExpired, keys(saleId), Long.toString(claimedBefore.toEpochMilli()));
        return returned == null ? 0 : returned.intValue();
    }

    @Override
    public void close(UUID saleId) {
        redis.delete(keys(saleId));
    }

    /** An estimate for readers: empty when there is no counter or Redis does not answer. */
    @Override
    public OptionalInt counter(UUID saleId) {
        try {
            String value = redis.opsForValue().get(counterKey(saleId));
            return value == null ? OptionalInt.empty() : OptionalInt.of(Integer.parseInt(value));
        } catch (DataAccessException ex) {
            log.warn("Could not read the counter of flash sale {}: {}", saleId, ex.toString());
            return OptionalInt.empty();
        }
    }

    private String runClaim(UUID saleId, String buyerId, Instant now) {
        return redis.execute(claim, keys(saleId), buyerId, Long.toString(now.toEpochMilli()));
    }

    private static List<String> keys(UUID saleId) {
        return List.of(counterKey(saleId), claimsKey(saleId));
    }

    private static String counterKey(UUID saleId) {
        return "inventory:flash-sale:" + saleId + ":counter";
    }

    private static String claimsKey(UUID saleId) {
        return "inventory:flash-sale:" + saleId + ":claims";
    }

    private static <T> DefaultRedisScript<T> script(String name, Class<T> type) {
        var script = new DefaultRedisScript<T>();
        script.setLocation(new ClassPathResource("redis/" + name + ".lua"));
        script.setResultType(type);
        return script;
    }
}
