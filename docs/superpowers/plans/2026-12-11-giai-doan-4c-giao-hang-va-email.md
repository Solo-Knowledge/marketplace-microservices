# Giai đoạn 4c — Giao hàng, email và hoàn thiện giai đoạn Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Thêm `shipping-service` và `notification-service`. Hai service này nghe `order-events` theo kiểu choreography. Order nhận `shipping-events` và đưa đơn tới `SHIPPING` rồi `DELIVERED`. Email gửi cho người mua và người bán xem được trong Mailpit. Mốc này đóng giai đoạn 4 với ADR-005, README và journal hoàn chỉnh.

**Architecture:**
- **Shipping** tạo vận đơn khi thấy `OrderSellerConfirmed`. Một job mỗi giây chuyển vận đơn sang `IN_TRANSIT` rồi `DELIVERED`, và phát `ShipmentDispatched` / `ShipmentDelivered` qua outbox lên `shipping-events`.
- **Order** đọc `shipping-events`, chuyển trạng thái chỉ theo chiều tiến tới, và phát `OrderShipped` / `OrderDelivered`.
- **Notification** đọc `order-events`, tra email người nhận qua Admin REST API của Keycloak (service account `marketplace-notification`), rồi gửi email dạng văn bản tới Mailpit qua SMTP. Việc chống gửi trùng dùng `processed_messages` của `common`.
- Cả hai service mới dùng outbox và consumer idempotent đã có trong `common`.

**Tech Stack:** Java 25, Spring Boot 4.1.3 (`spring-boot-starter-mail`, `spring-boot-starter-kafka`, `spring-boot-starter-restclient`, `spring-boot-starter-security-oauth2-client`), Spring for Apache Kafka, PostgreSQL 18, Flyway, Testcontainers 2.x (Postgres, Kafka, `GenericContainer` cho Mailpit), WireMock (`wiremock-spring-boot` 4.4.3), Mailpit (image `axllent/mailpit`), Keycloak 26.8.2, Thymeleaf + HTMX, bash + curl + jq.

**Spec:** `docs/superpowers/specs/2026-12-09-giai-doan-4-event-driven-saga-design.md`. Plan này phủ phần "4c" ở mục 8 của spec, cùng các mục 4c dùng:
- 4.6, 4.7;
- 6.1 (`shipping-events`), 6.2 (`ShipmentDispatched`, `ShipmentDelivered`, `OrderShipped`, `OrderDelivered`, field `trackingCode`), 6.5 (hai dòng cuối và quy tắc "chỉ đi tới");
- 7.1 (consumer `shipping-events`), 7.6, 7.7, 7.9 (nhãn giao hàng), 7.10 (client `marketplace-notification`), 7.11;
- 9.1 (K6 cho shipping và notification, `deliveredBeforeDispatched_endsDelivered`), 9.2 (`smoke.sh`, `k6-duplicate-replay.sh`);
- 10 (ADR-005, journal, README, mục 9 thiết kế tổng).

## Global Constraints

**Giữ nguyên từ 4a**
- Mọi Global Constraints của plan 4a vẫn áp dụng (`docs/superpowers/plans/2026-12-09-giai-doan-4a-xuong-song-saga.md`), gồm:
  - outbox và consumer bật bằng `@Import(OutboxConfiguration.class, ConsumerConfiguration.class)`;
  - topic 3 partition, key luôn là `orderId`, header `message-id` và `message-type`;
  - cách phân loại lỗi 3 loại;
  - consumer group mang đúng tên service;
  - không có module DTO dùng chung.
- Không đổi URL `/api/**`. Gateway không có route mới, vì hai service mới không có API nghiệp vụ.

**Service mới**

| App | Module, package | Cổng | Database (user = tên DB, mật khẩu mặc định = tên DB) | `mem_limit` |
|---|---|---|---|---|
| shipping-service | `shipping-service`, `com.marketplace.shipping` | 8086 | `shipping` (`${SHIPPING_DB_PASSWORD:shipping}`) | 320m |
| notification-service | `notification-service`, `com.marketplace.notification` | 8087 | `notification` (`${NOTIFICATION_DB_PASSWORD:notification}`) | 320m |
| mailpit | image `axllent/mailpit`, ghim một tag `v1.x` cụ thể (tag mới nhất trên Docker Hub lúc làm Task 5), cùng tag trong Compose và trong Testcontainers | 8025 (web, API), 1025 (SMTP) | — | 64m |

Hai service chỉ mở `/actuator/health` (như payment-service), mọi đường dẫn khác `denyAll`.

**Topic và message**
- `common` thêm `Topics.SHIPPING_EVENTS = "shipping-events"`.
  - shipping-service: `published(SHIPPING_EVENTS)`, `consumed(ORDER_EVENTS)`.
  - order-service: thêm `SHIPPING_EVENTS` vào `consumed(...)`.
  - notification-service: `consumed(ORDER_EVENTS)`.
- Payload:

  | Loại | Payload |
  |---|---|
  | `ShipmentDispatched` | `{orderId, trackingCode}` |
  | `ShipmentDelivered` | `{orderId, trackingCode}`. Có thêm `trackingCode` so với spec 6.2, để đơn nhận `Delivered` trước `Dispatched` vẫn có mã vận đơn. Ghi vào spec 4.8 ở Task 6 |

- `OrderSnapshot` (payload của mọi `order-events`) thêm field `trackingCode` (nullable). Chỉ thêm field, nên không phá bên đọc cũ.
- Mã vận đơn: `"MP"` + 10 ký tự hex viết hoa đầu tiên của một UUID ngẫu nhiên, ví dụ `MP3F9A0C21BE`.

**Máy trạng thái (spec 6.5, phần 4c)**
- `OrderStatus` thêm `SHIPPING`, `DELIVERED`. Cột `status` là `VARCHAR(20)` nên đủ chỗ.

  | Từ | Khi | Đến | Event |
  |---|---|---|---|
  | `SELLER_CONFIRMED` | `ShipmentDispatched` | `SHIPPING`, ghi `trackingCode` | `OrderShipped` |
  | `SELLER_CONFIRMED`, `SHIPPING` | `ShipmentDelivered` | `DELIVERED`, ghi `trackingCode` nếu chưa có | `OrderDelivered` |

- Event giao hàng cho đơn ở trạng thái khác, kể cả đơn không tồn tại, thì **bỏ qua và log WARN**, không ném exception, nên không thử lại và không vào dead-letter topic.

**Cấu hình**

| Thuộc tính | Biến môi trường | Mặc định |
|---|---|---|
| `marketplace.shipping.dispatch-delay` | `SHIPPING_DISPATCH_DELAY` | 30s |
| `marketplace.shipping.delivery-delay` | `SHIPPING_DELIVERY_DELAY` | 60s |
| `marketplace.shipping.poll-interval` | | 1s |
| `spring.mail.host` / `spring.mail.port` | `MAIL_HOST` / `MAIL_PORT` | `localhost` / `1025` |
| `marketplace.notification.from` | | `Marketplace <no-reply@marketplace.test>` |
| `spring.http.serviceclient.keycloak.base-url` | `KEYCLOAK_URL` | `http://localhost:8180` |
| token endpoint (OAuth2 client `marketplace-notification`) | `KEYCLOAK_TOKEN_URI` | `http://localhost:8180/realms/marketplace/protocol/openid-connect/token` |
| secret client `marketplace-notification` | `NOTIFICATION_CLIENT_SECRET` | `notification-dev-secret` ("local development only") |

**Email (spec 7.7)**
- Văn bản thuần, UTF-8, tiếng Việt.
- `shortId` = 8 ký tự đầu của `orderId`.
- Dòng cuối của mọi email là `Mã đơn: <orderId đầy đủ>`, để script tìm email bằng `orderId`.
- Giờ hiển thị theo `Asia/Ho_Chi_Minh`, dạng `dd/MM/yyyy HH:mm`. Số tiền dạng `#,##0.00`.

  | Event | Gửi cho | Tiêu đề (chép đúng) | Thân thư, ngoài dòng mã đơn |
  |---|---|---|---|
  | `OrderReserved` | người mua | `Đơn {shortId} đang chờ thanh toán` | shop, tổng tiền, `Hạn thanh toán: {deadline}` |
  | `OrderPaymentFailed` | người mua | `Thanh toán đơn {shortId} chưa thành công` | `Lý do: ví không đủ tiền`, nhắc thử lại trước `{deadline}` |
  | `OrderPaid` | người mua | `Đơn {shortId} đã được thanh toán` | shop, tổng tiền |
  | `OrderPaid` | người bán | `Shop {shopName} có đơn mới đã thanh toán` | danh sách dòng hàng: tên × số lượng |
  | `OrderCancelled` | người mua | `Đơn {shortId} đã bị huỷ` | `Lý do: {lý do}`, dùng nhãn như web: Hết hàng / Quá hạn thanh toán / Bạn đã huỷ đơn |
  | `OrderShipped` | người mua | `Đơn {shortId} đang được giao` | `Mã vận đơn: {trackingCode}` |
  | `OrderDelivered` | người mua | `Đơn {shortId} đã giao thành công` | shop |

  Các loại event khác (`OrderPlaced`, `OrderPaymentStarted`, `OrderSellerConfirmed`) bị bỏ qua. `paymentFailure` lạ thì in nguyên mã.
- Phân loại lỗi:
  - SMTP lỗi (`MailException`), Keycloak không trả lời, trả 5xx, 401 hoặc 403: bọc thành `TransientFailureException`, thử lại không giới hạn;
  - Keycloak trả `404`, hoặc user không có email: log WARN, bỏ email đó, message vẫn tính là đã xử lý.
- Thứ tự chống trùng (spec 7.7): `IdempotentConsumer.process` mở transaction, ghi `processed_messages`, gửi email bên trong handler, rồi commit. Gửi lỗi thì rollback. Service chết sau khi gửi mà trước khi commit thì có thể có email trùng; giới hạn này ghi trong ADR-005.

**Phối hợp với 4b**
- Task 1–4 làm được trên `main` chưa có 4b.
- **Task 5 bắt đầu sau khi 4b đã merge vào `main` và `main` đã được merge vào nhánh 4c** (merge, không rebase: runner trên GitHub Actions chỉ push fast-forward), vì `smoke.sh`, `k6-duplicate-replay.sh`, `lib.sh` và `compose.yaml` đều đã bị 4b sửa. Sau 4b, `smoke.sh` dùng người mua `buyer18` và thanh toán bằng ví thật.
- Các file dùng chung khác (`pom.xml`, `Dockerfile`, `postgres/init/01-databases.sh`, README, journal) chỉ có xung đột text khi merge; giữ cả hai phần.

## Review Focus

Các trường hợp spec ngầm đòi hỏi nhưng dễ bị bỏ sót, xếp theo khả năng gặp phải. Mỗi dòng ghi test sẽ chứng minh nó.

- **Event giao hàng đến sai thứ tự hoặc đến muộn.**
  - `Delivered` trước `Dispatched`: đơn thành `DELIVERED`, có mã vận đơn.
  - `Dispatched` đến sau đó: bị bỏ qua, không lùi về `SHIPPING`, không vào dead-letter topic.

  Test `deliveredBeforeDispatched_endsDelivered` (Task 1).
- **Event giao hàng cho đơn không tồn tại, hay đơn đang `PAID` hoặc `CANCELLED`** (ví dụ DB order bị dựng lại). Bỏ qua kèm WARN, không thử lại vô hạn. Test `shipmentEventForUnknownOrWrongStateOrder_isIgnored` (Task 1).
- **`OrderSellerConfirmed` đến hai lần với `message-id` khác nhau, hoặc job chạy trên hai instance.** Chỉ có một vận đơn, chỉ một `ShipmentDispatched`. Test `sellerConfirmedTwiceUnderNewMessageIds_createsOneShipment` và `dispatchJob_twoRunnersAtOnce_publishOnce` (Task 2).
- **Người nhận không còn trên Keycloak (404) hoặc không có email.** Message được xử lý xong, không email, không dead-letter. Test `recipientUnknownOrWithoutEmail_isSkipped` (Task 3).
- **Tên shop và tiêu đề có dấu tiếng Việt.** Tiêu đề và thân thư trong Mailpit phải giữ nguyên dấu, không ra `?` hay mã encoded-word thô. Test `vietnameseSubjectAndShopName_arriveIntact` (Task 3).

---

## Cấu trúc file

```
common/src/main/java/com/marketplace/common/messaging/Topics.java      # + SHIPPING_EVENTS        (Task 1)

order-service/src/main/java/com/marketplace/order/
  OrderStatus.java  Order.java  OrderSnapshot.java  OrderDtos.java  OrderService.java  MessagingConfig.java
  ShipmentListener.java                                                  # mới
order-service/src/main/resources/db/migration/V4__add_tracking_code.sql  # mới
order-service/src/test/java/com/marketplace/order/
  ShippingSagaTests.java  ShipmentEvents.java                            # mới (helper gửi shipping-events)

shipping-service/ (pom.xml, ShippingApplication, MessagingConfig, SecurityConfig, Shipment, ShipmentRepository,
                   SellerConfirmedListener, ShipmentJob, application.yml, V1__create_shipments.sql,
                   test: ShippingTests, TestcontainersConfiguration)                                     # Task 2

notification-service/ (pom.xml, NotificationApplication, MessagingConfig, SecurityConfig,
                       OrderEventListener, Emails (dựng tiêu đề và thân thư), Recipients (tra và nhớ email),
                       KeycloakClient, KeycloakClientConfig, application.yml,
                       V1__create_messaging_tables.sql,
                       test: NotificationTests, EmailsTests, KeycloakStubs, Mailpit, TestcontainersConfiguration)  # Task 3
keycloak/marketplace-realm.json                                          # + client và service account  (Task 3)

web/src/main/java/com/marketplace/web/api/{OrderLabels,ApiDtos}.java
web/src/main/java/com/marketplace/web/seller/SellerOrderController.java
web/src/main/resources/templates/buyer/order.html                        # Task 4

pom.xml  Dockerfile  compose.yaml  postgres/init/01-databases.sh  .github/workflows/ci.yml
scripts/lib.sh  scripts/smoke.sh  scripts/k6-duplicate-replay.sh                                     # Task 5

docs/adr/0005-orchestration-and-choreography.md  README.md  docs/journal/phase-4-event-driven-saga.md
docs/superpowers/specs/2026-12-08-marketplace-microservices-design.md (mục 9)
docs/superpowers/specs/2026-12-09-giai-doan-4-event-driven-saga-design.md (mục 4.8)                 # Task 6
```

---

### Task 1: Order nhận `shipping-events`

**Files:**
- Modify: `common/.../Topics.java`, `order-service/src/main/java/com/marketplace/order/{OrderStatus,Order,OrderSnapshot,OrderDtos,OrderService,MessagingConfig}.java`
- Create: `order-service/src/main/java/com/marketplace/order/ShipmentListener.java`, `order-service/src/main/resources/db/migration/V4__add_tracking_code.sql`, `order-service/src/test/java/com/marketplace/order/{ShippingSagaTests,ShipmentEvents}.java`

**Interfaces:**
- Produces:
  - `Topics.SHIPPING_EVENTS`;
  - `OrderStatus.SHIPPING`, `OrderStatus.DELIVERED`;
  - `Order.shipped(String trackingCode)`, `Order.delivered(String trackingCode)`: ném `ConflictException` khi ở sai trạng thái, như `move()`;
  - `Order.getTrackingCode()`: `@Nullable String`;
  - `OrderService.shipmentDispatched(UUID orderId, String trackingCode)` và `OrderService.shipmentDelivered(UUID orderId, String trackingCode)`: mỗi hàm `@Transactional`, tự kiểm tra trạng thái và bỏ qua kèm WARN khi không áp dụng được;
  - field `trackingCode` trong `OrderSnapshot`, `OrderSummary`, `OrderResponse`.
- Test helper `ShipmentEvents(KafkaTemplate)`: `UUID dispatched(UUID orderId, String code)`, `UUID delivered(UUID orderId, String code)`, `void send(UUID messageId, String type, UUID orderId, String payload)`. Chép cách làm của `PaymentEvents`.

- [ ] **Step 1: Viết test hỏng `ShippingSagaTests`.** Cùng cấu hình với `PaymentSagaTests`. Đơn được chèn bằng `Orders.insert(..., OrderStatus.SELLER_CONFIRMED)`. Event đọc từ outbox bằng `orders.outbox(type)`.
  - `dispatched_movesToShipping_withTrackingCode_andPublishesOrderShipped`: trạng thái `SHIPPING`, cột `tracking_code = "MP0000000001"`. Có một `OrderShipped` trên `order-events` với `$.status == "SHIPPING"` và `$.trackingCode == "MP0000000001"`.
  - `delivered_fromShipping_movesToDelivered_andPublishesOrderDelivered`.
  - `deliveredBeforeDispatched_endsDelivered`:
    1. gửi `delivered` cho một đơn `SELLER_CONFIRMED`: đơn thành `DELIVERED`, có `tracking_code`;
    2. gửi `dispatched`, chờ `processed_messages` có message-id của nó;
    3. đơn vẫn `DELIVERED`, outbox có đúng 1 `OrderDelivered` và 0 `OrderShipped`;
    4. `shipping-events-dlt` không có message nào của đơn.
  - `shipmentEventForUnknownOrWrongStateOrder_isIgnored`: `dispatched` cho đơn không tồn tại, cho đơn `PAID` và cho đơn `CANCELLED`. Cả ba message được ghi vào `processed_messages`, trạng thái không đổi, không có event mới, không có gì trong dead-letter topic.
  - `dispatchedTwice_appliedOnce` (K6): cùng message-id gửi hai lần, rồi cùng payload với message-id mới. Chỉ có 1 `OrderShipped`.
  - `malformedShipmentEvent_goesToDlt`: payload thiếu `orderId` thì vào `shipping-events-dlt`.
  - `getOrder_showsTrackingCode`: `GET /api/orders/{id}` của đơn `SHIPPING` có `$.trackingCode`.

- [ ] **Step 2: Chạy test, phải hỏng.**
  Run: `./mvnw -B -pl order-service -am test -Dtest='ShippingSagaTests' -Dsurefire.failIfNoSpecifiedTests=false`
  Expected: FAIL (biên dịch hỏng vì chưa có `SHIPPING`, `ShipmentListener`).

- [ ] **Step 3: Cài đặt.**
  - `V4__add_tracking_code.sql`: `ALTER TABLE orders ADD COLUMN tracking_code VARCHAR(32);`.
  - `ShipmentListener` theo khuôn `PaymentResultListener`:
    - `@KafkaListener(topics = Topics.SHIPPING_EVENTS, groupId = "order-service")`;
    - record `ShipmentDispatched(UUID orderId, String trackingCode)` và `ShipmentDelivered(UUID orderId, String trackingCode)`;
    - thiếu `orderId` thì `InvalidMessageException`; `trackingCode` rỗng ở `Dispatched` cũng vậy;
    - loại message khác thì bỏ qua.
  - `OrderService` kiểm tra trạng thái **trước khi** gọi `Order.shipped` hay `Order.delivered`, không dựa vào exception.
  - Thêm `SHIPPING_EVENTS` vào `consumedTopics()`.
  - Field mới đặt cuối mỗi record DTO, trước `lines` nếu record có `lines`.

- [ ] **Step 4: Chạy toàn bộ test của order và common, phải qua.**
  Run: `./mvnw -B -pl common,order-service verify`
  Expected: PASS, gồm cả các test cũ (`PaymentSagaTests`, `OrderApiTests`…).

- [ ] **Step 5: Commit.**

  ```bash
  git add common order-service
  git commit -m "feat(order): shipping events move orders to SHIPPING and DELIVERED, forward only"
  ```

---

### Task 2: `shipping-service`

**Files:**
- Create: toàn bộ `shipping-service/` như ở Cấu trúc file
- Modify: `pom.xml` (module)

**Interfaces:**
- Consumes: `OrderSellerConfirmed` trên `order-events` (chỉ đọc `orderId`); `Topics.SHIPPING_EVENTS` (Task 1).
- Produces: `ShipmentDispatched`, `ShipmentDelivered` trên `shipping-events` (payload ở Global Constraints). Job `ShipmentJob.runDue(): int` trả số vận đơn đã chuyển trạng thái.

- [ ] **Step 1: Tạo module.**
  - `pom.xml` giống payment-service của 4a: `common`, webmvc, data-jpa, flyway, actuator, security, kafka, postgresql; test: testcontainers postgres và kafka, kafka-test.
  - `application.yml` theo khuôn payment:
    - `server.port: 8086`;
    - group `shipping-service`;
    - producer `acks: all`, `enable.idempotence`, `max.block.ms: 5000`;
    - `spring.task.scheduling.pool.size: 4`;
    - các thuộc tính `marketplace.shipping.*` ở Global Constraints.
  - `V1__create_shipments.sql`:

  ```sql
  CREATE TABLE shipments (
      order_id      UUID        PRIMARY KEY,      -- one shipment per order: creating it is idempotent
      status        VARCHAR(16) NOT NULL,         -- SCHEDULED | IN_TRANSIT | DELIVERED
      tracking_code VARCHAR(32),
      dispatch_at   TIMESTAMPTZ NOT NULL,
      deliver_at    TIMESTAMPTZ,                  -- set when dispatched
      created_at    TIMESTAMPTZ NOT NULL DEFAULT now(),
      updated_at    TIMESTAMPTZ NOT NULL DEFAULT now()
  );
  CREATE INDEX idx_shipments_due ON shipments (dispatch_at) WHERE status = 'SCHEDULED';
  CREATE INDEX idx_shipments_delivery_due ON shipments (deliver_at) WHERE status = 'IN_TRANSIT';
  ```

  Cộng bảng `outbox` và `processed_messages`, chép đúng định nghĩa ở `payment-service/.../V2__payment_attempts_and_messaging.sql`.

- [ ] **Step 2: Viết test hỏng `ShippingTests`.**
  - Cấu hình: `poll-interval=1h`, `dispatch-delay=1h`, `delivery-delay=1h`, `marketplace.kafka.retry-interval=100ms`. Test tự đặt `dispatch_at` hoặc `deliver_at = now()` rồi gọi `runDue()`. Helper gửi `order-events` với payload là một snapshot đơn đầy đủ (chép dạng `OrderSnapshot`), để kiểm tra luôn việc bỏ qua field lạ.
  - Test:
    - `sellerConfirmed_createsScheduledShipment_dueAfterTheDispatchDelay`: có dòng `SCHEDULED`, `dispatch_at` trong khoảng `now()+1h ± 1 phút`, chưa có message nào.
    - `otherOrderEvents_areIgnored`: `OrderPaid` và `OrderPlaced` không tạo dòng nào.
    - `dueShipment_isDispatched_thenDelivered`:
      1. `runDue()` thì thành `IN_TRANSIT`; `tracking_code` khớp `^MP[0-9A-F]{10}$`; `deliver_at` đã được đặt; có một `ShipmentDispatched` với đúng mã;
      2. đặt `deliver_at = now()`, `runDue()` thì thành `DELIVERED` và có một `ShipmentDelivered` với cùng mã.
    - `sellerConfirmedTwiceUnderNewMessageIds_createsOneShipment`: gửi hai message-id khác nhau rồi `runDue()`. Có 1 dòng, 1 `ShipmentDispatched`.
    - `dispatchJob_twoRunnersAtOnce_publishOnce`: 20 vận đơn đến hạn; hai thread gọi `runDue()` cùng lúc. Tổng hai kết quả bằng 20; `shipping-events` có đúng 20 `ShipmentDispatched`, không trùng `orderId`.
    - `malformedOrderEvent_goesToDlt`: `OrderSellerConfirmed` thiếu `orderId` thì vào `order-events-dlt`.
    - `health_isOpen_andNothingElseIs`.

- [ ] **Step 3: Chạy test, phải hỏng.**
  Run: `./mvnw -B -pl shipping-service -am test`
  Expected: FAIL (chưa có class).

- [ ] **Step 4: Cài đặt.**
  - `SellerConfirmedListener`: theo khuôn `ChargeCommandListener`, ghi bằng `INSERT … ON CONFLICT (order_id) DO NOTHING`.
  - `ShipmentJob.runDue()`, `@Scheduled(fixedDelayString = "${marketplace.shipping.poll-interval}")`:
    - lấy tối đa 50 dòng đến hạn bằng `FOR UPDATE SKIP LOCKED`, xử lý cả hai loại đến hạn (`SCHEDULED` có `dispatch_at <= now()`, `IN_TRANSIT` có `deliver_at <= now()`);
    - mỗi vận đơn một transaction: chuyển trạng thái, có điều kiện `WHERE status = <trạng thái cũ>`, rồi append outbox cùng transaction;
    - khi dispatch: `deliver_at = now() + delivery-delay`.

- [ ] **Step 5: Chạy test, phải qua.**
  Run: `./mvnw -B -pl shipping-service -am verify`
  Expected: PASS.

- [ ] **Step 6: Commit.**

  ```bash
  git add pom.xml shipping-service
  git commit -m "feat(shipping): shipments from OrderSellerConfirmed, dispatched and delivered on a timer through the outbox"
  ```

---

### Task 3: `notification-service` và client Keycloak

**Files:**
- Create: toàn bộ `notification-service/` như ở Cấu trúc file
- Modify: `pom.xml` (module), `keycloak/marketplace-realm.json`

**Interfaces:**
- Consumes: mọi event trên `order-events` (đọc các field của snapshot: `orderId`, `buyerId`, `sellerId`, `shopName`, `status`, `cancelReason`, `total`, `paymentDeadline`, `paymentFailure`, `trackingCode`, `lines[{productName, quantity}]`).
- Produces:
  - `record OrderEvent(UUID orderId, String buyerId, String sellerId, String shopName, String status, @Nullable String cancelReason, BigDecimal total, @Nullable Instant paymentDeadline, @Nullable String paymentFailure, @Nullable String trackingCode, List<Line> lines)`, với `record Line(String productName, int quantity)`: bản đọc của service này, bỏ qua field lạ;
  - `Emails.forEvent(String type, OrderEvent event): List<Draft>`, với `record Draft(Recipient who, String subject, String body)` và `enum Recipient { BUYER, SELLER }`. Hàm thuần, không gọi mạng, test được riêng;
  - `Recipients.emailOf(String userId): Optional<String>`: `404` hoặc không có email thì `Optional.empty()`; lỗi tạm thời thì ném `TransientFailureException`;
  - `KeycloakClient`: `@GetExchange("/admin/realms/marketplace/users/{id}") KeycloakUser user(@PathVariable String id)`, với `record KeycloakUser(String id, @Nullable String email)`.

- [ ] **Step 1: Thêm client vào realm.**
  - Client `marketplace-notification`: confidential, `serviceAccountsEnabled: true`, `standardFlowEnabled: false`, `secret: "notification-dev-secret"`, có `description` "local development only", chép dạng client `marketplace-inventory`.
  - User `service-account-marketplace-notification` với `"clientRoles": {"realm-management": ["view-users"]}`, không có realm role `service`.

- [ ] **Step 2: Tạo module.**
  - `pom.xml`: `common`, webmvc, data-jpa, flyway, actuator, security, `spring-boot-starter-security-oauth2-client`, kafka, `spring-boot-starter-restclient`, `spring-boot-starter-mail`, postgresql; test: testcontainers postgres và kafka, kafka-test, `wiremock-spring-boot`.
  - `application.yml`: `server.port: 8087`, group `notification-service`, thuộc tính mail và Keycloak như ở Global Constraints.
    - OAuth2 client registration `marketplace-notification` (`client-credentials`, `client-secret: ${NOTIFICATION_CLIENT_SECRET:notification-dev-secret}`), provider `keycloak` với `token-uri: ${KEYCLOAK_TOKEN_URI:…}`.
    - `spring.http.serviceclient.keycloak`: `base-url: ${KEYCLOAK_URL:http://localhost:8180}`, `connect-timeout: 1s`, `read-timeout: 2s`.
  - `KeycloakClientConfig`: chép `order-service/.../remote/RemoteClientsConfig.java`, đổi group thành `keycloak` và registration thành `marketplace-notification`.
  - Migration: chỉ có `processed_messages` (chép định nghĩa). Không có outbox, vì service này không phát message.
  - `MessagingConfig` chỉ `@Import(ConsumerConfiguration.class)` và `consumed(ORDER_EVENTS)`.

- [ ] **Step 3: Viết test hỏng.**
  - **`EmailsTests`** (đơn vị, không có Spring context):
    - một test cho mỗi dòng của bảng Email ở Global Constraints: số `Draft`, người nhận, tiêu đề chép đúng, thân thư chứa các giá trị đã nêu và dòng `Mã đơn: <orderId>`;
    - `paymentDeadline` `2026-12-11T08:15:00Z` hiện thành `11/12/2026 15:15`;
    - `total` 1234.5 hiện thành `1,234.50`;
    - `OrderPlaced`, `OrderPaymentStarted`, `OrderSellerConfirmed` cho danh sách rỗng.
  - **`NotificationTests`** (`@SpringBootTest`):
    - Mailpit chạy bằng `GenericContainer` (cổng 1025 và 8025), `spring.mail.host/port` trỏ vào container qua `@DynamicPropertySource`.
    - Keycloak đóng bằng WireMock (`@EnableWireMock`, `baseUrlProperties = "spring.http.serviceclient.keycloak.base-url"`). `KeycloakStubs` stub token endpoint và `GET /admin/realms/marketplace/users/{id}`.
    - Helper `Mailpit` gọi `GET /api/v1/search?query=<orderId>` và trả danh sách `{to, subject}` (field `messages[].To[].Address`, `messages[].Subject`; tổng là `messages_count`). Đầu mỗi test gọi `DELETE /api/v1/messages`.
    - Test:
      - `orderPaid_emailsBuyerAndSeller`: có 2 email, tới `b1@example.test` và `s1@example.test`, đúng tiêu đề.
      - `duplicateMessage_sendsOnce` (K6): cùng message-id gửi hai lần, rồi một message đánh dấu phía sau. Chỉ có 1 email cho đơn.
      - `smtpDown_isRetried_thenSentOnce`: `@MockitoSpyBean JavaMailSender` ném `MailSendException` hai lần đầu rồi gửi thật. Cuối cùng có 1 email; `order-events-dlt` rỗng.
      - `keycloakDown_isRetried_thenSent`: scenario WireMock trả `503` lần đầu rồi `200`. Có 1 email, không có gì trong dead-letter topic.
      - `recipientUnknownOrWithoutEmail_isSkipped`: `404`, và `200` không có `email`. Message có trong `processed_messages`, 0 email, dead-letter topic rỗng.
      - `emailLookups_areCached`: hai event của cùng người mua chỉ gọi `GET /admin/.../users/b1` một lần.
      - `vietnameseSubjectAndShopName_arriveIntact`: shop `Nhà Trà Đặc Sản`. Mailpit trả `Subject` bằng đúng chuỗi `Shop Nhà Trà Đặc Sản có đơn mới đã thanh toán`.
      - `malformedOrderEvent_goesToDlt`: thiếu `orderId` hoặc `buyerId`.
      - `health_isOpen_andNothingElseIs`.

- [ ] **Step 4: Chạy test, phải hỏng.**
  Run: `./mvnw -B -pl notification-service -am test`
  Expected: FAIL (chưa có class).

- [ ] **Step 5: Cài đặt.**
  - `OrderEventListener`: đọc `message-type`; loại không có trong bảng thì bỏ qua trước khi gọi `process`. Trong `process`: `Emails.forEvent`, rồi với mỗi `Draft`: `Recipients.emailOf` và gửi bằng `JavaMailSender` qua `MimeMessageHelper(message, "UTF-8")`, `setText(body, false)`.
  - `Recipients`:
    - nhớ email bằng một `ConcurrentHashMap`, không có hạn: demo không đổi email, ghi là giới hạn trong journal;
    - `HttpClientErrorException.NotFound` → `Optional.empty()`;
    - `RestClientException` khác → `TransientFailureException`.
  - Lỗi `MailException` khi gửi cũng bọc thành `TransientFailureException`.

- [ ] **Step 6: Chạy test, phải qua.**
  Run: `./mvnw -B -pl notification-service -am verify`
  Expected: PASS.

- [ ] **Step 7: Commit.**

  ```bash
  git add pom.xml notification-service keycloak/marketplace-realm.json
  git commit -m "feat(notification): email buyers and sellers about their orders through Mailpit, recipients from Keycloak"
  ```

---

### Task 4: Web: nhãn giao hàng

**Files:**
- Modify: `web/src/main/java/com/marketplace/web/api/{OrderLabels,ApiDtos}.java`, `web/src/main/java/com/marketplace/web/seller/SellerOrderController.java`, `web/src/main/resources/templates/buyer/order.html`
- Test: `web/src/test/java/com/marketplace/web/api/OrderLabelsTests.java`, `web/src/test/java/com/marketplace/web/seller/SellerOrderPageTests.java`, test trang chi tiết đơn của người mua đang có (tìm bằng `grep -rl "order.html\|/orders/" web/src/test`)

**Interfaces:**
- Consumes: field `trackingCode` của `GET /api/orders/{id}` (Task 1).
- Produces: `ApiDtos.OrderDetail` có thêm `@Nullable String trackingCode`.

- [ ] **Step 1: Viết test hỏng.**
  - `OrderLabelsTests`: `status("SHIPPING") == "Đang giao"`, `status("DELIVERED") == "Đã giao"`. `inProgress` đúng `true` với `PENDING`, `RESERVED`, `PAYING`, `SELLER_CONFIRMED`, `SHIPPING`, và `false` với `PAID`, `DELIVERED`, `CANCELLED`. `PAID` không nằm trong danh sách của spec 7.9, nên giữ là `false`.
  - Test trang chi tiết đơn:
    - đơn `SHIPPING` có `trackingCode` `MP3F9A0C21BE` thì HTML chứa `Mã vận đơn: MP3F9A0C21BE`;
    - đơn `DELIVERED` cũng hiện mã;
    - đơn `PAID` không có dòng đó.
  - `SellerOrderPageTests`: bộ lọc có thêm option `SHIPPING` ("Đang giao") và `DELIVERED` ("Đã giao").

- [ ] **Step 2: Chạy test, phải hỏng.**
  Run: `./mvnw -B -pl web -am test`
  Expected: FAIL ở các test vừa thêm.

- [ ] **Step 3: Cài đặt.**
  - `STATUSES` thêm 2 nhãn. `Map.of` chỉ nhận tối đa 10 cặp, nên 8 cặp vẫn dùng được.
  - `inProgress` theo danh sách ở Step 1.
  - `FILTERS` thêm `"SHIPPING", "DELIVERED"` sau `"SELLER_CONFIRMED"`.
  - Trong fragment `status-text`, thêm `<span th:if="${order.trackingCode}" th:text="|· Mã vận đơn: ${order.trackingCode}|">`.

- [ ] **Step 4: Chạy test, phải qua.**
  Run: `./mvnw -B -pl web -am verify`
  Expected: PASS.

- [ ] **Step 5: Commit.**

  ```bash
  git add web
  git commit -m "feat(web): shipping and delivered labels, tracking code on the order page"
  ```

---

### Task 5: Compose, CI, smoke và K6 (sau khi merge 4b)

**Files:**
- Modify: `Dockerfile`, `postgres/init/01-databases.sh`, `compose.yaml`, `.github/workflows/ci.yml`, `scripts/lib.sh`, `scripts/smoke.sh`, `scripts/k6-duplicate-replay.sh`

**Interfaces:**
- Produces, trong `lib.sh`:
  - `MAILPIT_URL`, mặc định `http://localhost:8025`;
  - `mail_subjects ORDER_ID`: in mỗi dòng một chuỗi `"<to> | <subject>"` của các email chứa `orderId`, qua `GET $MAILPIT_URL/api/v1/search?query=<orderId>`;
  - `wait_mail ORDER_ID TO SUBJECT [SECONDS=30]`: chờ tới khi `mail_subjects` có đúng dòng đó.

- [ ] **Step 0: Lấy 4b về.** `git fetch origin main`. Kiểm tra `origin/main` đã có 4b: có thư mục `wallet-provider/` và `smoke.sh` dùng `buyer18` (`git show origin/main:scripts/smoke.sh | grep -q buyer18`). Nếu chưa có thì **dừng và báo bị chặn** ("Task 5 waits for 4b on main"), không làm gì thêm. Nếu đã có: `git merge --no-edit origin/main` (không rebase, không push đè), giải xung đột theo mục "Phối hợp với 4b", chạy `./mvnw -B verify`, rồi commit merge.

- [ ] **Step 1: Hạ tầng.**
  - **Dockerfile:** `COPY shipping-service/pom.xml …` và `COPY notification-service/pom.xml …`; `EXPOSE` thêm 8086, 8087; cập nhật comment `MODULE`.
  - **Init Postgres:** `create_database shipping …` và `create_database notification …`. Biến mật khẩu thêm vào môi trường của service `postgres`.
  - **compose.yaml:**
    - `mailpit` (tag đã ghim, cổng `8025:8025` và `1025:1025`, `mem_limit: 64m`, comment "fake mail server: every email the demo sends, viewable at http://localhost:8025");
    - `shipping`: chờ postgres và kafka healthy; env datasource, `KAFKA_BOOTSTRAP_SERVERS`, `SHIPPING_DISPATCH_DELAY: ${SHIPPING_DISPATCH_DELAY:-30s}`, `SHIPPING_DELIVERY_DELAY: ${SHIPPING_DELIVERY_DELAY:-60s}`, `OUTBOX_POLL_INTERVAL`; cổng `8086:8086`;
    - `notification`: chờ postgres, kafka và keycloak healthy, mailpit started; env datasource, Kafka, `MAIL_HOST: mailpit`, `MAIL_PORT: 1025`, `KEYCLOAK_URL: http://keycloak:8080`, `KEYCLOAK_TOKEN_URI: http://keycloak:8080/realms/marketplace/protocol/openid-connect/token`, `NOTIFICATION_CLIENT_SECRET`; cổng `8087:8087`.
  - **CI:** job `compose-smoke` chạy `SHIPPING_DISPATCH_DELAY=2s SHIPPING_DELIVERY_DELAY=2s docker compose up -d --build`.

- [ ] **Step 2: `smoke.sh`.**
  - Thêm tham số `shipping_url` (mặc định `http://localhost:8086`), `notification_url` (`http://localhost:8087`) và `mailpit_url` (`http://localhost:8025`), đặt sau các tham số hiện có. Chờ hai service healthy.
  - Nối vào sau bước "Seller confirms the paid order":
    - `wait_status "$order_a" SHIPPING "$buyer" 120`, rồi `expect '.trackingCode | test("^MP[0-9A-F]{10}$")'`;
    - `wait_status "$order_a" DELIVERED "$buyer" 120`;
    - `wait_mail "$order_a" "<buyer>@example.test" "Đơn ${order_a:0:8} đã được thanh toán"`;
    - `wait_mail "$order_a" "seller1@example.test" "Shop Cheap shop có đơn mới đã thanh toán"`;
    - `wait_mail "$order_a" "<buyer>@example.test" "Đơn ${order_a:0:8} đã giao thành công"`.

  `<buyer>` là người mua mà `smoke.sh` dùng sau 4b, `buyer18`.

- [ ] **Step 3: `k6-duplicate-replay.sh`.**
  - `GROUP_TOPICS`:
    - `order-service` đọc thêm `shipping-events`;
    - thêm `[shipping-service]="order-events"` và `[notification-service]="order-events"`.
  - Đầu script, sau khi chờ healthy, chạy `SHIPPING_DISPATCH_DELAY=2s SHIPPING_DELIVERY_DELAY=2s docker compose up -d shipping`; `restore` đưa shipping về mặc định bằng `docker compose up -d shipping`.
  - 3 đơn đi tới `DELIVERED` thay vì `SELLER_CONFIRMED`.
  - Ảnh chụp thêm:
    - các dòng `shipments` (`order_id`, `status`, `tracking_code`) của những đơn trong lượt chạy;
    - số email trong Mailpit cho từng `orderId` của lượt chạy.
  - Danh sách service bị dừng và bật lại thêm `shipping` và `notification`.
  - Cập nhật comment đầu file.

- [ ] **Step 4: Chạy trên stack thật.**
  Run:
  ```bash
  docker compose down -v
  SHIPPING_DISPATCH_DELAY=2s SHIPPING_DELIVERY_DELAY=2s docker compose up -d --build
  bash scripts/smoke.sh && bash scripts/k6-duplicate-replay.sh
  bash scripts/demo-outage-recovery.sh && bash scripts/k1-payment-retry.sh
  ```
  Expected: `SMOKE OK`, K6 không có `FAILED` và in hai ảnh chụp giống nhau, các script 4a và 4b vẫn xanh. Mở `http://localhost:8025`, thấy email tiếng Việt có dấu đúng.

  Nếu Keycloak trả `401` cho Admin API (token lấy qua `keycloak:8080` nhưng issuer là `localhost:8180`), kiểm tra lại `KC_HOSTNAME_BACKCHANNEL_DYNAMIC` và ghi cách xử lý vào journal.

- [ ] **Step 5: Commit.**

  ```bash
  git add Dockerfile compose.yaml postgres .github scripts
  git commit -m "build: shipping, notification and Mailpit in compose; smoke reaches DELIVERED and checks the emails"
  ```

---

### Task 6: ADR-005 và hoàn thiện giai đoạn 4

**Files:**
- Create: `docs/adr/0005-orchestration-and-choreography.md`
- Modify: `README.md`, `docs/journal/phase-4-event-driven-saga.md`, `docs/superpowers/specs/2026-12-08-marketplace-microservices-design.md` (mục 9), `docs/superpowers/specs/2026-12-09-giai-doan-4-event-driven-saga-design.md` (mục 4.8)

- [ ] **Step 1: ADR-005**, theo dạng của ADR-003 và ADR-004 (bối cảnh, quyết định, hệ quả, đối chiếu production):
  - thanh toán dùng orchestration, vì Order phải là bên duy nhất quyết định hạn chót và trạng thái;
  - giao hàng, email và xoá giỏ dùng choreography, vì chỉ là phản ứng với sự kiện, không có bù trừ;
  - giới hạn email trùng khi service chết giữa lúc gửi và lúc commit (7.7);
  - `trackingCode` có trong cả `ShipmentDelivered`.

- [ ] **Step 2: README.**
  - Sơ đồ container và sơ đồ Saga (mermaid) thêm shipping, notification, Mailpit, `shipping-events`.
  - Bảng cổng thêm 8086, 8087, 8025.
  - Mục "Kịch bản lỗi" hoàn chỉnh: một bảng K1–K6, mỗi dòng có script để chạy.
  - Ghi chú `docker compose down -v` khi lên từ 4a hoặc 4b (database và client Keycloak mới).
  - Cách đặt `SHIPPING_*_DELAY` cho demo nhanh.
  - Mục "Tiến hoá" ghi giai đoạn 4 hoàn thành.

- [ ] **Step 3: Journal.**
  - Thêm phần "Mốc 4c".
  - Phần tổng kết giai đoạn: M1–M4 trước và sau, K1/K3/K4/K6, các số liệu đã có.
  - Giới hạn đã biết của 4c:
    - email trùng;
    - email người nhận được nhớ mãi;
    - email đầu tiên của Notification có thể chậm khi Keycloak chết;
    - vận đơn không bao giờ thất bại.
  - Tham chiếu ADR-005.

- [ ] **Step 4: Mục 9 của thiết kế tổng.**
  - Giai đoạn 4 thành "✅ Hoàn thành" và "Đã xong 4/8 giai đoạn".
  - Thêm bảng "Tiêu chí hoàn thành mốc 4c" theo 5 tiêu chí ở mục 8 của spec giai đoạn 4.
  - K6: thêm shipping và notification vào phần "Hiện có", xoá phần "Còn thiếu" của 4c.
  - Mục "Còn nợ": bỏ dòng "Trạng thái `SHIPPING`, `DELIVERED` chưa có".

  Mục 4.8 của spec giai đoạn 4: thêm dòng `ShipmentDelivered` mang `trackingCode`.

- [ ] **Step 5: Kiểm tra toàn bộ.**
  Run: `./mvnw -B verify`
  Expected: BUILD SUCCESS. Sau khi push nhánh, CI (`test`, `compose-smoke`) xanh.

- [ ] **Step 6: Commit.**

  ```bash
  git add README.md docs
  git commit -m "docs: ADR-005, phase 4 complete: shipping, notification, journal and README"
  ```

- [ ] **Step 7: Push branch và tạo PR.**

  Khi chạy bằng workflow `Execute plan` trên GitHub Actions thì **bỏ qua bước này**: workflow tự push và mở PR (quy tắc 3 trong `.github/plan-runner/prompt.md`). Khi chạy trên máy:

  ```bash
  git push -u origin phase-4c
  gh pr create --base main --head phase-4c --title "Giai đoạn 4c: giao hàng, email và hoàn thiện giai đoạn 4" --body-file <file>
  ```

  Body PR viết bằng tiếng Việt, gồm `## Tóm tắt` (theo từng task), `## Cách kiểm tra` (lệnh test và script đã chạy, kèm kết quả), `## Cần người kiểm tra`; dòng cuối là `🤖 Generated with [Claude Code](https://claude.com/claude-code)`.
  Expected: `gh pr view phase-4c --json state -q .state` in `OPEN`.
