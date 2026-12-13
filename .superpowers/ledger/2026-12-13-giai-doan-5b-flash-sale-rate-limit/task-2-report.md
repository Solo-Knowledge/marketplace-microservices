# Task 2 report: Inventory: giành suất bằng Redis

Status: DONE_WITH_CONCERNS
Commit: 81e2330 feat(inventory): claim flash sale slots through a Redis gate, one per buyer, with leases

## What was built

common
- `ConflictException(String detail, @Nullable String code)` + `code()`; the old one-arg constructor delegates with `null`.
- `ApiExceptionHandler.handleConflict` sets the `code` property only when non-null.

inventory-service
- `ClaimOutcome { CLAIMED, SOLD_OUT, ALREADY_USED }`.
- `ClaimStrategy`: added `claim`, `markUsed`, `reopen`, `returnExpired` (open/close/counter kept). `NoClaimStrategy` deleted.
- `FlashSaleTerms` (`ConcurrentHashMap`, loaded from PostgreSQL on miss, never evicted; unknown -> `NotFoundException("Flash sale", id)`), record `Terms(saleId, productId, price, startsAt, endsAt)`.
- `FlashSaleClaims.claim(saleId, buyerId)`: `SALE_NOT_OPEN` checked by the clock before the strategy; non-CLAIMED -> `ConflictException(detail, code)` with the exact details from the brief.
- `RedisClaimStrategy` (`@ConditionalOnProperty(... havingValue = "redis", matchIfMissing = true)`), keys `inventory:flash-sale:{id}:counter` and `:claims` (values `C:<millis>`, `U`, `R`). Scripts `redis/{claim,mark-used,reopen,return-expired}.lua` touch only KEYS, take time via ARGV.
  - `claim.lua` returns CLAIMED/SOLD_OUT/ALREADY_USED/MISSING; MISSING -> `open(sale)` then one retry (a second MISSING is treated as SOLD_OUT: only `close` deletes the counter).
  - `open`: HVALS counts `C:` entries, `SET NX` of `max(0, remaining - claimed)`. It reads the claims first and then re-reads `remaining` from the DB, so a concurrent markUsed errs toward one slot too few.
  - `reopen`/`return-expired` only INCR if the counter exists (a missing counter is rebuilt from the DB later).
  - `close`: DEL both keys. `counter()` returns empty on a Redis error (the read API falls back to the column, as the contract says "estimate").
- `RedisErrorAdvice` (scoped to `InternalFlashSaleController`, HIGHEST_PRECEDENCE): `DataAccessResourceFailureException`/`QueryTimeoutException` -> 503 "The flash sale is unavailable, try again".
- `ClaimLeaseJob` `@Scheduled(fixedDelayString = "${marketplace.inventory.flash-sale.lease-check-interval:30s}")`, lease from `claim-lease` (default 2m), per-sale try/catch, INFO log when > 0.
- `InternalFlashSaleController`: `POST /internal/flash-sales/{id}/claims`, `ClaimRequest(@NotBlank @Size(max = 64) buyerId)` -> `200 {flashSaleId, productId, price}`.
- `SecurityConfig`: `/internal/**` `hasRole("SERVICE")`.
- `application.yml`: `spring.data.redis` (REDIS_HOST/PORT/USERNAME=inventory/PASSWORD=inventory-dev-secret, timeout 1s), `claim-strategy: ${FLASH_SALE_CLAIM_STRATEGY:redis}`, `claim-lease: ${FLASH_SALE_CLAIM_LEASE:2m}`, `lease-check-interval: 30s`.
- `pom.xml`: `spring-boot-starter-data-redis`.

Tests
- `TestcontainersConfiguration`: Redis container (`REDIS_IMAGE = "redis:8.12.2-alpine"`, `@ServiceConnection(name = "redis")`), `NO_REDIS_USER`, `NO_REDIS_PASSWORD`; added these two properties to every existing `@SpringBootTest` in inventory.
- `FlashSales.sale(productId, quota, startsAt, endsAt)` added (openSale delegates to it).
- `ClaimStrategyContract` (abstract): the 10 tests from the brief.
- `RedisClaimTests extends ClaimStrategyContract` (`claim-strategy=redis`): + `strategy_isRedis`, `counterLost_isRebuiltWithoutOverselling`, `claim_redisDown_is503` (pause/unpause container, via MockMvc).
- `FlashSaleClaimApiTests`: service 200 with terms, sold out 409 problem+json `$.code == SOLD_OUT`, unknown 404, user token 403, blank buyerId 400.

## TDD evidence

RED: `./mvnw -B -pl inventory-service -am verify -Dtest='RedisClaimTests,FlashSaleClaimApiTests' -Dsurefire.failIfNoSpecifiedTests=false`
-> `COMPILATION ERROR`, `BUILD FAILURE`, 70 x `cannot find symbol` (FlashSaleClaims, ClaimOutcome, ConflictException.code(), StringRedisTemplate, RedisClaimStrategy, ...).

GREEN (same command, after implementation):
```
Tests run: 5, Failures: 0, Errors: 0 -- in FlashSaleClaimApiTests
Tests run: 13, Failures: 0, Errors: 0 -- in RedisClaimTests
BUILD SUCCESS
```

Mutation check (tests catch real behaviour, not just compile): removed the existing-claim check in `claim.lua` and the `~= 'U'` guard in `reopen.lua` -> RedisClaimTests 13 run, 5 failures (sameBuyerAtOnce, claimAgain_whileClaimedOrUsed, claimAgain_afterReturned, claimAgain_afterReopen, reopen_twice). Scripts restored before commit.

Full: `./mvnw -B -pl common,inventory-service -am verify` -> BUILD SUCCESS; common 19 tests, inventory-service 66 tests, 0 failures. Also `./mvnw -B -q test-compile` for the whole reactor passes (ConflictException change is source-compatible).

## Concerns

1. Rebuild race window (inherent to the design, not fixable in this task): `markUsed` runs inside the Saga transaction, so Redis says `U` before the DB `remaining -= 1` commits. If a counter rebuild reads HVALS after the Redis write but `remaining` before the commit, the counter is one too high (possible oversell by 1). Reading claims before the DB shrinks the window but cannot close it; only matters when the counter is missing at that exact moment. Task 3 could narrow it further (e.g. markUsed after the DB write in the same tx is already assumed; or rebuild treating recent `U` specially).
2. `redis/users.acl` still lacks the `inventory` user (plan places that elsewhere; commit was limited to `common` and `inventory-service` per the brief). Until it is added, inventory in Compose cannot authenticate to Redis.
3. `RedisErrorAdvice` is scoped to `InternalFlashSaleController` so a PostgreSQL `DataAccessResourceFailureException` on other endpoints keeps its existing handling; a DB outage during the claim's terms load also maps to the same 503.
