### Task 5: Breaker cho route Catalog và Cart

**Files:**
- Modify: `gateway/…/Routes.java`, `FallbackController.java`, `RouteProxy.java` (Javadoc), `gateway/src/main/resources/application.yml`, `compose.yaml`
- Test: `GatewayRoutingTests.java`, `GatewayWithoutBreakerTests.java`

**Interfaces:**
- Produces: breaker `catalog` và `cart`; fallback `/fallback/catalog` (`The catalog is not responding, try again later`) và `/fallback/cart` (`The cart is not responding, try again later`); property `marketplace.gateway.{catalog,cart}.{read-timeout,breaker-enabled}`.

- [ ] **Step 1: Viết test** trong `GatewayRoutingTests`, thêm `GATEWAY_CATALOG_TIMEOUT=300ms`, `GATEWAY_CART_TIMEOUT=300ms`.

  ```java
  @Test void catalogTimeouts_openTheBreaker_thenFallback503IsFast()   // 4 slow calls → 503; the 5th in under 100 ms; catalog received 4
  @Test void cartTimeouts_openTheBreaker_thenFallback503IsFast()
  @Test void cart503s_doNotOpenTheBreaker()      // 10 × PUT answered 503; GET /api/cart still 200; breaker "cart" CLOSED
  @Test void catalogBreakerOpen_cartStillAnswers()   // and the other way round
  @Test void catalog404s_doNotOpenTheBreaker()   // 10 × 404 → CLOSED
  ```

  Đổi `catalogUnreachable_returns502Problem` thành `catalogUnreachable_returns503Problem`. Chuyển bản `502` sang `GatewayWithoutBreakerTests`, giữ `Http1Only` cho WireMock.

  Run: `./mvnw -B -pl gateway test`
  Expected: FAIL ở các test mới.

- [ ] **Step 2: Viết code.** `catalogProxy` và `cartProxy` là hai `RouteProxy`, thay `http()` của hai route. Mã lỗi: Catalog `500, 502, 503, 504`; Cart `502, 504`, kèm comment nêu lý do như route Order. Breaker đặt `slow-call-duration-threshold` bằng timeout của route: 2 s và 5 s. `breaker-enabled` của cả hai dùng `GATEWAY_BREAKER_ENABLED`. `GATEWAY_DEFAULT_TIMEOUT` giờ chỉ còn áp dụng cho tài liệu API: sửa comment ở `application.yml`, `compose.yaml` và `Routes`.

  Run: `./mvnw -B -pl gateway test`
  Expected: PASS.

- [ ] **Step 3: Kiểm tra trên stack.** `docker compose up -d --build gateway`, rồi `docker compose pause catalog` và gọi `/api/products` 25 lần. Expected: các lần đầu khoảng 2 s, sau đó `503` dưới 100 ms, còn `GET /api/cart` vẫn `200`. `docker compose unpause catalog`: trong vòng 15 s `/api/products` trả `200`. Chạy `bash scripts/demo-outage-recovery.sh`: `DEMO OK`. Trong script này, sửa comment "the catalog route has no breaker" ở phần 4.

- [ ] **Step 4: Commit.**

  ```bash
  git add gateway compose.yaml scripts/demo-outage-recovery.sh
  git commit -m "feat(gateway): circuit breakers and their own timeouts for the catalog and cart routes"
  ```

