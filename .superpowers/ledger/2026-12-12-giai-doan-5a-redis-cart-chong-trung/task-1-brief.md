### Task 1: `cart-service`: giỏ trong Redis và API

**Files:**
- Create: `cart-service/pom.xml`, mọi file `main` của cart-service trong Cấu trúc file trừ `OrderPlacedListener.java`, `MessagingConfig.java`; test `TestcontainersConfiguration`, `TestUsers`, `CatalogStubs`, `CartStoreTests`, `CartApiTests`, `InternalCartApiTests`
- Modify: `pom.xml` (thêm `<module>cart-service</module>`), `Dockerfile` (COPY `cart-service/pom.xml`, thêm vào comment danh sách MODULE, `EXPOSE` thêm 8088)

**Interfaces:**
- Produces:
  - `CartStore`:
    - `long setQuantity(String buyerId, UUID productId, int quantity)`;
    - `long remove(String buyerId, UUID productId)`: trả phiên bản sau khi xoá; không đổi phiên bản nếu dòng không có;
    - `int removeOrdered(String buyerId, long cartVersion, Collection<UUID> productIds)`: dùng ở Task 2;
    - `StoredCart read(String buyerId)`.
  - `record StoredCart(long version, List<StoredLine> lines)` và `record StoredLine(UUID productId, int quantity, Instant addedAt, long changedAtVersion)`.
  - `GET /internal/carts/{buyerId}` trả `{version, lines[{productId, quantity}]}`: dùng ở Task 3.

- [ ] **Step 1: Khung module.** `pom.xml` giống `shipping-service/pom.xml` nhưng:
  - bỏ JPA, Flyway, PostgreSQL;
  - thêm `spring-boot-starter-data-redis`, `spring-boot-starter-security-oauth2-resource-server`, `spring-boot-starter-security-oauth2-client`, `spring-boot-starter-restclient`, `springdoc-openapi-starter-webmvc-api` (cùng phiên bản monolith đang dùng);
  - test: thêm `wiremock-spring-boot`, `spring-boot-starter-security-test`.

  `TestcontainersConfiguration`:
  - `@Bean @ServiceConnection(name = "redis") GenericContainer<?> redis()` với image đã ghim, `withExposedPorts(6379)`;
  - `KafkaContainer("apache/kafka:4.4.0")` như shipping-service.

  `application.yml`:
  - `server.port: 8088`, `spring.application.name: cart-service`;
  - cấu hình Redis, OAuth2 (resource server và client `marketplace-cart`), `marketplace.catalog.*` (connect-timeout 1s, read-timeout 2s), Kafka consumer `group-id: cart-service`, `auto-offset-reset: earliest`. Lấy từ Global Constraints và `inventory-service/src/main/resources/application.yml`.

  Nếu `@ServiceConnection` không xoá được `username`/`password` lấy từ `application.yml` (container trong test không có ACL), đặt `spring.data.redis.username=` và `spring.data.redis.password=` rỗng trong `@SpringBootTest(properties = …)` của các test.

- [ ] **Step 2: Viết test `CartStoreTests` (failing)** (`@SpringBootTest`, `@Import(TestcontainersConfiguration.class)`, mỗi test một `buyerId` ngẫu nhiên):

  ```java
  @Test void setQuantity_bumpsTheVersion_andStampsTheLine() {
      long v1 = store.setQuantity(b, p1, 2);
      long v2 = store.setQuantity(b, p2, 1);
      assertThat(v2).isGreaterThan(v1);
      var cart = store.read(b);
      assertThat(cart.version()).isEqualTo(v2);
      assertThat(cart.lines()).extracting(StoredLine::productId, StoredLine::quantity, StoredLine::changedAtVersion)
              .containsExactly(tuple(p1, 2, v1), tuple(p2, 1, v2));
  }
  @Test void setQuantity_again_keepsTheFirstAddedAt_andOrder() { /* p1, p2, rồi đổi p1 → thứ tự vẫn p1, p2; addedAt của p1 không đổi; changedAtVersion của p1 = phiên bản mới */ }
  @Test void remove_absentLine_keepsTheVersion() { long v = store.setQuantity(b, p1, 1); assertThat(store.remove(b, p2)).isEqualTo(v); }
  @Test void read_unknownBuyer_isVersionZeroAndEmpty() { assertThat(store.read(b)).isEqualTo(new StoredCart(0, List.of())); }
  @Test void version_afterVersionKeyLost_isStillGreater() {
      long before = store.setQuantity(b, p1, 1);
      redis.delete("cart:" + b + ":version");
      assertThat(store.setQuantity(b, p2, 1)).isGreaterThan(before);
  }
  @Test void setQuantity_concurrentOnOneCart_neverLosesAVersion() { /* 20 luồng, mỗi luồng một sản phẩm; 20 phiên bản trả về khác nhau từng đôi; cart.version() = max */ }
  ```

- [ ] **Step 3: Chạy test, xác nhận fail.**
  Run: `./mvnw -B -pl cart-service -am verify -Dtest=CartStoreTests -Dsurefire.failIfNoSpecifiedTests=false`
  Expected: FAIL (biên dịch lỗi: chưa có `CartStore`).

- [ ] **Step 4: Cài `CartStore`** với `StringRedisTemplate` và 4 `DefaultRedisScript<Long>` (riêng `read.lua` trả `List`) nạp từ `src/main/resources/redis/`.
  - `set-quantity.lua` và `remove.lua` tăng phiên bản theo Global Constraints. `set-quantity.lua` giữ `addedAt` của dòng đã có.
  - `read.lua` trả `[version, field1, value1, …]` trong **một lần gọi**, để phiên bản và các dòng luôn khớp nhau.
  - Mọi script chỉ chạm hai khoá được truyền qua `KEYS`, để ACL `~cart:*` áp dụng được.

- [ ] **Step 5: Chạy lại `CartStoreTests`.** Expected: PASS.

- [ ] **Step 6: Viết test API (failing).** Chuyển `monolith/src/test/java/com/marketplace/cart/CartApiTests.java` và `InternalCartApiTests.java` sang cart-service:
  - Catalog do WireMock giả (`CatalogStubs`: token endpoint và `GET /internal/products?ids=…`, cùng định dạng `ProductDetails` của monolith; xem `order-service/src/test/java/com/marketplace/order/MonolithStubs.java`);
  - giữ nguyên mọi assert hiện có;
  - thêm các test sau:

  ```java
  @Test void get_returnsTheVersion() { /* PUT p1 → body.version == store.read(b).version() */ }
  @Test void view_catalogDown_listsLinesWithoutDetails() {
      // PUT p1 qty 3 khi catalog sống, rồi catalog trả lỗi kết nối
      // GET /api/cart → 200, $.detailsUnavailable == true, $.items[0].quantity == 3, $.items[0].name == null, $.total == null
  }
  @Test void add_catalogDown_is503() { /* PUT → 503 application/problem+json; giỏ không đổi */ }
  @Test void add_unknownProduct_is404() { /* như monolith hiện nay */ }
  @Test void redisDown_is503() { /* pause container Redis bằng redis.getDockerClient().pauseContainerCmd(...); GET /api/cart → 503 problem; unpause trong finally */ }
  @Test void internalCart_returnsVersionAndLinesInOrderAdded() { /* token service: {version, lines[{productId, quantity}]} */ }
  @Test void internalCart_rejectsUserTokens() { /* 403 như monolith */ }
  ```

- [ ] **Step 7: Chạy test API, xác nhận fail.**
  Run: `./mvnw -B -pl cart-service -am verify -Dtest='CartApiTests,InternalCartApiTests' -Dsurefire.failIfNoSpecifiedTests=false`
  Expected: FAIL.

- [ ] **Step 8: Cài phần còn lại.**
  - `Catalog.products(Collection<UUID> ids): Map<UUID, Product>`: gọi theo lô tối đa 100 id, như `Monolith.products` của order-service. Không gọi được (`ResourceAccessException`, `HttpServerErrorException`, `OAuth2AuthorizationException`) thì ném `CatalogUnavailableException`. Không có breaker hay retry *(quyết định của người lập kế hoạch: một lần đọc, timeout 2 s là đủ cho trang giỏ)*.
  - `CatalogClientConfig`: như `inventory-service/.../CatalogClientConfig.java`, registration `marketplace-cart`.
  - `CartService`:
    - `view` bắt `CatalogUnavailableException` và trả dạng `detailsUnavailable`;
    - `setQuantity` để nó thành `503` (`ResponseStatusException`);
    - sản phẩm không có trong Catalog thì `404` như hiện nay.
  - `CartDtos.CartResponse(long version, List<CartItemResponse> items, @Nullable BigDecimal total, boolean detailsUnavailable)`. `SetQuantityRequest`, `CartItemResponse` giữ nguyên như monolith.
  - `RedisErrorAdvice`: `DataAccessResourceFailureException` và `QueryTimeoutException` thành `503` ProblemDetail, `detail` = `"The cart is unavailable, try again"`.
  - `SecurityConfig` theo mẫu của inventory-service:
    - `/actuator/health/**`, `GET /v3/api-docs/**`: `permitAll`;
    - `/api/cart/**`: `hasRole("BUYER")`;
    - `/internal/**`: `hasRole("SERVICE")`;
    - còn lại `denyAll`.
  - `OpenApiConfig`: title `"Marketplace cart"`.

- [ ] **Step 9: Chạy toàn bộ test của cart-service.**
  Run: `./mvnw -B -pl cart-service -am verify`
  Expected: BUILD SUCCESS.

- [ ] **Step 10: Commit.**

  ```bash
  git add pom.xml Dockerfile cart-service
  git commit -m "feat(cart): cart service with the cart in Redis and a version that bumps on every change"
  ```

