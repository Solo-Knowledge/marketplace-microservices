# Task 6 report: Gateway route "Mua ngay" + rate limit

Status: DONE_WITH_CONCERNS (only minor concerns, see below)
Commit: 4a0f0b0 feat(gateway): route Buy now to the order service; rate limit checkout, Buy now and pay per user in Redis

## What changed (gateway module only)
- `pom.xml`: `spring-boot-starter-data-redis`; test `spring-boot-testcontainers`, `testcontainers-junit-jupiter`.
- `src/main/resources/redis/token-bucket.lua`: KEYS[1] hash {tokens, at}; ARGV perSecond, burst, nowMillis. Refills
  `(now-at)*perSecond/1000` capped at burst (does not move `at` back if another gateway's clock is behind), takes 1 if >= 1,
  HSET + PEXPIRE `ceil(burst/perSecond*1000)+1000`. Returns `{allowed, retryAfterMillis}`, retry = `ceil((1-tokens)*1000/perSecond)`.
  No TIME call, only KEYS[1].
- `BearerSubject.of(ServerRequest): Optional<String>`: `sub` from unverified JWT payload (Jackson 3 `JsonMapper.shared()`).
  Empty for no header, non-Bearer, not 3 parts, bad base64url, non-JSON, missing/non-string/blank sub, or sub > 255 chars.
- `RateLimiter.tryAcquire(String key): Decision(boolean allowed, Duration retryAfter)`: key `gateway:rate:` + sub;
  `DataAccessException` -> `Decision(true, ZERO)` + WARN. Bean only when `marketplace.gateway.rate-limit.enabled` (default true).
- `RateLimitFilter implements HandlerFilterFunction<ServerResponse, ServerResponse>`: only POST on PathPatterns
  `/api/checkout`, `/api/flash-sales/*/orders`, `/api/orders/*/pay`; 429 `application/problem+json`, detail
  "Too many requests, try again in a few seconds", `Retry-After` = ceil seconds, min 1, `instance` = path.
- `Routes.orderRoute`: adds `/api/flash-sales/*/orders`; `ObjectProvider<RateLimitFilter>.ifAvailable(builder::filter)` added
  BEFORE the circuit breaker filter (Spring's RouterFunctions builder composes filters with `andThen`, first added = outermost).
- `application.yml`: `spring.data.redis` (REDIS_HOST/PORT/USERNAME/PASSWORD, defaults localhost/6379/gateway/gateway-dev-secret,
  timeout 500ms, connect-timeout 500ms); `marketplace.gateway.rate-limit.enabled/per-second/burst` from
  `GATEWAY_RATE_LIMIT_ENABLED/_PER_SECOND/_BURST` defaults true/5/10; `management.health.redis.enabled: false`.
- Tests: `RateLimitTests` (8, Redis via Testcontainers `redis:8.12.2-alpine`, no ACL), `RateLimitDisabledTests` (1, no Redis,
  port 1), `TestJwts`, `TestcontainersConfiguration`; `GatewayRoutingTests.orderPaths_goToOrderService` also POSTs Buy now.

## TDD evidence
RED (`./mvnw -B -pl gateway verify -Dtest='RateLimitTests,RateLimitDisabledTests,GatewayRoutingTests'`, before main code):
```
Tests run: 23, Failures: 6
RateLimitTests.overTheLimit_is429WithRetryAfter      expected: 429
RateLimitTests.anotherBuyer_isNotAffected            expected: 429
RateLimitTests.checkoutBuyNowAndPay_shareOneBucket   expected: 429
RateLimitTests.tokensComeBack_overTime               expected: 429
RateLimitTests.buyNow_isRoutedToOrder                (went to monolith)
GatewayRoutingTests.orderPaths_goToOrderService      expected: 200
```
(reads_areNotLimited, noToken_isPassedThrough, redisDown_letsRequestsThrough, disabled_neverLimits passed in RED by
nature: they assert the absence of limiting.)

GREEN, full `./mvnw -B -pl gateway verify`:
```
RateLimitTests 8/8, GatewayRoutingTests 14/14, RateLimitDisabledTests 1/1, GatewayWithoutBreakerTests 2/2
Tests run: 25, Failures: 0, Errors: 0, Skipped: 0 -- BUILD SUCCESS
```
RateLimitTests re-run 3 more times: all green (timing-sensitive bursts are preceded by a warm-up in @BeforeEach;
11 requests take ~100 ms, well under the 200 ms one token takes to come back).

## Concerns / notes
- Decisions beyond the brief: `connect-timeout: 500ms` (Lettuce default is 10s) and `management.health.redis.enabled: false`
  (Redis is optional for the gateway, so it should not turn gateway health DOWN). Revert if unwanted.
- While Redis is down every limited request waits the 500ms command timeout and logs one WARN (no rate-limited log
  throttling). Acceptable per spec (fail open), but noisy under load.
- `sub` is unverified, so a client can mint new subs to get fresh buckets; by design (spec 7.5), services reject those with 401.
- Redis ACL user `gateway` and compose env (REDIS_HOST etc. for the gateway service) are not added here (Task 8).
