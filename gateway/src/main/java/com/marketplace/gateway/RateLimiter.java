package com.marketplace.gateway;

import java.time.Clock;
import java.time.Duration;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.io.ClassPathResource;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

/**
 * A token bucket per key in Redis ({@code gateway:rate:<key>}): {@code perSecond} tokens come back each
 * second, up to {@code burst}. One Lua script reads, refills and takes a token, touching only its own key
 * and taking the time as an argument, so the {@code ~gateway:*} ACL holds.
 *
 * <p>When Redis does not answer the request is let through: the limit protects the services, it must not
 * become the reason nobody can check out.
 */
@Component
@ConditionalOnProperty(name = "marketplace.gateway.rate-limit.enabled", havingValue = "true", matchIfMissing = true)
class RateLimiter {

    private static final Logger log = LoggerFactory.getLogger(RateLimiter.class);
    private static final String PREFIX = "gateway:rate:";

    record Decision(boolean allowed, Duration retryAfter) {
    }

    @SuppressWarnings("rawtypes")
    private final DefaultRedisScript<List> tokenBucket = new DefaultRedisScript<>();
    private final StringRedisTemplate redis;
    private final String perSecond;
    private final String burst;
    private final Clock clock = Clock.systemUTC();

    RateLimiter(StringRedisTemplate redis, @Value("${marketplace.gateway.rate-limit.per-second}") int perSecond,
            @Value("${marketplace.gateway.rate-limit.burst}") int burst) {
        if (perSecond < 1 || burst < 1) {
            throw new IllegalArgumentException("Rate limit per-second and burst must be at least 1");
        }
        this.redis = redis;
        this.perSecond = Integer.toString(perSecond);
        this.burst = Integer.toString(burst);
        tokenBucket.setLocation(new ClassPathResource("redis/token-bucket.lua"));
        tokenBucket.setResultType(List.class);
    }

    Decision tryAcquire(String key) {
        try {
            List<?> result = redis.execute(tokenBucket, List.of(PREFIX + key), perSecond, burst,
                    Long.toString(clock.millis()));
            boolean allowed = ((Number) result.get(0)).longValue() == 1;
            return new Decision(allowed, Duration.ofMillis(((Number) result.get(1)).longValue()));
        } catch (DataAccessException ex) {
            log.warn("Rate limit skipped, Redis did not answer: {}", ex.toString());
            return new Decision(true, Duration.ZERO);
        }
    }
}
