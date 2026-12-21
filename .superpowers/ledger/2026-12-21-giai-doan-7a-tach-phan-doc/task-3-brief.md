### Task 3: Gateway chia lệnh và truy vấn

**Files:**
- Modify: `gateway/…/Routes.java`, `FallbackController.java`, `gateway/src/main/resources/application.yml`
- Test: `GatewayRoutingTests`, `GatewayWithoutBreakerTests`, `RateLimitTests`

**Interfaces:**
- Produces: hằng `Routes.ORDER_QUERY_BREAKER = "order-query"`; property `marketplace.gateway.order-query.{url,read-timeout,breaker-enabled}`; route `/v3/api-docs/order-query`.

- [ ] **Step 1: Sửa test (chưa đạt).** Thêm WireMock `orderQuery` (`ORDER_QUERY_URL`) trả `{"from":"order-query"}`; đưa nó vào các danh sách "không backend nào nhận request".
  - `orderReads_goToOrderQuery`: `GET` `/api/orders`, `/api/orders/{id}`, `/api/seller/shops/{id}/orders` cho `200`, body chứa `order-query`, `order` không nhận request nào.
  - `orderCommands_goToOrderService`: `POST` `/api/checkout`, `/api/orders/{id}/pay`, `/cancel`, `/confirm`, `/api/flash-sales/{id}/orders` tới `order`, `orderQuery` không nhận request nào.
  - `orderQueryTimeouts_openTheBreaker_commandsStillWork`: `orderQuery` trễ quá timeout 4 lần thì lần thứ 5 `503` dưới 100 ms, body chứa `Orders cannot be shown right now`; sau đó `POST /api/orders/{id}/pay` vẫn `200`.
  - `orderBreakerOpen_readsStillWork`: mở breaker `order` bằng `transitionToOpenState()`, `GET /api/orders` vẫn `200`.
  - `orderQueryApiDocs_areProxied`.
  - `order503s_doNotOpenTheBreaker` và `orderTimeouts_openTheBreaker_thenFallback503IsFast`: đổi các lời gọi `GET /api/orders/abc` tới Order thành `POST /api/orders/abc/pay`, giữ nguyên ý.
  - `GatewayWithoutBreakerTests`: chuyển stub `GET /api/orders/.*` sang `orderQuery`. `RateLimitTests`: `GET /api/orders` cần stub `orderQuery`.

- [ ] **Step 2: Chạy để thấy fail.** Run: `./mvnw -B -pl gateway test`. Expected: FAIL ở các test mới.

- [ ] **Step 3: Viết code.**
  - Route `order`: `method(HttpMethod.POST).and(path(…))` với các đường dẫn cũ trừ `/api/orders` và `/api/seller/shops/*/orders`.
  - Route `order-query`: `method(HttpMethod.GET).and(path("/api/orders", "/api/orders/**", "/api/seller/shops/*/orders", "/api/seller/shops/*/orders/**"))`, `RouteProxy` riêng, breaker tính mã `500, 502, 503, 504` như Catalog, `forward:/fallback/order-query`, không có rate limit.
  - `method` lấy từ `GatewayRequestPredicates`.
  - Fallback trả `503` với detail `Orders cannot be shown right now, try again later`.
  - `application.yml`: khối `order-query`, instance breaker `order-query` với `slow-call-duration-threshold: 2s` (bằng timeout của route), mục `order-query` trong Swagger UI.

- [ ] **Step 4: Chạy lại.** Lệnh của Step 2. Expected: PASS.

- [ ] **Step 5: Commit.** `feat(gateway): route order reads to order-query`

---

