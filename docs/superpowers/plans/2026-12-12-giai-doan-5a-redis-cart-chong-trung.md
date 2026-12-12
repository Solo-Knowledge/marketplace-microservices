# Giai đoạn 5a — Redis, Cart và chống checkout trùng Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Đưa Redis vào hệ thống. Chuyển giỏ hàng ra `cart-service` (lưu trong Redis, có số phiên bản giỏ). Làm checkout không tạo đơn trùng, kể cả khi client gửi lại request hay checkout lại cùng một giỏ. Chứng minh bằng load test K3.

**Architecture:**
- **cart-service** sở hữu giỏ. Giỏ nằm trong Redis. Mọi thay đổi chạy bằng Lua script nên nguyên tử: tăng **phiên bản giỏ** và ghi phiên bản đó lên dòng vừa đổi (`changedAtVersion`).
- Consumer `OrderPlaced` của cart-service chỉ xoá những dòng **không đổi kể từ lúc checkout** (`changedAtVersion ≤ cartVersion` của đơn).
- **order-service** đọc giỏ từ cart-service, lấy cả phiên bản. Nó ghi `(người mua, phiên bản giỏ)` và `Idempotency-Key` (nếu có) vào bảng `checkouts`, cùng transaction với việc tạo đơn. Checkout trùng nhận lại đúng bộ đơn cũ.
- Monolith mất module cart và Kafka, chỉ còn Catalog. Gateway chuyển `/api/cart/**` sang cart-service.

**Tech Stack:** Java 25, Spring Boot 4.1.3 (`spring-boot-starter-data-redis` với Lettuce, `spring-boot-starter-kafka`, `spring-boot-starter-restclient`, `spring-boot-starter-security-oauth2-client`), Redis 8 (image `redis:8.x-alpine`), PostgreSQL 18, Flyway, Testcontainers 2.x (`GenericContainer` cho Redis với `@ServiceConnection(name = "redis")`, Postgres, Kafka), WireMock (`wiremock-spring-boot`), Thymeleaf + HTMX, k6 2.4.0, bash + curl + jq.

**Spec:** `docs/superpowers/specs/2026-12-12-giai-doan-5-dong-thoi-va-tai-cao-design.md`. Plan này phủ phần "5a" ở mục 8 của spec, cùng các mục 5a dùng:
- 4.5 (thế nào là checkout trùng), 4.9 (Cart lưu chính trong Redis);
- 5 (cổng, bảng app), 6.1 (Redis), 6.2 (`cartVersion` trong event của Order);
- 7.1 (cart-service), 7.2 (checkout chống trùng), 7.5 và 7.6 (phần 5a), 7.8 (client `marketplace-cart`), 7.9;
- 9.1 (hai dòng của 5a), 9.2 (`k3-duplicate-checkout.sh`, `k6-duplicate-replay.sh`), 9.3 (K3, checkout thường);
- 10 (ADR-007 và journal, phần của 5a).

ADR-007 được viết ở mốc này, sớm hơn mục 8 của spec (spec xếp nó vào 5b), vì nó ghi lại đúng những gì 5a xây.

## Global Constraints

**Giữ nguyên từ giai đoạn 4**
- Mọi Global Constraints của plan 4a vẫn áp dụng (`docs/superpowers/plans/2026-12-09-giai-doan-4a-xuong-song-saga.md`):
  - topic 3 partition, key là `orderId`, header `message-id` và `message-type`;
  - ba loại lỗi của consumer;
  - consumer group mang tên service;
  - không có module DTO dùng chung (ADR-002).
- **Không đổi URL `/api/**`.** Chỉ được thêm field vào response.
- Không chuyển dữ liệu cũ. Lên 5a cần `docker compose down -v`, vì có database user Redis mới và client Keycloak mới. Ghi chú này vào README.

**App và hạ tầng mới**

| App | Module, package | Cổng | Lưu trữ | `mem_limit` |
|---|---|---|---|---|
| redis | image `redis:8.x-alpine`. Ghim một tag `8.x.y-alpine` cụ thể, là tag 8.x mới nhất trên Docker Hub lúc làm Task 6. Dùng cùng tag trong Compose và trong Testcontainers | 6379 | volume `redisdata` | 256m |
| cart-service | `cart-service`, `com.marketplace.cart`, class `CartApplication` | 8088 | Redis | 320m |

**Redis** (spec 6.1)
- Chạy với `--appendonly yes --appendfsync everysec --maxmemory 200mb --maxmemory-policy noeviction --aclfile /usr/local/etc/redis/users.acl`.
- File `redis/users.acl`. Mật khẩu chỉ dùng cục bộ, ghi rõ trong comment đầu file:

  ```
  user default off
  user healthcheck on nopass +ping
  user cart on >cart-dev-secret ~cart:* +@all -@dangerous
  ```

  5b sẽ thêm user `inventory` và `gateway`.
- Khoá của giỏ:
  - `cart:{buyerId}:lines`: hash, field là `productId`, giá trị là `"<quantity>:<addedAtEpochMillis>:<changedAtVersion>"`;
  - `cart:{buyerId}:version`: số nguyên.
- **Phiên bản giỏ không bao giờ lùi** *(quyết định của người lập kế hoạch)*. Mỗi lần tăng phiên bản, script làm như sau:

  ```lua
  if redis.call('EXISTS', versionKey) == 0 then redis.call('SET', versionKey, nowMillis) end
  return redis.call('INCR', versionKey)
  ```

  Lý do: AOF `everysec` có thể mất tối đa khoảng một giây ghi khi Redis chết. Nếu phiên bản bắt đầu lại từ 1, một giỏ mới sẽ trùng `(người mua, phiên bản)` với một checkout cũ, và nhận nhầm bộ đơn cũ. Bắt đầu từ giờ hiện tại (mili giây) thì phiên bản mới luôn lớn hơn mọi phiên bản trước. Số này nhỏ hơn 2^53 nên JavaScript và JSON đọc đúng.

**Client Keycloak mới** (spec 7.8)
- `marketplace-cart`: service account, vai trò realm `service`, secret `cart-dev-secret` ("Cart service calling the catalog (secret: local development only)"). Cấu hình giống `marketplace-inventory`, kể cả protocol mapper `realm roles`.

**Cấu hình**

| Thuộc tính | Biến môi trường | Mặc định |
|---|---|---|
| `spring.data.redis.host` / `.port` | `REDIS_HOST` / `REDIS_PORT` | `localhost` / `6379` |
| `spring.data.redis.username` / `.password` | `REDIS_USERNAME` / `REDIS_PASSWORD` | `cart` / `cart-dev-secret` |
| `spring.data.redis.timeout` | | `1s` |
| `marketplace.catalog.url` (cart-service) | `CATALOG_URL` | `http://localhost:8090` |
| `spring.http.serviceclient.cart.base-url` (order-service) | `CART_URL` | `http://localhost:8088` |
| `marketplace.gateway.cart.url` | `CART_URL` | `http://localhost:8088` |
| secret client `marketplace-cart` | `CART_CLIENT_SECRET` | `cart-dev-secret` |

**Hợp đồng** (spec 6.2, 7.1, 7.2)
- `GET /internal/carts/{buyerId}` trả `{version, lines[{productId, quantity}]}`. Dòng theo thứ tự thêm vào giỏ (`addedAt` tăng dần, trùng thì theo `productId`). Giỏ rỗng hoặc chưa có: `{version: 0, lines: []}`.
- `GET /api/cart` và `PUT /api/cart/items/{id}` trả `{version, items[…như cũ], total, detailsUnavailable}`.
  - `detailsUnavailable = true` khi không đọc được Catalog. Khi đó mỗi dòng có `shopId`, `name`, `unitPrice`, `lineTotal` là `null`, `available = true`, và `total = null`.
- Event của Order (cả 9 loại) thêm field `cartVersion` (số, nullable). Đơn tạo từ checkout luôn có giá trị.
- Checkout nhận header tuỳ chọn `Idempotency-Key`: 1–100 ký tự in được (ASCII 0x21–0x7E). Sai định dạng thì `400` ProblemDetail.
- Khi trả lại kết quả cũ: `200`, cùng body dạng `{checkoutId, orders[…]}` với **trạng thái hiện tại** của các đơn, header `Idempotent-Replayed: true`.

## Review Focus

Những trường hợp spec ngầm đòi hỏi nhưng dễ bị bỏ sót, xếp theo khả năng gặp phải. Mỗi dòng ghi test sẽ chứng minh nó.

- **Gửi lại cùng `Idempotency-Key` sau khi giỏ đã được xoá** (mất câu trả lời rồi client thử lại). Kỳ vọng: nhận lại bộ đơn cũ, không phải `422 Cart is empty`, và không đọc giỏ. Test `checkout_sameKeyAfterCartCleared_replaysWithoutReadingTheCart` (Task 3).
- **Người mua thêm lại đúng sản phẩm đó ngay sau checkout, trước khi `OrderPlaced` tới.** Kỳ vọng: dòng mới được giữ. Test `orderPlaced_lineChangedAfterCheckout_isKept` (Task 2), và trên stack thật trong `k6-duplicate-replay.sh` (Task 6).
- **Hai tab checkout cùng lúc, mỗi tab một `Idempotency-Key` khác nhau.** Kỳ vọng: một bộ đơn. Test `checkout_differentKeysSameCartAtOnce_createsOrdersOnce` (Task 3).
- **Catalog chết khi người mua mở giỏ.** Kỳ vọng: vẫn thấy các dòng và số lượng, kèm thông báo; thêm sản phẩm thì `503`. Test `view_catalogDown_listsLinesWithoutDetails`, `add_catalogDown_is503` (Task 1) và `cart_detailsUnavailable_showsQuantitiesAndMessage` (Task 5).
- **Redis mất phiên bản giỏ** (Redis khởi động lại, mất phần AOF chưa ghi). Kỳ vọng: phiên bản kế tiếp vẫn lớn hơn mọi phiên bản trước, nên không trả nhầm checkout cũ. Test `version_afterVersionKeyLost_isStillGreater` (Task 1).

## Cấu trúc file

```
redis/users.acl                                   (mới) ACL của Redis
cart-service/                                      (mới)
  pom.xml
  src/main/java/com/marketplace/cart/
    CartApplication.java
    CartStore.java          Redis: Lua scripts, StoredCart, StoredLine
    Catalog.java            gọi /internal/products của Catalog; CatalogUnavailableException
    CatalogClient.java      @HttpExchange
    CatalogClientConfig.java token service (client marketplace-cart)
    CartService.java        view, setQuantity, remove
    CartController.java     /api/cart/**
    InternalCartController.java  /internal/carts/{buyerId}
    CartDtos.java
    RedisErrorAdvice.java   Redis không trả lời → 503 ProblemDetail
    OrderPlacedListener.java
    MessagingConfig.java
    SecurityConfig.java
    OpenApiConfig.java
  src/main/resources/application.yml
  src/main/resources/redis/{set-quantity,remove,remove-ordered,read}.lua
  src/test/java/com/marketplace/cart/
    TestcontainersConfiguration.java, TestUsers.java, CatalogStubs.java
    CartStoreTests.java, CartApiTests.java, InternalCartApiTests.java, OrderPlacedListenerTests.java
common/src/main/java/com/marketplace/common/messaging/
  KafkaErrorHandling.java   (mới) DefaultErrorHandler + isTransient, tách khỏi ConsumerConfiguration
  ConsumerConfiguration.java (sửa) @Import(KafkaErrorHandling.class), chỉ còn IdempotentConsumer
order-service/
  src/main/resources/db/migration/V5__checkouts.sql   (mới)
  src/main/java/com/marketplace/order/Checkouts.java  (mới) bảng checkouts
  src/main/java/com/marketplace/order/remote/{CartClient,CartDtos,Carts}.java (mới)
  sửa: CheckoutService, CheckoutController, Order, OrderSnapshot, OrderRepository, remote/{Monolith,MonolithClient,MonolithDtos,RemoteClientsConfig}, application.yml
  test: CheckoutTests, MonolithStubs
monolith/   xoá package cart và test của nó; V13__drop_cart.sql; bỏ Kafka
gateway/    Routes (route cart, api-docs cart), application.yml, GatewayRoutingTests
web/        ApiDtos.Cart, templates/buyer/cart.html, CartPageTests
keycloak/marketplace-realm.json, compose.yaml, Dockerfile, pom.xml
scripts/    smoke.sh, k6-duplicate-replay.sh, k3-duplicate-checkout.sh (mới), k6/k3-duplicate-checkout.js (mới), k6/run-baseline.sh
docs/       adr/0007-what-counts-as-a-duplicate-checkout.md (mới), journal/phase-5-concurrency-and-load.md (mới), README.md, thiết kế tổng mục 9
```

---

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

### Task 2: Consumer `OrderPlaced` của cart-service

**Files:**
- Create: `common/src/main/java/com/marketplace/common/messaging/KafkaErrorHandling.java`, `cart-service/src/main/java/com/marketplace/cart/{OrderPlacedListener,MessagingConfig}.java`, `cart-service/src/test/java/com/marketplace/cart/OrderPlacedListenerTests.java`
- Modify: `common/src/main/java/com/marketplace/common/messaging/ConsumerConfiguration.java`

**Interfaces:**
- Consumes: `CartStore.removeOrdered(String buyerId, long cartVersion, Collection<UUID> productIds)` (Task 1).
- Produces: `KafkaErrorHandling`, cấu hình dùng được với `@Import` mà không cần JDBC. Nó gồm bean `DefaultErrorHandler kafkaErrorHandler(...)` và `static boolean isTransient(Throwable)`, chuyển nguyên từ `ConsumerConfiguration`. `ConsumerConfiguration` thêm `@Import(KafkaErrorHandling.class)` và chỉ còn bean `IdempotentConsumer`. Các service đang `@Import(ConsumerConfiguration.class)` không phải sửa.

- [ ] **Step 1: Tách `KafkaErrorHandling`.** Chạy lại test của `common` để chắc việc tách không đổi hành vi.
  Run: `./mvnw -B -pl common verify`
  Expected: BUILD SUCCESS (`ConsumerTests` vẫn xanh).

- [ ] **Step 2: Viết `OrderPlacedListenerTests` (failing)** (gửi record lên `order-events` bằng `KafkaTemplate`, với header `message-id`, `message-type`; chờ bằng Awaitility như `monolith/src/test/java/com/marketplace/cart/OrderPlacedListenerTests.java`):

  ```java
  @Test void orderPlaced_removesTheOrderedLinesOfThatBuyerOnly() { /* b1 và b2 cùng có p1; OrderPlaced(b1, cartVersion = phiên bản hiện tại, [p1]) → giỏ b1 không còn p1, giỏ b2 giữ p1 */ }
  @Test void orderPlaced_lineChangedAfterCheckout_isKept() {
      long atCheckout = store.setQuantity(b, p1, 1);
      store.setQuantity(b, p1, 2);                       // thêm lại sau checkout
      send(orderPlaced(b, atCheckout, p1));
      // mốc đồng bộ: ngay sau đó gửi OrderPlaced cho người mua b2 (đã có p2) với CÙNG record key,
      // nên cùng partition và được xử lý sau; chờ tới khi giỏ b2 mất p2, rồi:
      assertThat(store.read(b).lines()).extracting(StoredLine::productId, StoredLine::quantity).containsExactly(tuple(p1, 2));
  }
  @Test void orderPlaced_sameMessageAgain_changesNothing() { /* gửi 2 lần cùng message-id, ở giữa người mua thêm lại p1 → p1 vẫn còn */ }
  @Test void otherOrderEventTypes_areIgnored() { /* OrderReserved mang lines → giỏ không đổi */ }
  @Test void orderPlaced_withoutCartVersion_isDeadLettered() { /* record xuất hiện trên order-events-dlt; giỏ không đổi */ }
  @Test void orderPlaced_withoutBuyerIdOrLines_isDeadLettered() { /* như monolith */ }
  @Test void redisDown_isRetriedThenApplied() { /* pause Redis, gửi OrderPlaced, chờ 3 s, unpause → dòng bị xoá; không có gì trên -dlt */ }
  ```

- [ ] **Step 3: Chạy test, xác nhận fail.**
  Run: `./mvnw -B -pl cart-service -am verify -Dtest=OrderPlacedListenerTests -Dsurefire.failIfNoSpecifiedTests=false`
  Expected: FAIL.

- [ ] **Step 4: Cài đặt.**
  - `MessagingConfig`: `@Import(KafkaErrorHandling.class)`, bean `Topics.consumed(Topics.ORDER_EVENTS)`.
  - `OrderPlacedListener`: `@KafkaListener(topics = Topics.ORDER_EVENTS, groupId = "cart-service")`.
    - Bỏ qua mọi loại khác `OrderPlaced`.
    - Đọc `record OrderPlaced(String buyerId, Long cartVersion, List<Line> lines)` bằng `JsonMapper`. JSON hỏng, thiếu `buyerId`, `cartVersion`, `lines` hay `productId`: ném `InvalidMessageException`.
    - Gọi `store.removeOrdered(...)`. Không có `processed_messages`: việc xoá có điều kiện tự nó idempotent (spec 7.1).
  - `remove-ordered.lua`: với mỗi `productId` có trong hash và có `changedAtVersion ≤ ARGV[cartVersion]` thì `HDEL`. Có xoá ít nhất một dòng thì tăng phiên bản. Trả số dòng đã xoá.

- [ ] **Step 5: Chạy toàn bộ test của cart-service và common.**
  Run: `./mvnw -B -pl common,cart-service -am verify`
  Expected: BUILD SUCCESS.

- [ ] **Step 6: Commit.**

  ```bash
  git add common cart-service
  git commit -m "feat(cart): OrderPlaced removes only the lines unchanged since checkout; error handling without JDBC"
  ```

### Task 3: order-service: giỏ từ cart-service, chống checkout trùng

**Files:**
- Create: `order-service/src/main/resources/db/migration/V5__checkouts.sql`, `order-service/src/main/java/com/marketplace/order/Checkouts.java`, `order-service/src/main/java/com/marketplace/order/remote/{CartClient,CartDtos,Carts}.java`
- Modify: `CheckoutService.java`, `CheckoutController.java`, `Order.java`, `OrderSnapshot.java`, `OrderRepository.java`, `remote/Monolith.java`, `remote/MonolithClient.java`, `remote/MonolithDtos.java`, `remote/RemoteClientsConfig.java`, `src/main/resources/application.yml`
- Test: `order-service/src/test/java/com/marketplace/order/{CheckoutTests,MonolithStubs}.java`

**Interfaces:**
- Consumes: `GET /internal/carts/{buyerId}` → `{version, lines[{productId, quantity}]}` (Task 1).
- Produces:
  - `remote/Carts.cartOf(String buyerId): CartDtos.CartView`, với `public record CartView(long version, List<CartLine> lines)` và `public record CartLine(UUID productId, int quantity)`. Không gọi được thì `503`, `detail` = `"The cart could not be read, try again"`.
  - `Monolith` chỉ còn `products(...)`; câu `503` của nó đổi thành `"The product details could not be read, try again"`.
  - `CheckoutService.checkout(String buyerId, @Nullable String idempotencyKey): CheckoutResult`, với `record CheckoutResult(CheckoutResponse response, boolean replayed)`.
  - Event của Order có field `cartVersion` (Task 2 đọc nó).

- [ ] **Step 1: Migration `V5__checkouts.sql`.**

  ```sql
  -- One row per checkout that created orders: what makes a second checkout of the same cart, or a resent
  -- request with the same Idempotency-Key, return the first one's orders (phase 5 design, 4.5 and 7.2).
  CREATE TABLE checkouts (
      checkout_id     UUID         PRIMARY KEY,
      buyer_id        VARCHAR(64)  NOT NULL,
      cart_version    BIGINT       NOT NULL,
      idempotency_key VARCHAR(100),
      created_at      TIMESTAMPTZ  NOT NULL DEFAULT now(),
      CONSTRAINT uq_checkouts_cart_version UNIQUE (buyer_id, cart_version),
      CONSTRAINT uq_checkouts_idempotency_key UNIQUE (buyer_id, idempotency_key)
  );
  ALTER TABLE orders ADD COLUMN cart_version BIGINT;
  CREATE INDEX idx_orders_checkout ON orders (checkout_id);
  ```

- [ ] **Step 2: Sửa test helper.**
  - `MonolithStubs.cart(String buyerId, long version, CartItem... items)` trả `{"version":…, "lines":[…]}`.
  - Thêm hằng `CART_URL = "spring.http.serviceclient.cart.base-url"`. Các test class dùng `MonolithStubs` khai báo `@ConfigureWireMock(name = "monolith", baseUrlProperties = {MonolithStubs.MONOLITH_URL, MonolithStubs.CART_URL})`: cùng một WireMock giả cả hai service, vì đường dẫn không trùng nhau.
  - Mọi lời gọi `cart(...)` hiện có truyền thêm một phiên bản (ví dụ `1`).

- [ ] **Step 3: Viết test (failing)** trong `CheckoutTests`.
  - Bỏ `@Disabled` khỏi `checkoutTwiceAtOnce_createsOrdersOnce`. Assert thêm: cả hai câu trả lời là `200` và cùng `checkoutId`.
  - Thêm các test sau:

  ```java
  @Test void checkout_sameCartVersionAgain_replaysTheSameOrders() {
      // cart b1 version 7; checkout → 200; checkout lần 2 (giỏ vẫn version 7) → 200, cùng checkoutId,
      // header Idempotent-Replayed == "true"; orders.count() == 1; orders.outbox("OrderPlaced") có 1 dòng
  }
  @Test void checkout_sameKeyAfterCartCleared_replaysWithoutReadingTheCart() {
      // header Idempotency-Key: k1 → 200; stub giỏ đổi thành version 8, rỗng; gửi lại với k1 → 200 cùng checkoutId, replayed;
      server.verify(1, getRequestedFor(urlPathEqualTo("/internal/carts/b1")));
  }
  @Test void checkout_differentKeysSameCartAtOnce_createsOrdersOnce() { /* 2 luồng, key k1 và k2, cùng version → cả hai 200 cùng checkoutId; orders.count() == 1 */ }
  @Test void checkout_noKey_afterCartCleared_is422() { /* giỏ rỗng → 422 "Cart is empty", không có dòng checkouts mới */ }
  @Test void replay_showsTheOrdersCurrentStatus() { /* checkout, đổi đơn sang RESERVED qua Orders helper, replay → $.orders[0].status == "RESERVED" */ }
  @Test void checkout_writesCartVersionIntoTheOrderAndItsEvents() { /* version 42 → orders.cart_version = 42; payload OrderPlaced có $.cartVersion == 42 */ }
  @Test void checkout_badIdempotencyKey_is400() { /* key 101 ký tự, và key có dấu cách → 400 problem; không đọc giỏ */ }
  @Test void checkout_cartServiceDown_returns503AndCreatesNothing() { /* đổi tên từ checkout_monolithDown_…; assert detail "The cart could not be read, try again" */ }
  ```

- [ ] **Step 4: Chạy test, xác nhận fail.**
  Run: `./mvnw -B -pl order-service -am verify -Dtest=CheckoutTests -Dsurefire.failIfNoSpecifiedTests=false`
  Expected: FAIL.

- [ ] **Step 5: Cài đặt.**
  - `remote/CartClient`: `@GetExchange("/internal/carts/{buyerId}") CartDtos.CartView cart(@PathVariable String buyerId)`.
  - `RemoteClientsConfig`: thêm `@ImportHttpServices(group = "cart", types = CartClient.class)`.
  - `remote/Carts`: như `Monolith.call`, `TARGET = "cart"`.
  - `application.yml`:
    - `spring.http.serviceclient.cart` (base-url theo Global Constraints, connect 1s, read 2s);
    - `resilience4j` thêm instance `cart` cho circuitbreaker, bulkhead, retry, cùng cấu hình với `monolith`.
  - Xoá phần giỏ khỏi `MonolithClient` và `MonolithDtos`.
  - `Order`: field `@Nullable Long cartVersion` (cột `cart_version`), thêm tham số vào cuối constructor. `OrderSnapshot` thêm `@Nullable Long cartVersion` ngay sau `trackingCode`.
  - `OrderRepository.findByCheckoutIdOrderByCreatedAtAscIdAsc(UUID checkoutId): List<Order>`.
  - `Checkouts` (JdbcTemplate):
    - `Optional<UUID> byKey(String buyerId, String key)`;
    - `Optional<UUID> byCartVersion(String buyerId, long cartVersion)`;
    - `void record(UUID checkoutId, String buyerId, long cartVersion, @Nullable String key)`.
  - `CheckoutService.checkout`, đúng thứ tự spec 7.2:
    1. có key và `byKey` thấy: trả lại;
    2. `carts.cartOf`; `byCartVersion` thấy: trả lại;
    3. giỏ rỗng: `422 "Cart is empty"`;
    4. tra sản phẩm, rồi trong **một transaction** tạo các đơn (mang `cartVersion`) và `checkouts.record(...)`.

    Transaction ném `DuplicateKeyException` thì tra lại theo key (nếu có) rồi theo phiên bản giỏ, và trả kết quả đó. Vẫn không thấy thì ném tiếp lỗi gốc.
    Trả lại = `CheckoutResponse(checkoutId, findByCheckoutId…(…).map(CheckoutOrder::from))`, `replayed = true`.
  - `CheckoutController`: `@RequestHeader(name = "Idempotency-Key", required = false)`, kiểm tra theo Global Constraints (sai thì `ResponseStatusException(BAD_REQUEST, "Idempotency-Key must be 1 to 100 printable ASCII characters")`). Trả `ResponseEntity` kèm header `Idempotent-Replayed: true` khi `replayed`.

- [ ] **Step 6: Chạy toàn bộ test của order-service.**
  Run: `./mvnw -B -pl order-service -am verify`
  Expected: BUILD SUCCESS, không còn test nào `@Disabled` trong `CheckoutTests`.

- [ ] **Step 7: Commit.**

  ```bash
  git add order-service
  git commit -m "feat(order): checkout reads the cart service and returns the first checkout's orders for the same cart or Idempotency-Key"
  ```

### Task 4: Monolith bỏ module cart và Kafka

**Files:**
- Delete: `monolith/src/main/java/com/marketplace/cart/` (cả package), `monolith/src/test/java/com/marketplace/cart/` (cả package)
- Create: `monolith/src/main/resources/db/migration/V13__drop_cart.sql`
- Modify: `monolith/pom.xml`, `monolith/src/main/resources/application.yml`, `monolith/src/test/java/com/marketplace/TestcontainersConfiguration.java`, `monolith/src/main/java/com/marketplace/common/security/SecurityConfig.java`, `monolith/src/main/java/com/marketplace/common/web/OpenApiConfig.java`, `monolith/src/test/java/com/marketplace/common/security/SecurityTests.java` (nếu có test về `/api/cart` hay `/internal/carts`)

- [ ] **Step 1: Xoá.**
  - Xoá package `cart` ở `main` và `test`.
  - `V13__drop_cart.sql`:

    ```sql
    -- The cart moved to the cart service (Redis), and with it the monolith's only Kafka listener.
    DROP TABLE cart_items;
    DROP TABLE processed_messages;
    ```

  - Bỏ `spring-boot-starter-kafka`, `testcontainers-kafka`, `spring-boot-starter-kafka-test` khỏi `monolith/pom.xml`; bỏ `spring.kafka` khỏi `application.yml`; bỏ `KafkaContainer` khỏi `TestcontainersConfiguration`.
  - `SecurityConfig` bỏ quy tắc `/api/cart/**` và `/internal/carts/**`.
  - `OpenApiConfig` title thành `"Marketplace monolith: catalog"`, version `"phase-5"`.

- [ ] **Step 2: Chạy test của monolith.**
  Run: `./mvnw -B -pl monolith -am verify`
  Expected: BUILD SUCCESS. `ModularityTests` chỉ còn `catalog` và `common`.

- [ ] **Step 3: Commit.**

  ```bash
  git add -A monolith
  git commit -m "refactor(monolith): the cart and the Kafka listener leave the monolith, only the catalog remains"
  ```

### Task 5: Gateway, web và Keycloak

**Files:**
- Modify: `gateway/src/main/java/com/marketplace/gateway/Routes.java`, `gateway/src/main/resources/application.yml`, `gateway/src/test/java/com/marketplace/gateway/GatewayRoutingTests.java`, `web/src/main/java/com/marketplace/web/api/ApiDtos.java`, `web/src/main/resources/templates/buyer/cart.html`, `web/src/test/java/com/marketplace/web/buyer/CartPageTests.java`, `keycloak/marketplace-realm.json`

**Interfaces:**
- Consumes: `CartResponse` của Task 1 (`version`, `total` nullable, `detailsUnavailable`).

- [ ] **Step 1: Viết test (failing).**
  - `GatewayRoutingTests`: thêm `@ConfigureWireMock(name = "cart", baseUrlProperties = "CART_URL")`.

    ```java
    @Test void cartPaths_goToTheCartService() { /* GET /api/cart và PUT /api/cart/items/{id} tới WireMock "cart", monolith không nhận request nào */ }
    @Test void cartApiDocs_areRouted() { /* GET /v3/api-docs/cart → WireMock "cart" nhận GET /v3/api-docs */ }
    ```

  - `CartPageTests`:

    ```java
    @Test void cart_detailsUnavailable_showsQuantitiesAndMessage() {
        // API trả detailsUnavailable=true, total=null, một dòng quantity 3, name null
        // trang có "Không tải được thông tin sản phẩm, thử lại sau." và số lượng 3; không lỗi template
    }
    ```

- [ ] **Step 2: Chạy test, xác nhận fail.**
  Run: `./mvnw -B -pl gateway,web -am verify -Dtest='GatewayRoutingTests,CartPageTests' -Dsurefire.failIfNoSpecifiedTests=false`
  Expected: FAIL.

- [ ] **Step 3: Cài đặt.**
  - Gateway:
    - bean `cartRoute`, khai báo **trước** `monolithRoute`: `route("cart").route(path("/api/cart", "/api/cart/**"), http()).before(uri(cartUrl)).onError(ResourceAccessException.class, Routes::upstreamFailed)`. Không có breaker: như route monolith, các route còn lại không có breaker là phi mục tiêu đã ghi;
    - `apiDocsRoutes` thêm `cart-api-docs`;
    - `application.yml` thêm `marketplace.gateway.cart.url` và `springdoc.swagger-ui.urls` mục `cart`.
  - Web:
    - `ApiDtos.Cart(long version, List<CartItem> items, @Nullable BigDecimal total, boolean detailsUnavailable)`;
    - `cart.html`: khi `detailsUnavailable` thì hiện `<p class="muted" role="status">Không tải được thông tin sản phẩm, thử lại sau.</p>`; mỗi dòng hiện 8 ký tự đầu của `productId` và số lượng; cột giá và tổng là `—`; nút "Thanh toán" vẫn bật.
  - Keycloak: client `marketplace-cart` và user `service-account-marketplace-cart` với `realmRoles: ["service"]`, theo Global Constraints.

- [ ] **Step 4: Chạy test của gateway và web.**
  Run: `./mvnw -B -pl gateway,web -am verify`
  Expected: BUILD SUCCESS.

- [ ] **Step 5: Commit.**

  ```bash
  git add gateway web keycloak
  git commit -m "feat: gateway routes the cart to the cart service; cart page without catalog details; marketplace-cart client"
  ```

### Task 6: Compose, smoke và K6 trên stack thật

**Files:**
- Create: `redis/users.acl`
- Modify: `compose.yaml`, `scripts/smoke.sh`, `scripts/k6-duplicate-replay.sh`

- [ ] **Step 1: Compose.**
  - Service `redis`:
    - image ghim theo Global Constraints;
    - `command` theo Global Constraints;
    - mount `./redis/users.acl:/usr/local/etc/redis/users.acl:ro` và volume `redisdata:/data`;
    - healthcheck `["CMD", "redis-cli", "--user", "healthcheck", "--pass", "x", "--no-auth-warning", "ping"]`;
    - `mem_limit: 256m`, cổng `6379:6379`.
  - Service `cart` (`MODULE: cart-service`):
    - `depends_on`: redis, kafka, keycloak (healthy);
    - env: `REDIS_HOST: redis`, `REDIS_PASSWORD: ${REDIS_CART_PASSWORD:-cart-dev-secret}`, `CATALOG_URL: http://monolith:8090`, `KAFKA_BOOTSTRAP_SERVERS: kafka:9092`, `KEYCLOAK_JWKS`, `KEYCLOAK_TOKEN_URI` như inventory;
    - `mem_limit: 320m`, cổng `8088:8088`.
  - `gateway` và `order` thêm `CART_URL: http://cart:8088`.
  - `monolith` bỏ `KAFKA_BOOTSTRAP_SERVERS` và `depends_on: kafka`.
  - Thêm volume `redisdata`.

- [ ] **Step 2: `smoke.sh`.**
  - Thêm tham số thứ 12 `[cart_url]` (mặc định `http://localhost:8088`) và `wait_healthy "$CART_URL"`.
  - Kiểm tra `403` của `/internal/carts/x` với token người mua gọi thẳng `$CART_URL`, không còn qua `$MONOLITH_URL`. Dòng `request 404 GET /internal/carts/x` qua gateway giữ nguyên.
  - Đoạn chống trùng có kết quả cố định, đặt **ở cuối** `smoke.sh`, trước khi in `SMOKE OK`. Đặt ở cuối để các dòng của checkout đầu đã bị xoá khỏi giỏ: gọi `wait_cart_empty_of` cho `product_a` và `product_b` trước. Nếu không, checkout trong đoạn này có thể gom lại các dòng cũ và làm sai tồn kho mà các bước trước kiểm tra.
    - Tạo một sản phẩm mới ở shop A (tồn kho 5) riêng cho đoạn này, thêm vào giỏ.
    - Checkout với `curl -H "Idempotency-Key: smoke-$(date +%s%N)"`, rồi gửi lại đúng request đó.
    - Kiểm tra cùng `checkoutId` và lần hai có header `Idempotent-Replayed: true` (`curl -D` ra file header).
    - Đơn này được để nguyên: nó hết hạn sau 15 phút và trả hàng, không ảnh hưởng bước nào khác.

- [ ] **Step 3: `k6-duplicate-replay.sh`.**
  - `GROUP_TOPICS`: `[cart-service]="order-events"` thay cho `[monolith]`.
  - Danh sách `stop`/`start`/`restore` đổi `monolith` thành `cart`; `wait_healthy` thêm `CART_URL` (mặc định `http://localhost:8088`).
  - **Trước snapshot đầu tiên**, cho `buyer1` bỏ lại `PRODUCT_OK` số lượng 1 vào giỏ. Mọi `OrderPlaced` cũ của sản phẩm này mang phiên bản giỏ cũ hơn, nên khi đọc lại không được xoá dòng này.
  - Snapshot thêm khối `# cart of buyer1` = `GET /api/cart` lấy `[.items[] | {productId, quantity}]`.
  - Comment đầu file cập nhật danh sách service.

- [ ] **Step 4: Chạy trên stack thật.**
  Run: `docker compose down -v && docker compose up -d --build && bash scripts/seed-demo.sh && bash scripts/smoke.sh && bash scripts/k6-duplicate-replay.sh && bash scripts/demo-outage-recovery.sh`
  Expected: in `SMOKE OK`, `K6 OK` (snapshot y hệt, kể cả giỏ của buyer1), `DEMO OK`. `demo-outage-recovery.sh` không phải sửa: khi tắt monolith, checkout vẫn trả `503` (tra sản phẩm); khi tắt Order, giỏ vẫn dùng được.

- [ ] **Step 5: Commit.**

  ```bash
  git add redis compose.yaml scripts/smoke.sh scripts/k6-duplicate-replay.sh
  git commit -m "build: Redis and the cart service in compose; smoke checks a replayed checkout; K6 replays the cart service"
  ```

### Task 7: Load test K3, baseline và tài liệu

**Files:**
- Create: `scripts/k3-duplicate-checkout.sh`, `scripts/k6/k3-duplicate-checkout.js`, `docs/adr/0007-what-counts-as-a-duplicate-checkout.md`, `docs/journal/phase-5-concurrency-and-load.md`
- Modify: `scripts/k6/run-baseline.sh`, `README.md`, `docs/superpowers/specs/2026-12-08-marketplace-microservices-design.md` (mục 9)

- [ ] **Step 1: `k3-duplicate-checkout.js`** (k6 2.4.0, theo khuôn của `checkout-baseline.js`).
  - Scenario `per-vu-iterations`: `VUS = 15` (người mua `buyer01`…`buyer15`), `ITERATIONS = 20` mỗi người. Tổng 300 vòng.
  - Mỗi vòng:
    1. `PUT /api/cart/items/${PRODUCT_ID}` số lượng 1;
    2. `http.batch` 5 `POST /api/checkout` cùng lúc (tag `name: checkout`): hai request cùng header `Idempotency-Key: k3-${__VU}-${__ITER}-${Date.now()}`, ba request không có header (giả "nhiều tab");
    3. chờ giỏ rỗng như baseline (tối đa 5 s, không đo).
  - Mỗi request chỉ được trả `200` hoặc `422`. Mọi `200` trong một vòng phải cùng `checkoutId`. Đúng **một** `200` không có header `Idempotent-Replayed`.
  - Metric:
    - `Counter`: `checkouts_created`, `checkouts_replayed`, `checkouts_empty_cart`;
    - `Rate`: `one_checkout_per_round`, threshold `rate==1`;
    - `http_req_duration{name:checkout}` với `summaryTrendStats: ['avg','med','p(95)','p(99)','max']`.
  - Có tối đa 5 request mỗi người mỗi vòng, nằm trong mặc định rate limit của 5b.

- [ ] **Step 2: `k3-duplicate-checkout.sh`.**
  1. Lấy token `seller1`, tạo shop và một sản phẩm giá 10.00, tồn kho 1.000.000 (theo `setup()` của baseline).
  2. Ghi lại `started_at` bằng `date -u +%FT%TZ`.
  3. Chạy k6 trong Docker như `run-baseline.sh`, `--summary-export=/results/k3-duplicate-checkout-phase-5a.json`, truyền `PRODUCT_ID`.
  4. Kiểm tra trong database `orders`. Với `subs` = `sub` của `buyer01`…`buyer15` và `rounds` = số vòng đã chạy (`iterations` trong file kết quả):
     - `SELECT count(*), count(DISTINCT checkout_id) FROM orders WHERE buyer_id IN (subs) AND created_at >= started_at` phải ra đúng `rounds rounds`;
     - số dòng `checkouts` của các `buyer_id` đó từ `started_at` cũng phải bằng `rounds`.
  5. In `K3 OK` kèm `rounds`, `checkouts_created`, `checkouts_replayed`, `checkouts_empty_cart`, p50/p95/p99 của checkout. Sai bất kỳ điều kiện nào thì in `K3 FAILED: …` và thoát mã khác 0.

- [ ] **Step 3: Chạy K3 và baseline.**
  - `run-baseline.sh` nhận biến `RESULT` (mặc định `checkout-baseline-phase-5a`) làm tên file kết quả, để không ghi đè kết quả của giai đoạn 4.

  Run: `bash scripts/k3-duplicate-checkout.sh && bash scripts/k6/run-baseline.sh`
  Expected: `K3 OK`; baseline kết thúc không vi phạm threshold. Ghi p50/p95/p99 của cả hai lần chạy.

- [ ] **Step 4: ADR-007**, theo dạng ADR-003 đến ADR-005 (bối cảnh, quyết định, hệ quả, đối chiếu production):
  - hai định nghĩa "trùng" (gửi lại cùng request, checkout lại cùng giỏ); vì sao chọn phiên bản giỏ (spec 4.5);
  - thứ tự tra cứu ở 7.2; vì sao không có "cùng khoá khác nội dung → 422";
  - phiên bản giỏ không lùi khi Redis mất dữ liệu (Global Constraints);
  - giới hạn: sửa giỏ trong khoảng trễ của outbox rồi checkout lại thì dòng cũ bị đặt lần nữa;
  - đối chiếu: `Idempotency-Key` theo cách của các API thanh toán.

- [ ] **Step 5: Journal giai đoạn 5** (file mới, phần "5a — Redis, Cart và chống checkout trùng"):
  - đã xây;
  - quyết định trong lúc làm (kể cả các quyết định của người lập kế hoạch trong plan này);
  - số liệu K3 và baseline so với giai đoạn 4 (p50 13,3 ms, p95 25,0 ms, p99 51,1 ms);
  - nợ đã trả: "dòng mới thêm lại bị xoá", K3 checkout trùng;
  - giới hạn đã biết của 5a.

- [ ] **Step 6: README và mục 9 của thiết kế tổng.**
  - README:
    - bảng cổng thêm 8088 (cart-service), 6379 (Redis);
    - sơ đồ container thêm Redis và cart-service;
    - cách chạy K3;
    - ghi chú `docker compose down -v` khi lên 5a (user Redis, client `marketplace-cart`);
    - mục "Tiến hoá" thêm mốc 5a.
  - Mục 9:
    - giai đoạn 5 "🟡 Đang làm (5a xong)";
    - bảng "Tiêu chí hoàn thành mốc 5a" theo 5 tiêu chí ở mục 8 của spec giai đoạn 5;
    - K3 thành **Đạt** (dẫn test và `k3-duplicate-checkout.sh`);
    - mục "Còn nợ": chuyển hai khoản đã trả sang "Đã trả ở mốc 5a".

- [ ] **Step 7: Kiểm tra toàn bộ.**
  Run: `./mvnw -B verify`
  Expected: BUILD SUCCESS. Sau khi push nhánh, CI (`test`, `compose-smoke`) xanh.

- [ ] **Step 8: Commit.**

  ```bash
  git add scripts docs README.md
  git commit -m "docs: ADR-007, K3 under load, phase 5a in the journal and README"
  ```

- [ ] **Step 9: Push branch và tạo PR.**

  Khi chạy bằng workflow `Execute plan` trên GitHub Actions thì **bỏ qua bước này**: workflow tự push và mở PR (quy tắc 3 trong `.github/plan-runner/prompt.md`). Khi chạy trên máy:

  ```bash
  git push -u origin phase-5a
  gh pr create --base main --head phase-5a --title "Giai đoạn 5a: Redis, Cart và chống checkout trùng" --body-file <file>
  ```

  Body PR viết bằng tiếng Việt, gồm:
  - `## Tóm tắt` (theo từng task);
  - `## Cách kiểm tra` (lệnh test và script đã chạy, kèm kết quả);
  - `## Cần người kiểm tra`;
  - dòng cuối: `🤖 Generated with [Claude Code](https://claude.com/claude-code)`.

  Expected: `gh pr view phase-5a --json state -q .state` in `OPEN`.
