# Giai đoạn 7a — Tách phần đọc đơn thành Order Query Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Mọi truy vấn đơn do `order-query-service` trả lời từ read model của nó, dựng chỉ từ `order-events`, xoá đi dựng lại được; order-service chỉ còn nhận lệnh.

**Architecture:**
- `order-query-service` nghe `order-events`, ghi `orders`, `order_lines`, `order_timeline` trong một transaction bằng `IdempotentConsumer`, và phục vụ ba đường dẫn `GET` cũ với JSON không đổi.
- Gateway chia theo method: `GET` về đơn tới Order Query, `POST` tới Order.
- Web chờ khi đơn vừa tạo chưa có trong read model. Order Query không bao giờ gọi Order.

**Tech Stack:** Java 25, Spring Boot 4.1.3 (webmvc, jdbc, flyway, kafka, security resource server), PostgreSQL 18 (`unaccent`, `pg_trgm`), Spring Cloud Gateway Server Web MVC, Resilience4j, Thymeleaf + HTMX, Testcontainers, WireMock, bash + curl + jq.

**Spec:** `docs/superpowers/specs/2026-12-21-giai-doan-7-cqrs-read-model-design.md`: mục 4, 5, 6 (ba đường dẫn cũ), 7.1–7.3, 7.5, 8, 10 và 11 "7a".

**Ngoài phạm vi, để cho 7b:** field `timeline` trong API, `summary`, tham số `q`/`from`/`to`/`minTotal`/`maxTotal`, index trigram, dashboard lag, các phép đo ở mục 9, ADR-009. Riêng `order_timeline`, `paid_at` và `search_text` được **ghi** ngay từ 7a, để 7b không phải dựng lại dữ liệu.

## Global Constraints

- JSON và phân quyền của `GET /api/orders`, `GET /api/orders/{id}`, `GET /api/seller/shops/{shopId}/orders` không đổi; phản hồi của các `POST` không đổi.
- Order Query không gọi service nào, không có `outbox`, không có client Keycloak, và không đọc database `orders`. Script thì được đọc.
- Message chỉ được thêm field; consumer phải đọc được event cũ thiếu `cartVersion`, `flashSaleId`, `trackingCode`.
- Truy cập dữ liệu bằng `JdbcClient`, không JPA. Không có module DTO dùng chung (ADR-002).
- Không sửa migration đã commit, kể cả comment.
- Code, comment, commit bằng tiếng Anh; tài liệu và giao diện web bằng tiếng Việt. Class package-private trừ khi package khác cần.
- **Không chạy `docker compose down -v` trên project mặc định**: máy có thể đang giữ dữ liệu cục bộ. Mọi kiểm tra trên stack trong plan này chạy với `export COMPOSE_PROJECT_NAME=mp7a`, và chỉ xoá volume của project đó.

| Thứ | Giá trị |
|---|---|
| Module, artifactId, `spring.application.name`, consumer group | `order-query-service` |
| Package, class chính | `com.marketplace.orderquery`, `OrderQueryApplication` |
| Cổng | `8090` |
| Service trong Compose | `order-query`, `mem_limit: 384m` |
| Database, user | `order_query`, `order_query` |
| Mật khẩu database | `ORDER_QUERY_DB_PASSWORD`, mặc định `order_query` |
| Ở gateway | `ORDER_QUERY_URL` (mặc định `http://localhost:8090`), `GATEWAY_ORDER_QUERY_TIMEOUT` (mặc định `2s`), breaker `order-query` |

## Review Focus

- **Nâng cấp trên volume cũ.** Database mới không tự xuất hiện. Kỳ vọng: README có lệnh tạo riêng database, dữ liệu cũ còn nguyên và lịch sử đơn tự hiện ra từ Kafka. Kiểm tra ở Task 6, Step 7.
- **Kafka chết lúc người mua đặt hàng.** Checkout vẫn `200` nhưng đơn chưa thể có trong read model. Kỳ vọng: trang chờ dừng sau 10 lần, không tải lại mãi. Test `placedOrder_stillMissingAfterTenTries_shows404` (Task 4) và phần 1 của `demo-outage-recovery.sh` (Task 6).
- **Tên sản phẩm gõ bằng tổ hợp dấu rời (Unicode NFD, thường gặp từ macOS).** Kỳ vọng: `search_text` giống hệt bản NFC. Test `searchText_isTheSameForComposedAndDecomposedNames` (Task 1).
- **Dựng lại trong lúc vẫn có đơn mới hoặc đơn hết hạn.** Kỳ vọng: script không báo sai lệch giả. Script chỉ so các đơn không đổi trong lúc chạy (Task 6, Step 5).
- **Message `order-events` hỏng.** Kỳ vọng: nó vào dead-letter topic và các đơn khác vẫn được cập nhật. Test `eventWithoutRequiredField_goesToDlt_andLaterEventsAreApplied` (Task 1).

## Cấu trúc file

```
order-query-service/
  pom.xml
  src/main/java/com/marketplace/orderquery/
    OrderQueryApplication.java   quét com.marketplace.orderquery và com.marketplace.common
    MessagingConfig.java         ConsumerConfiguration, Topics.consumed(ORDER_EVENTS)
    OrderEvent.java              record đọc payload, tự kiểm tra field bắt buộc
    OrderEventListener.java      lọc loại message, gọi projection trong IdempotentConsumer
    OrderProjection.java         mọi câu SQL ghi
    OrderViews.java              mọi câu SQL đọc
    OrderDtos.java, OrderStatus.java, OrderController.java
    SecurityConfig.java, OpenApiConfig.java
  src/main/resources/application.yml, db/migration/V1__create_read_model.sql
  src/test/java/com/marketplace/orderquery/
    TestcontainersConfiguration, TestUsers, OrderEvents (gửi event), OrderProjectionTests, OrderApiTests
gateway/        Routes, FallbackController, application.yml, test
web/            OrderPageController, FlashSalePageController, order-pending.html, checkout-result.html, test
order-service/  bỏ phần đọc; V8__drop_read_indexes.sql
scripts/        lib.sh, smoke.sh, demo-outage-recovery.sh, k6-duplicate-replay.sh, trace-order.sh, k1, k2, k4,
                demo-payment-timeout.sh, rebuild-order-query.sh (mới)
pom.xml, Dockerfile, compose.yaml, .env.example, postgres/init/01-databases.sh
README.md, CLAUDE.md, docs/
```

Từ Task 3 đến hết Task 5, gateway trỏ tới một service chưa có trong Compose; kiểm tra bằng Maven. Stack chạy lại ở Task 6.

---

### Task 1: `order-query-service` dựng read model từ `order-events`

**Files:**
- Create: `order-query-service/` gồm `pom.xml`, `application.yml`, `V1__create_read_model.sql`, `OrderQueryApplication`, `MessagingConfig`, `SecurityConfig`, `OrderEvent`, `OrderEventListener`, `OrderProjection`; test `TestcontainersConfiguration`, `OrderEvents`, `OrderProjectionTests`
- Modify: `pom.xml` (module, sau `order-service`), `Dockerfile` (comment `MODULE`, dòng `COPY order-query-service/pom.xml order-query-service/`, `EXPOSE … 8090`)

**Interfaces:**
- Produces:
  - Bảng `orders`, `order_lines`, `order_timeline`, `processed_messages` như Step 1.
  - `void OrderProjection.apply(String eventType, OrderEvent event)`, gọi trong transaction đang mở.
  - Test helper `record OrderEvents(KafkaTemplate<String, String> kafka)` với `UUID send(String type, String payload)`, `void send(UUID messageId, String type, String payload)` và `static String payload(UUID orderId, String status, long version, Map<String, Object> overrides)`. `payload` sinh đủ mọi field của `order-service/…/OrderSnapshot.java`; mặc định `buyerId` `b1`, `sellerId` `s1`, `shopName` `Shop`, `total` `20.00`, một dòng `Áo dài` giá `10.00` × 2, `createdAt` `2026-12-01T03:00:00Z`, `updatedAt` bằng `createdAt` cộng `version` phút; `overrides` mang giá trị `null` thì xoá field đó khỏi JSON.

- [ ] **Step 1: Tạo module.** `pom.xml` theo `shipping-service/pom.xml`, khác ở chỗ:
  - thay `spring-boot-starter-data-jpa` bằng `spring-boot-starter-jdbc` và `spring-boot-data-commons` (cái sau mang cấu hình `Pageable`, thứ mà starter JDBC không kéo theo); `…-data-jpa-test` thành `…-jdbc-test`;
  - thêm `spring-boot-starter-security-oauth2-resource-server`, `springdoc-openapi-starter-webmvc-api` và `spring-boot-starter-security-test` (scope test), khai báo như trong `order-service/pom.xml`.

  `application.yml` theo `shipping-service`: cổng, tên, datasource và group theo bảng giá trị; bỏ khối `producer`, `task.scheduling`, `jpa` và `marketplace`; thêm `spring.security.oauth2.resourceserver.jwt` và `spring.data.web.pageable.max-page-size: 100` như `order-service`.

  `SecurityConfig` và `MessagingConfig` theo `shipping-service` (health mở, còn lại `denyAll`); `MessagingConfig` chỉ import `ConsumerConfiguration` và chỉ có bean `consumedTopics`.

  `V1__create_read_model.sql`:

  ```sql
  -- Trusted extensions: the database owner may create them. pg_trgm is for the seller search.
  CREATE EXTENSION IF NOT EXISTS unaccent;
  CREATE EXTENSION IF NOT EXISTS pg_trgm;

  -- Everything here is a copy built from order-events: it can be truncated and replayed at any time.
  CREATE TABLE orders (
      order_id         UUID          PRIMARY KEY,
      checkout_id      UUID,
      flash_sale_id    UUID,
      buyer_id         VARCHAR(64)   NOT NULL,
      shop_id          UUID          NOT NULL,
      shop_name        VARCHAR(100),
      seller_id        VARCHAR(64)   NOT NULL,
      status           VARCHAR(32)   NOT NULL,   -- as sent: a status this service does not know is kept
      cancel_reason    VARCHAR(32),
      total            NUMERIC(19,2) NOT NULL,
      payment_deadline TIMESTAMPTZ,
      payment_failure  VARCHAR(64),
      tracking_code    VARCHAR(64),
      created_at       TIMESTAMPTZ   NOT NULL,
      updated_at       TIMESTAMPTZ   NOT NULL,
      version          BIGINT        NOT NULL,
      paid_at          TIMESTAMPTZ,              -- when OrderPaid happened; never cleared
      search_text      TEXT          NOT NULL    -- product names, one per line, lower case, no accents
  );
  CREATE INDEX idx_orders_buyer ON orders (buyer_id, created_at DESC, order_id);
  CREATE INDEX idx_orders_seller_shop ON orders (seller_id, shop_id, created_at DESC, order_id);

  CREATE TABLE order_lines (
      order_id     UUID          NOT NULL REFERENCES orders (order_id) ON DELETE CASCADE,
      position     INT           NOT NULL,
      product_id   UUID          NOT NULL,
      product_name VARCHAR(200)  NOT NULL,
      unit_price   NUMERIC(14,2) NOT NULL,
      quantity     INT           NOT NULL,
      PRIMARY KEY (order_id, position)
  );

  CREATE TABLE order_timeline (
      order_id        UUID        NOT NULL REFERENCES orders (order_id) ON DELETE CASCADE,
      version         BIGINT      NOT NULL,
      event_type      VARCHAR(64) NOT NULL,
      status          VARCHAR(32) NOT NULL,
      cancel_reason   VARCHAR(32),
      payment_failure VARCHAR(64),
      tracking_code   VARCHAR(64),
      occurred_at     TIMESTAMPTZ NOT NULL,
      PRIMARY KEY (order_id, version)
  );

  CREATE TABLE processed_messages (
      message_id   UUID        PRIMARY KEY,
      processed_at TIMESTAMPTZ NOT NULL DEFAULT now()
  );
  ```

- [ ] **Step 2: Viết `OrderEvents` và `OrderProjectionTests` (chưa đạt).** `@SpringBootTest(properties = "marketplace.kafka.retry-interval=100ms")`, `TestcontainersConfiguration` chép từ `shipping-service`; order id ngẫu nhiên cho mỗi test; chờ bằng Awaitility trên `processed_messages`. `row`, `timeline`, `lineRows` là helper đọc bảng bằng `JdbcTemplate`.

  | Test | Gửi | Khẳng định |
  |---|---|---|
  | `orderPlaced_createsOrderLinesAndTimeline` | `OrderPlaced` v0 `PENDING` | mọi cột bằng payload; `search_text` = `ao dai`; 1 dòng hàng `position` 0; timeline `[(0, OrderPlaced, PENDING)]`; `paid_at` null |
  | `sameMessageTwice_changesNothing` | một message id hai lần, rồi một đơn đánh dấu | 1 dòng đơn, 1 dòng hàng, 1 dòng timeline |
  | `sameEventUnderANewMessageId_changesNothing` | cùng payload, hai id | như trên |
  | `eventsOutOfOrder_endInTheNewestState_withAFullTimeline` | v3 `OrderPaid`/`PAID`, v0, v2 `OrderPaymentStarted`/`PAYING`, v1 `OrderReserved`/`RESERVED` | `status` `PAID`, `version` 3; timeline có version `0,1,2,3` |
  | `orderPaidAfterSellerConfirmed_stillSetsPaidAt` | v4 `OrderSellerConfirmed`, rồi v3 `OrderPaid` | `status` `SELLER_CONFIRMED`; `paid_at` = `updatedAt` của v3 |
  | `laterEvents_keepPaidAt` | v3 `OrderPaid`, v4 `OrderSellerConfirmed`, v5 `OrderShipped` | `paid_at` = `updatedAt` của v3 |
  | `oldEventWithoutNewerFields_isApplied` | `cartVersion`, `flashSaleId`, `trackingCode` vắng mặt | có dòng đơn, `flash_sale_id` null |
  | `unknownStatus_isKept` | `status` `RETURNED` với loại `OrderDelivered` | `status` `RETURNED` |
  | `unknownEventType_isIgnored` | loại `OrderArchived`, rồi một đơn đánh dấu | không có dòng nào cho đơn |
  | `eventWithoutRequiredField_goesToDlt_andLaterEventsAreApplied` | v0 thiếu `buyerId`, rồi v1 đầy đủ của **cùng đơn** (cùng partition, nằm sau message hỏng) | v0 ở `order-events-dlt`; đơn có trong bảng với `version` 1 |
  | `replayAfterTruncate_rebuildsTheSameRows` | chuỗi 4 event; đọc ba bảng; `TRUNCATE` cả bốn bảng; gửi lại đúng các message id cũ | ba bảng y hệt |

  Test chữ có dấu, viết thẳng qua `OrderProjection`:

  ```java
  @Test
  void searchText_isTheSameForComposedAndDecomposedNames() {
      String composed = Normalizer.normalize("Điện thoại CỔ", Normalizer.Form.NFC);
      String decomposed = Normalizer.normalize(composed, Normalizer.Form.NFD);

      assertThat(searchTextOf(composed)).isEqualTo("dien thoai co");
      assertThat(searchTextOf(decomposed)).isEqualTo("dien thoai co");
  }
  ```

- [ ] **Step 3: Chạy để thấy fail.**
  Run: `./mvnw -B -pl order-query-service -am test -Dtest=OrderProjectionTests -Dsurefire.failIfNoSpecifiedTests=false`
  Expected: FAIL, chưa có `OrderProjection`.

- [ ] **Step 4: Viết `OrderEvent`, `OrderEventListener`, `OrderProjection`.**
  - `record OrderEvent(@Nullable UUID orderId, …, @Nullable List<Line> lines, @Nullable Instant createdAt, @Nullable Instant updatedAt, @Nullable Long version)` với `record Line(UUID productId, String productName, BigDecimal unitPrice, int quantity)`, chỉ gồm field có cột trong bảng. `status` và `cancelReason` là `String`. `void requireComplete(String type, UUID messageId)` ném `InvalidMessageException` khi thiếu `orderId`, `buyerId`, `shopId`, `sellerId`, `status`, `total`, `lines` (null hoặc rỗng), `createdAt`, `updatedAt` hay `version`.
  - `OrderEventListener.onEvent(ConsumerRecord<String, String>)`, `groupId = "order-query-service"`: chỉ nhận chín loại ở mục 6.2 của thiết kế giai đoạn 4, loại khác `log.warn` rồi bỏ qua; đọc và kiểm tra payload **trước** `IdempotentConsumer.process`, như `SellerConfirmedListener`.
  - `OrderProjection.apply` chạy bốn việc, theo thứ tự này vì khoá ngoại cần dòng đơn trước:

  ```sql
  -- 1. the newest version wins; an older event leaves the row alone
  INSERT INTO orders (…, search_text)
  VALUES (…, lower(unaccent(normalize(:names, NFC))))
  ON CONFLICT (order_id) DO UPDATE SET status = excluded.status, cancel_reason = excluded.cancel_reason,
      payment_deadline = excluded.payment_deadline, payment_failure = excluded.payment_failure,
      tracking_code = excluded.tracking_code, updated_at = excluded.updated_at, version = excluded.version
  WHERE orders.version < excluded.version;
  -- 2. lines never change after checkout
  INSERT INTO order_lines … ON CONFLICT (order_id, position) DO NOTHING;
  -- 3. every event is history, even one older than the row
  INSERT INTO order_timeline … ON CONFLICT (order_id, version) DO NOTHING;
  -- 4. only for OrderPaid
  UPDATE orders SET paid_at = :updatedAt WHERE order_id = :orderId AND paid_at IS NULL;
  ```

  `:names` là tên các sản phẩm nối bằng `\n`. Driver PostgreSQL không nhận `Instant` làm tham số: truyền `OffsetDateTime` ở UTC.

- [ ] **Step 5: Chạy lại test.** Lệnh của Step 3. Expected: PASS.

- [ ] **Step 6: Kiểm tra image không hỏng.** Run: `docker build --build-arg MODULE=order-query-service -t oq-check . && docker image rm oq-check`. Expected: build xong.

- [ ] **Step 7: Commit.** `feat(order-query): build the order read model from order-events`

---

### Task 2: API đọc của Order Query

**Files:**
- Create: `OrderDtos.java`, `OrderStatus.java`, `OrderViews.java`, `OrderController.java`, `OpenApiConfig.java`; test `TestUsers.java`, `OrderApiTests.java`
- Modify: `order-query-service/…/SecurityConfig.java`

**Interfaces:**
- Consumes: bảng và `OrderProjection.apply` của Task 1 (test nạp dữ liệu bằng `apply` trong `TransactionTemplate`, không cần Kafka).
- Produces:
  - `PageResponse<OrderSummary> OrderViews.forBuyer(String buyerId, Pageable page)`
  - `Optional<OrderResponse> OrderViews.oneForBuyer(UUID orderId, String buyerId)`
  - `PageResponse<OrderResponse> OrderViews.forSeller(UUID shopId, @Nullable OrderStatus status, String sellerId, Pageable page)`
  - `OrderSummary`, `OrderResponse`, `LineResponse` cùng field, cùng thứ tự như `order-service/…/OrderDtos.java`; `status` và `cancelReason` là `String`.
  - `OrderStatus`: tám giá trị như order-service, chỉ dùng để kiểm tra tham số `status`.

- [ ] **Step 1: Viết `OrderApiTests` (chưa đạt).** `@AutoConfigureMockMvc`, `TestUsers` chép từ order-service, xoá bảng ở `@BeforeEach`. Chuyển nguyên phần khẳng định của `list_returnsOnlyMyOrdersNewestFirst`, `get_someoneElsesOrder_returns404`, `get_includesShopNameDeadlineAndFailure` (order-service `OrderApiTests`) và `sellerList_filtersBySellerSnapshotAndStatus`, `sellerList_ofSomeoneElsesShop_returnsEmptyPage` (`SellerOrderApiTests`). Thêm:

  | Test | Khẳng định |
  |---|---|
  | `get_unknownOrder_returns404` | `404`, `application/problem+json`, `$.detail` = `Order <id> not found` |
  | `detail_hasExactlyTheFieldsOfTheOldApi` | tập khoá của `$` = `id, checkoutId, flashSaleId, shopId, shopName, status, cancelReason, total, paymentDeadline, paymentFailure, trackingCode, createdAt, updatedAt, lines`; của `$.lines[0]` = `productId, productName, unitPrice, quantity, lineTotal` |
  | `summary_hasExactlyTheFieldsOfTheOldApi` | tập khoá của `$.content[0]` = các khoá trên, trừ `updatedAt` và `lines` |
  | `lines_keepTheirOrder` | đơn ba dòng trả về đúng thứ tự trong event |
  | `list_sameCreatedAt_pagesDoNotOverlap` | 5 đơn cùng `createdAt`, `size=2`: ba trang gộp lại đủ 5 id khác nhau |
  | `list_sizeAboveLimit_isCappedAt100` | `size=1000` cho `$.size` = 100 |
  | `list_ignoresTheSortParameter` | `sort=total,asc` vẫn mới nhất trước, `200` |
  | `sellerList_unknownStatus_returns400` | `status=NOPE` cho `400` dạng ProblemDetail |
  | `roles_areEnforced` | không token `401`; người bán gọi `/api/orders` `403`; người mua gọi đường dẫn người bán `403`; `POST /api/orders/{id}/pay` với người mua `403` |

- [ ] **Step 2: Chạy để thấy fail.**
  Run: `./mvnw -B -pl order-query-service -am test -Dtest=OrderApiTests -Dsurefire.failIfNoSpecifiedTests=false`
  Expected: FAIL.

- [ ] **Step 3: Viết code.**
  - `OrderViews`: sắp xếp `created_at DESC, order_id`; `count(*)` riêng cho tổng. Danh sách của người bán đọc dòng hàng của cả trang bằng **một** câu `WHERE order_id IN (:ids)`, không đọc từng đơn.
  - `OrderController`: ba `@GetMapping`, chữ ký như controller cũ; đơn không thấy thì ném `NotFoundException("Order", id)`.
  - `SecurityConfig`: `GET /v3/api-docs/**` mở; `GET /api/orders/**` vai trò `BUYER`; `GET /api/seller/**` vai trò `SELLER`; cuối là `denyAll()`; phần resource server, `ProblemDetailAuthHandlers` và `JwtAuthenticationConverter` như order-service.
  - `OpenApiConfig`: tiêu đề `Order query service`, version `phase-7`.

- [ ] **Step 4: Chạy test cả module.** Run: `./mvnw -B -pl order-query-service -am test`. Expected: PASS.

- [ ] **Step 5: Commit.** `feat(order-query): serve the order reads`

---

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

### Task 4: Web chờ đơn vừa đặt

**Files:**
- Create: `web/src/main/resources/templates/buyer/order-pending.html`
- Modify: `OrderPageController.java`, `FlashSalePageController.java`, `templates/buyer/checkout-result.html`
- Test: `OrderPageTests`, `FlashSalePageTests`, `CartPageTests`

**Interfaces:**
- Produces: `/orders/{id}?placed=N`, `N` là số lần đã thử, bắt đầu từ 1.

- [ ] **Step 1: Viết test (chưa đạt).** API trả `404` trong ba test đầu.

  ```java
  @Test
  void placedOrder_notInTheReadModelYet_showsWaitingPageThatReloads() {
      // GET /orders/{id}?placed=1
      assertThat(result).hasStatusOk();
      assertThat(result).hasHeader("Refresh", "1; url=/orders/" + ORDER + "?placed=2");
      assertThat(result).bodyText().contains("Đang ghi nhận đơn");
  }

  @Test
  void placedOrder_stillMissingAfterTenTries_shows404() {
      // GET /orders/{id}?placed=10
      assertThat(result).hasStatus(HttpStatus.NOT_FOUND);
      assertThat(result).doesNotContainHeader("Refresh");
  }

  @Test
  void statusPoll_orderNotInTheReadModelYet_changesNothing() {
      // GET /orders/{id}/status, HX-Request: true
      assertThat(result).hasStatus(HttpStatus.NO_CONTENT);
      assertThat(result).doesNotContainHeader("HX-Retarget");
  }
  ```

  Thêm `placedOrder_found_showsTheOrderPage` (API `200`, `?placed=3`: trang đơn, không có header `Refresh`) và `placedOrder_apiDown_isNotTreatedAsWaiting` (API `503`, `?placed=1`: `503`, không có `Refresh`). `orderPage_ofAnotherBuyer_shows404` giữ nguyên. `FlashSalePageTests`: redirect thành `/orders/<id>?placed=1`. `CartPageTests`: link "Xem đơn" chứa `/orders/<id>?placed=1`.

- [ ] **Step 2: Chạy để thấy fail.** Run: `./mvnw -B -pl web test`. Expected: FAIL ở các test mới.

- [ ] **Step 3: Viết code.**
  - `order(UUID id, @Nullable Integer placed, Model model, HttpServletResponse response)`: chỉ bắt `ApiException` có `status() == 404`, và chỉ khi `placed` từ 1 đến 9; trường hợp khác ném lại.
  - `order-pending.html`: `layout`, tiêu đề `Đang ghi nhận đơn…`, dòng `Đơn đã được đặt. Trang sẽ tự hiện chi tiết sau giây lát.`, link tới `/orders`.
  - `status`: `404` thì đặt mã `204` và trả view `fragments/alert :: empty`. Không trả `null`: Spring sẽ đoán tên view từ URL. HTMX không thay nội dung khi nhận `204`, nên phần tử cũ tiếp tục hỏi mỗi 3 giây.

- [ ] **Step 4: Chạy lại.** Expected: PASS.

- [ ] **Step 5: Commit.** `feat(web): wait for an order the read model has not seen yet`

---

### Task 5: Bỏ phần đọc khỏi order-service

**Files:**
- Create: `order-service/src/main/resources/db/migration/V8__drop_read_indexes.sql`
- Modify: `OrderController`, `OrderService`, `OrderRepository`, `OrderDtos`, `SecurityConfig`; test `OrderApiTests`, `SellerOrderApiTests`, `FlashSaleOrderTests`, `ShippingSagaTests`

**Interfaces:**
- Produces: order-service không còn endpoint `GET` nào dưới `/api`.

- [ ] **Step 1: Viết test (chưa đạt).** Trong `OrderApiTests`:

  ```java
  @Test
  void orderReads_areNotServedHere() {
      var orderId = orders.insert("b1", shopId, "s1", OrderStatus.PAID);

      assertThat(mvc.get().uri("/api/orders").with(buyer("b1"))).hasStatus(HttpStatus.FORBIDDEN);
      assertThat(mvc.get().uri("/api/orders/{id}", orderId).with(buyer("b1"))).hasStatus(HttpStatus.FORBIDDEN);
      assertThat(mvc.get().uri("/api/seller/shops/{id}/orders", shopId).with(seller("s1")))
              .hasStatus(HttpStatus.FORBIDDEN);
  }
  ```

- [ ] **Step 2: Chạy để thấy fail.**
  Run: `./mvnw -B -pl order-service -am test -Dtest=OrderApiTests -Dsurefire.failIfNoSpecifiedTests=false`
  Expected: FAIL, nhận `200`.

- [ ] **Step 3: Xoá phần đọc.**
  - Ba `@GetMapping`, `listForBuyer`, `getForBuyer`, `listForSeller`, `newestFirst`, `NEWEST_FIRST`, ba method `Page<Order>` của repository, record `OrderSummary`, hai rule `GET /api/orders/**` và `GET /api/seller/**`, khối `spring.data.web.pageable`.
  - Xoá các test đọc đã chuyển ở Task 2. `flashSaleOrder_showsItsSaleInTheBuyersList` đổi thành `flashSaleOrder_announcesItsSale`: `$.flashSaleId` trong event `OrderPlaced` ở outbox bằng `saleId`. `getOrder_showsTrackingCode` đổi thành `shipmentDispatched_announcesTheTrackingCode`: `$.trackingCode` trong `OrderShipped` ở outbox bằng `CODE` (bỏ nếu test khác đã khẳng định đúng điều này).
  - Migration:

  ```sql
  -- The order lists are served by order-query-service; nothing here reads by buyer or by shop any more.
  DROP INDEX idx_orders_buyer;
  DROP INDEX idx_orders_seller_shop;
  ```

- [ ] **Step 4: Chạy toàn bộ.** Run: `./mvnw -B verify`. Expected: `BUILD SUCCESS` ở mọi module.

- [ ] **Step 5: Commit.** `refactor(order): drop the order reads, order-query serves them`

---

### Task 6: Stack, script và dựng lại read model

**Files:**
- Create: `scripts/rebuild-order-query.sh`
- Modify: `compose.yaml`, `postgres/init/01-databases.sh`, `.env.example`, `scripts/lib.sh`, `smoke.sh`, `demo-outage-recovery.sh`, `k6-duplicate-replay.sh`, `trace-order.sh`, `k1-payment-retry.sh`, `k2-flash-sale.sh`, `k4-payment-outage.sh`, `demo-payment-timeout.sh`

**Interfaces:**
- Produces, trong `scripts/lib.sh`:
  - `wait_order_routed TOKEN [SECONDS]`: dò bằng `POST /api/orders/00000000-0000-0000-0000-000000000000/cancel` tới khi nhận `404`. Cần token người mua.
  - `wait_order_query_routed TOKEN [SECONDS]`: dò bằng `GET /api/orders` tới khi nhận `200`.
  - `sql DATABASE QUERY`, `total_lag GROUP`, `offsets GROUP`: chuyển từ `k6-duplicate-replay.sh`; xoá bản `sql` giống hệt trong K2. Giữ nguyên bản `sql QUERY` một tham số của K3.

- [ ] **Step 1: Compose.** Service `order-query` theo mẫu `shipping`: `depends_on` postgres và kafka; `SPRING_DATASOURCE_URL`, `ORDER_QUERY_DB_PASSWORD`, `KAFKA_BOOTSTRAP_SERVERS`, và `KEYCLOAK_JWKS` như service `order`; cổng `8090:8090`. Gateway thêm `ORDER_QUERY_URL: http://order-query:8090`, `GATEWAY_ORDER_QUERY_TIMEOUT` và `depends_on`. Thêm `create_database order_query …` vào script init, mật khẩu vào `postgres` và `.env.example`.

- [ ] **Step 2: `lib.sh` và các script gọi nó.** K1, K2, K4 và `demo-payment-timeout.sh` gọi cả hai hàm chờ. Các chỗ đọc trạng thái đúng một lần sau `POST …/pay` (`demo-payment-timeout.sh`, hai chỗ trong K4) đổi thành `wait_status <đơn> PAYING`. `trace-order.sh`: thêm `order-query-service` vào `EXPECTED_SERVICES`.

- [ ] **Step 3: `smoke.sh`.** Tham số thứ 13 `ORDER_QUERY_URL`, chờ khoẻ. Sau khi đơn A tới `DELIVERED`: danh sách của người mua và `GET /api/seller/shops/$shop_a/orders?status=DELIVERED` đều chứa đơn A; người bán khác gọi đường dẫn đó nhận `totalElements == 0`.

- [ ] **Step 4: `demo-outage-recovery.sh`, `k6-duplicate-replay.sh`.**
  - Phần 1 (Kafka chết): `GET` đơn vừa đặt trả `404`, còn `sql orders` cho thấy `PENDING`. Đây là hành vi mới có chủ đích: đơn đã được nhận nhưng chưa ai kể cho read model.
  - Phần 4 (Order chết): danh sách, chi tiết `$paid_order` và danh sách của người bán đều `200`.
  - K6: thêm group `order-query-service` (`order-events`), dừng, khởi động và chờ khoẻ cùng các service khác. Snapshot thêm `orders` (gồm `paid_at`, `search_text`), `order_lines`, `order_timeline` của database `order_query`.

- [ ] **Step 5: `rebuild-order-query.sh`.**
  1. Chờ lag 0. Ghi `(id, version)` của database `orders`, ba bảng read model (mỗi dòng bắt đầu bằng `order_id`), và tổng `LOG-END-OFFSET`.
  2. Dừng `order-query`; `TRUNCATE orders, order_lines, order_timeline, processed_messages`; đưa offset về đầu và khẳng định offset đã commit bằng 0, như K6.
  3. Khởi động, chờ khoẻ, chờ tổng offset đã commit không nhỏ hơn `LOG-END-OFFSET` đã ghi. Điều kiện này đúng cả khi vẫn có traffic. Hạn 600 s.
  4. Chờ lag 0 (tối đa 60 s), ghi lại `(id, status, version)` của `orders` và ba bảng. Chỉ so các đơn có `version` không đổi trong database `orders` giữa hai lần ghi: ba bảng phải y hệt, và `status`, `version` phải bằng database `orders`.
  5. In `REBUILD OK: <message> messages in <s>s (<n>/s), <a> orders compared, <b> changed meanwhile`; sai lệch thì in `diff` và `REBUILD FAILED`, thoát 1. Không có đơn nào để so cũng là `REBUILD FAILED`.
  6. `trap` luôn khởi động lại `order-query`.

- [ ] **Step 6: Chạy trên stack mới.**

  ```bash
  export COMPOSE_PROJECT_NAME=mp7a
  SHIPPING_DISPATCH_DELAY=2s SHIPPING_DELIVERY_DELAY=2s docker compose up -d --build
  bash scripts/smoke.sh                    # SMOKE OK
  bash scripts/rebuild-order-query.sh      # REBUILD OK
  bash scripts/k6-duplicate-replay.sh      # K6 OK
  bash scripts/demo-outage-recovery.sh     # DEMO OK
  ```

  Các cổng phải trống; nếu stack mặc định đang chạy thì `docker compose stop` nó trước (không `-v`).

  Kiểm tra script dựng lại bắt được sai lệch: tạm bỏ `processed_messages` khỏi câu `TRUNCATE`, chạy, phải thấy `REBUILD FAILED`; trả lại như cũ.

- [ ] **Step 7: Kiểm tra nâng cấp không mất dữ liệu.** Trong project `mp7a`: dừng `order-query`, `DROP DATABASE order_query` và `DROP USER order_query` để giả lập volume từ trước giai đoạn 7, đưa offset của group về đầu, rồi chạy lệnh sẽ ghi trong README:

  ```bash
  docker compose exec -T postgres psql -U postgres \
    -c "CREATE USER order_query WITH PASSWORD 'order_query'" -c "CREATE DATABASE order_query OWNER order_query"
  docker compose up -d --build
  ```

  Expected: `GET /api/orders` liệt kê lại các đơn cũ.

- [ ] **Step 8: Commit.** `feat(order-query): run it in the stack, with a rebuild script`

---

### Task 7: Kiểm chứng cuối và tài liệu

**Files:**
- Create: `docs/journal/phase-7-cqrs-read-model.md`, `scripts/k6/results/checkout-baseline-phase-7a-{before,after}.json`
- Modify: `README.md`, `CLAUDE.md`, `docs/guides/{architecture,development,troubleshooting}.md`, mục 9 của thiết kế tổng, thiết kế giai đoạn 7 (mục 4 và trạng thái)

- [ ] **Step 1: Baseline trước và sau, cùng máy, cùng buổi.** "Trước" chạy từ worktree tại `f9a0009` với `COMPOSE_PROJECT_NAME=mp7before`, "sau" từ nhánh này với `mp7after`; hai project có volume riêng, chạy lần lượt. Mỗi bên: `up -d --build`, `seed-demo.sh`, một lần làm nóng bỏ đi, rồi ba lần `run-baseline.sh`; lưu lần có p95 ở giữa. Ghi `nproc`, `free -g` và load trước mỗi lần. Xong thì `down -v` **hai project này** và xoá worktree. Chạy trên runner GitHub Actions thì cả hai bên phải đo trong cùng một job (nếu `f9a0009` chưa có thì `git fetch` nó), và journal ghi rõ số đo từ runner, cần đo lại trên máy local.

- [ ] **Step 2: K1–K4 trên stack `mp7a` dựng lại từ volume mới.** K1, K3, K4: `OK`. K2: đúng 10 đơn `PAID`, không bán vượt; ngưỡng độ trễ của K2 đã trượt từ trước giai đoạn này nên chỉ ghi lại. Kết quả nào kém hơn journal giai đoạn 5, 6 thì tìm nguyên nhân trước khi đi tiếp: K2 giờ hỏi trạng thái ở Order Query.

- [ ] **Step 3: Tài liệu.** Chỉ ghi số đã đo, kèm cấu hình máy.
  - README: dòng trạng thái, bảng cổng (8090), "tám database", sơ đồ mermaid, số app, bảng API (hai dòng `GET` của người mua ghi thêm: đơn vừa đặt có thể `404` trong chốc lát), breaker của gateway, lệnh chạy bằng Maven, `rebuild-order-query.sh`, mục "Tiến hoá", ghi chú nâng cấp dùng lệnh ở Task 6 Step 7 (không cần `down -v`).
  - `architecture.md`: bảng dữ liệu, bảng Kafka (`order-events` thêm `order-query`), mục ngắn về phần đọc và độ trễ, bảng "Service chết thì sao": `order-service` vẫn xem được đơn; `order-query-service` chết thì không xem được đơn nhưng checkout và thanh toán vẫn chạy; `Kafka` chết thì đơn mới chưa xem được.
  - `troubleshooting.md`: "Đơn đã đặt mà xem thì 404", gồm xem lag, xem dead-letter topic, dựng lại.
  - `development.md`: thêm field vào `OrderSnapshot` thì read model chỉ có nó sau khi thêm cột và dựng lại.
  - `CLAUDE.md`, mục "Bất biến": **Read model chỉ dựng từ `order-events`.** `order-query-service` không gọi Order; không quyết định nghiệp vụ nào dựa trên nó.
  - Journal: những gì đã xây, số đo, giới hạn đã biết (đọc gián đoạn khi dựng lại; đơn vừa đặt chưa có trong danh sách; nút "Thanh toán" có thể hiện lại trong chốc lát).
  - Thiết kế giai đoạn 7, mục 4: ghi đính chính rằng nâng cấp không cần `down -v`. Thiết kế tổng: trạng thái và bảng tiêu chí 7a.

- [ ] **Step 4: Đối chiếu tiêu chí 7a (mục 11 của spec).** Ghi kết quả từng tiêu chí 1–4 vào thiết kế tổng. Tiêu chí 4 ("Mua ngay" không dừng ở 404) cần người xem trên trình duyệt; chưa xem thì ghi là chưa.

- [ ] **Step 5: Kiểm tra lần cuối và commit.** Run: `./mvnw -B verify`. Expected: `BUILD SUCCESS`. Commit: `docs: phase 7a, order reads served by order-query`.

- [ ] **Step 6: PR.** Đẩy nhánh `phase-7a` và mở PR vào `main`, tiêu đề `Giai đoạn 7a — Tách phần đọc đơn`. Khi chạy bằng workflow `Execute plan` thì bỏ qua bước này: runner tự làm. CI đang tắt trong lúc chạy plan, nên trước khi merge phải chạy tay `gh workflow run CI --ref phase-7a`.
