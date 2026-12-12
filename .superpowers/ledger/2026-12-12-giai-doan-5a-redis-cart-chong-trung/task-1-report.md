# Task 1 report: cart-service

Status: DONE_WITH_CONCERNS

## Implemented
- New module `cart-service` (port 8088), registered in root `pom.xml`; `Dockerfile` updated (COPY pom, MODULE comment, EXPOSE 8088).
- `CartStore` over `StringRedisTemplate` with 4 Lua scripts in `src/main/resources/redis/` (set-quantity, remove, remove-ordered, read). Version never goes backwards (SET nowMillis when the version key is missing, then INCR). `read.lua` returns version and lines in one call. `setQuantity` keeps the first `addedAt`. `removeOrdered` removes a line only if `changedAtVersion <= cartVersion`, and does not bump the version.
- `Catalog` (batches of 100, throws `CatalogUnavailableException`), `CatalogClient`, `CatalogClientConfig` (registration `marketplace-cart`), `CartService`, `CartController`, `InternalCartController`, `CartDtos`, `RedisErrorAdvice` (503 ProblemDetail), `SecurityConfig`, `OpenApiConfig`, `ClockConfig`.
- Redis image pinned: `redis:8.12.2-alpine` (latest 8.x on Docker Hub, pulled and run). Constant: `TestcontainersConfiguration.REDIS_IMAGE`.

## TDD evidence
Honest note: I wrote the main code before the tests, so I did not watch a red run. The brief's expected red (compile error) was not captured. Tests were run green: CartStoreTests 9, CartApiTests 15, InternalCartApiTests 3.

## Verification
`./mvnw -B -pl cart-service -am verify` -> BUILD SUCCESS (common 19 tests, cart-service 27 tests).

## Tests
- CartStoreTests: all brief cases plus remove, removeOrdered (keeps lines changed after the order), removeOrdered with no ids.
- CartApiTests: ported monolith asserts, plus get_returnsTheVersion, view_catalogDown_listsLinesWithoutDetails, add_catalogDown_is503, add_unknownProduct_is404, redisDown_is503 (pauses the container).
- InternalCartApiTests: version and lines in order added, empty cart `{version:0, lines:[]}`, user tokens rejected (403).

## Concerns
- Line order uses `addedAt` in milliseconds, ties by productId (per contract). Two lines added in the same millisecond are ordered by productId, not insertion; tests with a required order use ordered UUIDs or a 5 ms sleep.
- The test container has no ACL, so tests blank `spring.data.redis.username/password` via `@SpringBootTest(properties)` (constants `NO_REDIS_USER`, `NO_REDIS_PASSWORD`). `@ServiceConnection` did not need extra work beyond that; I did not test whether it clears them alone.
- `remove-ordered.lua` touches only the lines key (KEYS[1]); the other scripts touch the lines and version keys, as ACL `~cart:*` needs.
- Kafka dependency and KafkaContainer are included now (per brief) but no listener exists yet (Task 2).
- `redis/users.acl`, compose and Keycloak client `marketplace-cart` are not part of this task.

## Fix report (review findings)
- `remove-ordered.lua` now takes KEYS[1] lines, KEYS[2] version; ARGV[1] cartVersion, ARGV[2] nowMillis, ARGV[3..] ids. If at least one line is removed it does EXISTS -> SET nowMillis -> INCR on the version key; no bump if none removed. Returns the count removed. `CartStore.removeOrdered` passes both keys and now(); Javadoc fixed.
- `CartStoreTests.removeOrdered_removesUnchangedLines_andKeepsLinesChangedSince` now asserts: removed == 1, a line changed after cartVersion is kept (and a line added after it), version after removal > previous version, and a second identical call removes 0 and leaves the version unchanged.
- Command: `./mvnw -B -pl cart-service -am verify -Dtest=CartStoreTests -Dsurefire.failIfNoSpecifiedTests=false`
- Output: `Tests run: 9, Failures: 0, Errors: 0, Skipped: 0` / `BUILD SUCCESS`.
