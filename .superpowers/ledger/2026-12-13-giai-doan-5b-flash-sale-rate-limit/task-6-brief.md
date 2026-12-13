### Task 6: Gateway: route "Mua ngay" và rate limit

**Files:**
- Create: `RateLimitFilter.java`, `RateLimiter.java`, `BearerSubject.java`, `redis/token-bucket.lua`; test `RateLimitTests.java`, `RateLimitDisabledTests.java`, `TestJwts.java`
- Modify: `Routes.java`, `application.yml`, `pom.xml` (`spring-boot-starter-data-redis`; test: `spring-boot-testcontainers`, `testcontainers-junit-jupiter`), `GatewayRoutingTests.java`

**Interfaces:**
- Produces:
  - `BearerSubject.of(ServerRequest): Optional<String>`;
  - `RateLimiter.tryAcquire(String key): Decision`, với `record Decision(boolean allowed, Duration retryAfter)`;
  - `RateLimitFilter implements HandlerFilterFunction<ServerResponse, ServerResponse>`, gắn vào `orderRoute` khi `enabled`.

- [ ] **Step 1: Viết test (failing).** Order giả bằng WireMock, trả `200` cho mọi `POST`. `TestJwts.forSub(String sub)` dựng chuỗi `base64url(header).base64url({"sub": sub}).x` (không ký). Redis chạy trong Testcontainers, không ACL.

  ```java
  // RateLimitTests
  @Test void overTheLimit_is429WithRetryAfter() {
      // cùng sub: 10 POST /api/checkout liên tiếp → 200; cái thứ 11 → 429, application/problem+json, Retry-After ≥ 1
  }
  @Test void anotherBuyer_isNotAffected() { /* sub a hết token; sub b → 200 */ }
  @Test void checkoutBuyNowAndPay_shareOneBucket() { /* 4 checkout + 3 buy-now + 3 pay → 200; cái thứ 11 (pay) → 429 */ }
  @Test void reads_areNotLimited() { /* 30 GET /api/orders → 200 */ }
  @Test void tokensComeBack_overTime() { /* hết token; chờ 1,1 s → 5 request 200 */ }
  @Test void noToken_isPassedThrough() { /* 20 POST không Authorization → tất cả tới upstream */ }
  @Test void redisDown_letsRequestsThrough() { /* pause Redis; 20 POST cùng sub → tất cả 200 */ }
  @Test void buyNow_isRoutedToOrder() { /* POST /api/flash-sales/{id}/orders tới stub order */ }
  // RateLimitDisabledTests (marketplace.gateway.rate-limit.enabled=false)
  @Test void disabled_neverLimits() { /* 30 POST cùng sub → 200 */ }
  ```

- [ ] **Step 2: Chạy test, xác nhận fail.**
  Run: `./mvnw -B -pl gateway verify -Dtest='RateLimitTests,RateLimitDisabledTests' -Dsurefire.failIfNoSpecifiedTests=false`
  Expected: FAIL.

- [ ] **Step 3: Cài đặt.**
  - `token-bucket.lua`, với `KEYS[1]`, `ARGV` = `perSecond`, `burst`, `nowMillis`. Nó đọc `tokens`, `at`, cộng `(now − at) × perSecond / 1000` (tối đa `burst`), trừ 1 nếu `≥ 1`, rồi `PEXPIRE` khoảng `ceil(burst / perSecond × 1000) + 1000`. Trả `{allowed, retryAfterMillis}`, trong đó `retryAfterMillis = ceil((1 − tokens) × 1000 / perSecond)`.
  - `RateLimiter`: khoá `gateway:rate:` + `sub`; lỗi Redis thì `Decision(true, Duration.ZERO)` và `WARN`.
  - `RateLimitFilter` chỉ áp cho `POST` khớp `/api/checkout`, `/api/flash-sales/*/orders`, `/api/orders/*/pay` (dùng `PathPattern`). Khi chặn, trả ProblemDetail như Global Constraints.
  - `Routes.orderRoute`: thêm `"/api/flash-sales/*/orders"` vào `path(...)`; gắn `filter(rateLimitFilter)` **trước** circuit breaker, để request bị chặn không tính vào breaker.
  - `application.yml`: Redis và `marketplace.gateway.rate-limit.*` theo Global Constraints.

- [ ] **Step 4: Chạy toàn bộ test của gateway.**
  Run: `./mvnw -B -pl gateway verify`
  Expected: BUILD SUCCESS (gồm `GatewayRoutingTests`, `GatewayWithoutBreakerTests`).

- [ ] **Step 5: Commit.**

  ```bash
  git add gateway
  git commit -m "feat(gateway): route Buy now to the order service; rate limit checkout, Buy now and pay per user in Redis"
  ```

