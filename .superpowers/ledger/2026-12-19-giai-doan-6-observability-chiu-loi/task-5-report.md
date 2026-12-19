# Task 5 report: breakers for the Catalog and Cart routes

Status: DONE. Commit: `be6daf4 feat(gateway): circuit breakers and their own timeouts for the catalog and cart routes`.

## What changed
- `Routes.java`: `catalogProxy` and `cartProxy` (`RouteProxy` beans, own connect/read timeout) replace `http()` on the catalog and cart routes. Breakers `catalog` (status codes 500, 502, 503, 504) and `cart` (502, 504), each with a comment on why, like the Order route. Constants `CATALOG_BREAKER`, `CART_BREAKER`. A comment says that only the API docs routes still use the global client and `GATEWAY_DEFAULT_TIMEOUT`.
- `FallbackController.java`: `/fallback/catalog` ("The catalog is not responding, try again later") and `/fallback/cart` ("The cart is not responding, try again later"), both 503 problem+json.
- `RouteProxy.java`: Javadoc updated.
- `application.yml`: `marketplace.gateway.catalog.{read-timeout: ${GATEWAY_CATALOG_TIMEOUT:2s}, breaker-enabled: ${GATEWAY_BREAKER_ENABLED:true}}` and the same for cart (`${GATEWAY_CART_TIMEOUT:5s}`). Resilience4j instances `catalog` (slow-call threshold 2s) and `cart` (5s). The comments on the global read timeout and the time limiter are updated.
- `compose.yaml`: `GATEWAY_CATALOG_TIMEOUT` (2s) and `GATEWAY_CART_TIMEOUT` (5s), plus a comment on `GATEWAY_DEFAULT_TIMEOUT` (API docs only).
- `scripts/demo-outage-recovery.sh`: the part 4 comment no longer says "the catalog route has no breaker".
- Tests: `GatewayRoutingTests` sets `GATEWAY_CATALOG_TIMEOUT=300ms` and `GATEWAY_CART_TIMEOUT=300ms`. New tests: `catalogTimeouts_openTheBreaker_thenFallback503IsFast`, `cartTimeouts_openTheBreaker_thenFallback503IsFast`, `cart503s_doNotOpenTheBreaker`, `catalogBreakerOpen_cartStillAnswers`, `cartBreakerOpen_catalogStillAnswers` (the "other way round" case), `catalog404s_doNotOpenTheBreaker`. `catalogUnreachable_returns502Problem` is renamed to `catalogUnreachable_returns503Problem`. The 502 version moved to `GatewayWithoutBreakerTests` as `catalogUnreachable_withoutBreaker_returns502Problem`, with the catalog WireMock using `GatewayRoutingTests.Http1Only`.

## RED (`./mvnw -B -pl gateway -am test`, before the code change)
```
Tests run: 21, Failures: 6 -- in GatewayRoutingTests
  cart503s_doNotOpenTheBreaker, catalogBreakerOpen_cartStillAnswers, cartBreakerOpen_catalogStillAnswers,
  catalogTimeouts_openTheBreaker_thenFallback503IsFast, cartTimeouts_openTheBreaker_thenFallback503IsFast,
  catalogUnreachable_returns503Problem
Tests run: 33, Failures: 6  BUILD FAILURE
```
These already passed before the change, as expected: `catalog404s_doNotOpenTheBreaker` (with no breaker, a breaker looked up by name is a new CLOSED one) and the moved 502 test in `GatewayWithoutBreakerTests`. The tests name the breakers with string literals, so RED fails on assertions and not on compilation.

## GREEN
```
GatewayRoutingTests 21/0, GatewayWithoutBreakerTests 3/0, RateLimitTests 8/0, RateLimitDisabledTests 1/0
Tests run: 33, Failures: 0, Errors: 0  BUILD SUCCESS
```

## Step 3, on the stack (GitHub runner, 4 cores; whole stack `docker compose up -d --build --wait`, telemetry off)
- Before the pause: `/api/products` 200.
- `docker compose pause catalog`, then 25 x `GET /api/products?page=0&size=5`: calls 1-19 returned 503 in 2.007-2.08 s each (the 2 s route timeout, then the fallback). Calls 20-25 returned 503 in 3.5-4.1 ms (breaker OPEN). It opens at call 20 because the window is 20 calls: 1 success before the pause plus 19 timeouts.
- `GET /api/cart` (buyer1) with the catalog paused: 200 in 0.68 s.
- `/actuator/circuitbreakers`: `{"cart":"CLOSED","catalog":"OPEN","inventory":"CLOSED","order":"CLOSED"}`.
- `docker compose unpause catalog`: `/api/products` returned 200 again 9.3 s later (within 15 s).
- `bash scripts/demo-outage-recovery.sh`: exit 0, `DEMO OK`. Recovery times: Kafka 5 s; order killed 45 s; catalog healthy 9 s after start; order healthy 11 s after start.
- Stack taken down at the end (`docker compose down`, volumes kept).

## Notes
- README still says the breakers are only on the Order and inventory routes (line 150). The plan's docs task (Step 2: "Catalog hay Cart không phản hồi trả 503") covers this, so README was not touched here.
- The cart breaker leaves 503 out. This also means a 503 from the cart's own Redis advice ("The cart is unavailable") does not count. That follows the brief's status codes.
- I ran `./mvnw -pl gateway -am install -DskipTests` once before RED, which refreshed the local `~/.m2` artifacts. It had no other effect.
