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

