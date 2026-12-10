# Giai đoạn 4a — Xương sống Saga Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Chuyển checkout sang Saga bất đồng bộ qua Kafka: tách `order-service`, phát message bằng outbox tự viết, consumer idempotent có dead-letter topic, giữ hàng và thanh toán (ví giả trong process) qua lệnh và kết quả, người mua bấm "Thanh toán" trước hạn chót hoặc tự huỷ.

**Architecture:** `order-service` điều phối Saga cho từng đơn. Mọi lần đổi trạng thái là một transaction, trong đó ghi luôn lệnh và event vào bảng `outbox`. Một job trong mỗi service gửi các dòng outbox lên Kafka. Inventory và Payment nhận lệnh trên `inventory-commands` và `payment-commands`, rồi trả kết quả cũng qua outbox của mình. Monolith chỉ còn catalog và cart: nó cho Order đọc giỏ và tra sản phẩm qua `/internal/**`, và xoá giỏ khi nhận `OrderPlaced`. Phần hạ tầng messaging dùng chung nằm trong `common`, gồm outbox, consumer idempotent và cách phân loại lỗi để thử lại hay đưa vào dead-letter topic.

**Tech Stack:** Java 25, Spring Boot 4.1.3 (`spring-boot-starter-kafka`, `spring-boot-starter-kafka-test`), Spring for Apache Kafka 4.x, Apache Kafka 4.x (image `apache/kafka`, KRaft), Spring Cloud 2025.1.5 (Gateway Server Web MVC), Resilience4j 2.4.0, Jackson 3 (`tools.jackson`), PostgreSQL 18, Flyway, Testcontainers 2.x (`testcontainers-kafka`, `testcontainers-postgresql`), WireMock (`wiremock-spring-boot` 4.4.3), Thymeleaf + HTMX, k6.

**Spec:** `docs/superpowers/specs/2026-12-09-giai-doan-4-event-driven-saga-design.md`. Plan này phủ phần "4a" ở mục 8 của spec, cùng mọi mục mà 4a dùng: 4.2–4.6, 6.1–6.5, 7.1–7.3, 7.4 (phần 4a), 7.8–7.11, 9.1–9.3. Bối cảnh nằm ở `docs/superpowers/specs/2026-12-08-marketplace-microservices-design.md`, mục 6.2.1, 6.3.1 và 6.3.4.

## Global Constraints

**Giữ nguyên từ các giai đoạn trước**
- Maven Wrapper; Postgres thật qua Testcontainers; lỗi API luôn là `application/problem+json`; ID là `UUID`; người dùng định danh bằng claim `sub`; `docker compose up --build` là chạy được.
- Endpoint nội bộ nằm dưới `/internal/**` và chỉ vai trò `service` gọi được. Token buyer/seller hợp lệ gọi vào vẫn nhận **403**; gọi qua gateway nhận **404**.
- Mỗi service một database và một user trong một container PostgreSQL.
- URL `/api/**` hiện có không đổi. Endpoint mới chỉ có `POST /api/orders/{id}/pay` và `POST /api/orders/{id}/cancel`.

**Cổng**

| App | Cổng |
|---|---|
| gateway | 8080 |
| web | 8081 |
| inventory-service | 8082 |
| payment-service | 8083 |
| **order-service** | **8084** |
| monolith | 8090 |
| Keycloak | 8180 |
| Postgres | 5432 |
| **Kafka** | **9092** trong Compose (`kafka:9092`), **9094** trên máy host (`localhost:9094`) |

**Database và Keycloak cho Order**
- order-service dùng database `orders`, user `orders`, mật khẩu `${ORDERS_DB_PASSWORD:orders}`.
- Client Keycloak `marketplace-order`, secret dev `${ORDER_CLIENT_SECRET:order-dev-secret}`, ghi chú "local development only".

**Kafka**
- Một broker, chạy KRaft. `auto.create.topics.enable=false`. Image `apache/kafka` ghim một tag 4.x cụ thể, dùng **cùng tag** trong Compose và trong Testcontainers. Kiểm tra tag mới nhất trên Docker Hub khi làm Task 1.
- Topic và cấu hình:

  | Topic | Partition | Replication factor | Giữ message |
  |---|---|---|---|
  | `inventory-commands`, `inventory-events`, `payment-commands`, `payment-events` | 3 | 1 | mặc định của broker (7 ngày) |
  | `order-events` | 3 | 1 | `retention.ms=-1` |
  | `<topic>-dlt` (dead-letter) | cùng số partition với topic gốc (3) | 1 | `retention.ms=-1` |

  `shipping-events` thuộc 4c.
- Mọi message có:
  - **key** là `orderId` dạng chuỗi;
  - **value** là JSON;
  - header `message-id` (UUID, chính là `id` của dòng outbox) và `message-type` (tên loại message).
- Consumer group mang đúng tên service: `order-service`, `inventory-service`, `payment-service`, `monolith`.
- Cấu hình client:
  - `spring.kafka.consumer.auto-offset-reset=earliest`;
  - producer `acks=all`, `enable.idempotence=true`;
  - key và value dùng `StringSerializer` / `StringDeserializer` (mặc định của Boot).

**Hợp đồng message**
- Không có module DTO hay event dùng chung (ADR-002). Mỗi service tự định nghĩa record cho message nó ghi hoặc đọc. Record chỉ gồm các field service đó dùng, và bỏ qua field lạ.
- Tên topic và hằng số header được phép nằm trong `common`, vì đó là hạ tầng, không phải nghiệp vụ.

**Các giá trị cấu hình**

| Thuộc tính | Biến môi trường | Mặc định |
|---|---|---|
| `marketplace.outbox.poll-interval` | `OUTBOX_POLL_INTERVAL` | 200ms |
| `marketplace.outbox.retention` | | 24h, dọn mỗi giờ |
| `marketplace.outbox.ack-timeout` | | 10s |
| `marketplace.order.payment-deadline` | `ORDER_PAYMENT_DEADLINE` | 15m |
| `marketplace.order.deadline-check-interval` | | 5s |
| `marketplace.inventory.reservation-ttl` | `INVENTORY_RESERVATION_TTL` | 24h, kiểm tra mỗi giờ |
| `marketplace.payment.poll-interval` | | 500ms |
| `marketplace.payment.claim-lease` | | 60s |

**Phân loại lỗi khi xử lý message** (spec 4.4)

| Loại | Gồm | Xử lý |
|---|---|---|
| Message hỏng | `InvalidMessageException` cùng các lỗi Spring Kafka mặc định coi là fatal | vào dead-letter topic ngay, không thử lại |
| Lỗi tạm thời | `TransientFailureException`, `TransientDataAccessException`, `DataAccessResourceFailureException`, `CannotCreateTransactionException`, `RecoverableDataAccessException` (duyệt cả chuỗi `getCause()`) | thử lại **không giới hạn**, giãn cách 1s, nhân 2, tối đa 30s |
| Lỗi khác | mọi exception còn lại | thử lại 3 lần, mỗi lần cách 3s, rồi vào dead-letter topic |

**Nghiệp vụ**
- `OrderStatus` của 4a: `PENDING, RESERVED, PAYING, PAID, SELLER_CONFIRMED, CANCELLED`. 4c thêm `SHIPPING`, `DELIVERED`.
- `CancelReason` chỉ còn `OUT_OF_STOCK, PAYMENT_EXPIRED, BUYER_CANCELLED`.
- **Không bao giờ huỷ đơn `PAYING`.** Đơn `PENDING` không có hạn.
- Ví giả của 4a, chỉ dùng tạm: `amount > 10000.00` thì trả `INSUFFICIENT_FUNDS`, còn lại `SUCCEEDED`. 4b xoá quy tắc này.

**Vận hành**
- `mem_limit`: order 384m, kafka 768m (heap `-Xmx384m`).
- Không chuyển dữ liệu cũ. README ghi rõ phải chạy `docker compose down -v` một lần.

**Code**
- Các class trong `com.marketplace.common.messaging` **không mang annotation stereotype** (`@Component`, `@Configuration`). Service bật chúng bằng `@Import(OutboxConfiguration.class)` và/hoặc `@Import(ConsumerConfiguration.class)`. Lý do: mọi app đều scan `com.marketplace.common`, mà monolith không có bảng `outbox`.

## Review Focus

Các trường hợp dễ gây lỗi nhất mà spec ngầm yêu cầu, xếp theo khả năng xảy ra. Mỗi dòng ghi task chứa test tương ứng.

- **Database của một service bị xoá (`down -v` một phần, hoặc dựng lại DB lúc dev) trong khi Kafka vẫn còn message của đơn cũ.** Kết quả cho một `orderId` không tồn tại phải được bỏ qua kèm WARN. Không được thử lại vô hạn hay đưa vào dead-letter topic. Test `resultForUnknownOrder_isIgnored` (Task 6), `commandForUnknownOrder_isIgnored` (Task 5).
- **Kafka bị dừng rồi bật lại, hoặc container bị tạo lại, trong lúc các service đang chạy.** Topic và offset không được mất, nên Kafka có volume `kafkadata`. Service tự kết nối lại. `demo-outage-recovery.sh` kiểm tra điều này (Task 12).
- **Giỏ có hơn 100 sản phẩm**, vượt giới hạn 100 id mỗi lần tra cứu. Checkout vẫn phải chạy: order-service tra cứu theo từng lô 100 id. Test `checkout_cartWith101Products_looksUpInChunks` (Task 4).
- **Người mua bấm "Thanh toán" đúng lúc job hạn chót đang chạy.** Đơn không bao giờ vừa `PAYING` vừa bị huỷ. Test `deadlineJob_racingWithPay_neverCancelsAPayingOrder` (Task 8).
- **Múi giờ của hạn chót.** Web nhận hạn chót dạng instant ISO-8601 có `Z`, và đồng hồ đếm ngược tính theo giờ của trình duyệt. Server không được gửi giờ địa phương. Test `reservedOrder_rendersDeadlineAsIsoInstant` (Task 10).

---

## Cấu trúc file

```
pom.xml                                              # + module order-service; version testcontainers-kafka nếu BOM chưa quản
Dockerfile                                           # + COPY order-service/pom.xml; EXPOSE 8084
common/pom.xml                                       # + spring-kafka, spring-jdbc (optional); test: kafka, jdbc, testcontainers
common/src/main/java/com/marketplace/common/messaging/
  MessageHeaderNames.java  Topics.java                               # Task 1
  Outbox.java  OutboxPublisher.java  OutboxCleanup.java  OutboxConfiguration.java   # Task 1
  InboundMessage.java  IdempotentConsumer.java  InvalidMessageException.java
  TransientFailureException.java  ConsumerConfiguration.java        # Task 2
common/src/test/java/com/marketplace/common/messaging/{MessagingTestApplication,OutboxTests,ConsumerTests}.java
common/src/test/resources/{schema.sql, application.yml}
monolith/src/main/java/com/marketplace/
  cart/{InternalCartController,OrderPlacedListener,CartMessagingConfig}.java   # Task 3
  catalog/InternalProductController.java                                         # Task 3: + GET /internal/products?ids=
  (xoá ở Task 9) order/**
monolith/src/main/resources/db/migration/{V11__create_processed_messages.sql, V12__drop_orders.sql}
order-service/pom.xml
order-service/src/main/java/com/marketplace/order/
  OrderApplication.java  SecurityConfig.java  OpenApiConfig.java  MessagingConfig.java
  Order.java  OrderLine.java  OrderStatus.java  CancelReason.java  OrderRepository.java
  OrderService.java  CheckoutService.java  OrderController.java  CheckoutController.java  OrderDtos.java
  OrderEvents.java  OrderSnapshot.java  SagaCommands.java
  InventoryReplyListener.java  PaymentResultListener.java  PaymentDeadlineJob.java
  remote/{MonolithClient,MonolithDtos,RemoteClientsConfig,ResilientCalls,Monolith}.java
order-service/src/main/resources/{application.yml, db/migration/V1__create_orders.sql, V2__create_messaging_tables.sql}
inventory-service/src/main/java/com/marketplace/inventory/
  InventoryCommandListener.java  ReservationExpiry.java  MessagingConfig.java   # mới
  ReservationService.java                                                        # sửa: chạy trong transaction của bên gọi
  (xoá) ReservationController.java, phần reserve của InventoryDtos
inventory-service/src/main/resources/db/migration/V4__create_messaging_tables.sql
payment-service/src/main/java/com/marketplace/payment/
  PaymentAttempt.java  PaymentAttemptRepository.java  ChargeCommandListener.java  AttemptRunner.java
  Wallet.java  WalletAnswer.java  FakeWallet.java  MessagingConfig.java
  (xoá) Payment*, PaymentController, PaymentDtos, PaymentService, PaymentResult, FakePaymentGateway, PaymentProperties, SecurityConfig
payment-service/src/main/resources/db/migration/V2__payment_attempts_and_messaging.sql
gateway/src/main/java/com/marketplace/gateway/{Routes.java, RouteProxy.java (đổi từ InventoryProxy), FallbackController.java}
gateway/src/main/resources/application.yml
web/src/main/java/com/marketplace/web/{api/OrderLabels, api/MarketplaceApi, api/ApiDtos, buyer/OrderPageController, seller/SellerOrderController}.java
web/src/main/resources/templates/{buyer/order.html, buyer/orders.html, buyer/checkout-result.html, seller/orders.html}
keycloak/marketplace-realm.json                     # + marketplace-order; − marketplace-monolith
postgres/init/01-databases.sh                       # + orders
toxiproxy/toxiproxy.json                            # − proxy payment
compose.yaml
scripts/{lib.sh, smoke.sh, seed-demo.sh, demo-outage-recovery.sh, k6-duplicate-replay.sh, k5-slow-inventory.sh, demo-payment-timeout.sh}
scripts/k6/{checkout-baseline.js, k5-slow-inventory.js}
http/checkout.http
docs/adr/{0003-transactional-outbox.md, 0004-split-order-in-phase-4.md}
docs/journal/phase-4-event-driven-saga.md
README.md, docs/superpowers/specs/2026-12-08-marketplace-microservices-design.md (mục 9)
```

**DDL dùng chung.** Mỗi service tự chép DDL này vào migration Flyway của mình. Common dùng bản trong `schema.sql` cho test.

```sql
CREATE TABLE outbox (
    id                 UUID         PRIMARY KEY,
    seq                BIGINT       GENERATED ALWAYS AS IDENTITY,
    aggregatetype      VARCHAR(100) NOT NULL,   -- topic
    aggregateid        VARCHAR(100) NOT NULL,   -- key
    type               VARCHAR(100) NOT NULL,
    payload            JSONB        NOT NULL,
    tracingspancontext VARCHAR(512),            -- giai đoạn 6
    created_at         TIMESTAMPTZ  NOT NULL DEFAULT now(),
    sent_at            TIMESTAMPTZ
);
CREATE INDEX idx_outbox_unsent ON outbox (seq) WHERE sent_at IS NULL;

CREATE TABLE processed_messages (
    message_id   UUID        PRIMARY KEY,
    processed_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
```

---

### Task 1: Outbox trong `common`

**Files:**
- Modify: `common/pom.xml`; `pom.xml` (nếu `testcontainers-kafka` chưa có trong BOM của Boot)
- Create: `common/src/main/java/com/marketplace/common/messaging/{MessageHeaderNames,Topics,Outbox,OutboxPublisher,OutboxCleanup,OutboxConfiguration}.java`
- Test: `common/src/test/java/com/marketplace/common/messaging/{MessagingTestApplication,OutboxTests}.java`, `common/src/test/resources/{schema.sql,application.yml}`

**Interfaces:**
- Produces:
  - `public final class MessageHeaderNames { MESSAGE_ID = "message-id"; MESSAGE_TYPE = "message-type"; }`
  - `public final class Topics`:
    - hằng số `INVENTORY_COMMANDS = "inventory-commands"`, `INVENTORY_EVENTS`, `PAYMENT_COMMANDS`, `PAYMENT_EVENTS`, `ORDER_EVENTS = "order-events"`;
    - `public static KafkaAdmin.NewTopics published(String... names)`: mỗi tên thành `NewTopic` 3 partition, replication factor 1; riêng `order-events` có `retention.ms=-1`;
    - `public static KafkaAdmin.NewTopics consumed(String... names)`: các topic như `published`, cộng `<name>-dlt` (3 partition, `retention.ms=-1`) cho mỗi tên. Bên đọc cũng khai báo topic nó đọc, nhờ vậy consumer không phụ thuộc thứ tự khởi động. Topic đã tồn tại thì Boot bỏ qua bean.
  - `public class Outbox`:
    - `public UUID append(String topic, String key, String type, Object payload)`;
    - ghi một dòng vào `outbox`, payload chuyển thành JSON bằng `JsonMapper` của app;
    - không có transaction thật đang mở (`TransactionSynchronizationManager.isActualTransactionActive()`) thì ném `IllegalStateException`;
    - trả về `id` của dòng vừa ghi.
  - `public class OutboxPublisher`:
    - `public int publishBatch()`, chạy `@Scheduled(fixedDelayString = "${marketplace.outbox.poll-interval:200ms}")`;
    - trả số dòng đã đánh dấu gửi;
    - thuật toán ở Step 3.
  - `public class OutboxCleanup`: `public int deleteSentBefore(Instant cutoff)`, chạy mỗi giờ với `cutoff = now - ${marketplace.outbox.retention:24h}`.
  - `public class OutboxConfiguration` (có `@EnableScheduling`, không có stereotype): các bean `Outbox`, `OutboxPublisher`, `OutboxCleanup`.

- [ ] **Step 1: Gắn tag mốc xuất phát.** `git tag phase-3 3f8e329` (spec mục 11). Đây chỉ là tag cục bộ, không push.

- [ ] **Step 2: Viết test thất bại.**
  - `MessagingTestApplication` là `@SpringBootApplication` tối thiểu, có `@Import(OutboxConfiguration.class)`.
  - Container dùng `@ServiceConnection`: `PostgreSQLContainer("postgres:18-alpine")` và `org.testcontainers.kafka.KafkaContainer("apache/kafka:<tag>")`.
  - `schema.sql` là DDL ở trên, nạp bằng `spring.sql.init.mode=always`.
  - Test đọc Kafka bằng `KafkaTestUtils`.
  - Đặt `marketplace.outbox.poll-interval=1h` để job tự chạy không tranh với các lần test gọi `publishBatch()` trực tiếp.

```java
@Test void append_outsideTransaction_throws()
@Test void append_rolledBack_leavesNoRow()
@Test void publishBatch_sendsInSeqOrderWithKeyAndHeaders_andMarksSent()
    // 3 dòng cùng key "o-1" trên topic "test-events": consumer nhận đúng 3 bản ghi theo thứ tự seq,
    // key "o-1", header message-id == id của dòng, message-type đúng; cả 3 dòng có sent_at
@Test void publishBatch_kafkaPaused_keepsRowsUnsent_thenSendsThemAfterResume()
    // marketplace.outbox.ack-timeout=2s; pauseContainerCmd(kafka) → publishBatch() == 0, mọi dòng sent_at null;
    // unpause → publishBatch() đánh dấu đủ; với mỗi id, lần nhận ĐẦU TIÊN theo đúng thứ tự seq
    // (được phép có bản trùng: at-least-once)
@Test void publishBatch_whileAnotherTransactionHoldsTheLock_sendsNothing()
    // luồng khác mở transaction, gọi pg_advisory_xact_lock(OUTBOX_LOCK_KEY) và giữ → publishBatch() == 0
@Test void deleteSentBefore_removesOnlyOldSentRows()
```
- [ ] **Step 3: Chạy** `./mvnw -B -pl common test -Dtest=OutboxTests`. Expected: FAIL, vì các class chưa có.
- [ ] **Step 4: Cài đặt.**
  - Trong `common/pom.xml`, khai báo `spring-kafka` và `spring-jdbc` là `<optional>true</optional>`. Test dùng `spring-boot-starter-kafka`, `spring-boot-starter-kafka-test`, `spring-boot-starter-jdbc`, `postgresql`, `spring-boot-testcontainers`, `testcontainers-postgresql`, `testcontainers-kafka`.
  - Thuật toán của `publishBatch()`:

```
trong một transaction (TransactionTemplate):
  if not SELECT pg_try_advisory_xact_lock(OUTBOX_LOCK_KEY): return 0      // OUTBOX_LOCK_KEY: hằng long cố định
  rows = SELECT id, aggregatetype, aggregateid, type, payload FROM outbox
         WHERE sent_at IS NULL ORDER BY seq LIMIT 100
  futures = với mỗi row: kafkaTemplate.send(ProducerRecord(topic=aggregatetype, key=aggregateid,
            value=payload, headers{message-id: id, message-type: type}))
  sent = []
  for (row, future) theo thứ tự: try future.get(ackTimeout) → sent.add(row.id) catch → break   // dừng ở lỗi đầu tiên
  UPDATE outbox SET sent_at = now() WHERE id IN sent
  return sent.size
```

  Lỗi khi gửi chỉ ghi log WARN, không ném ra ngoài job.
- [ ] **Step 5: Chạy lại.** Expected: PASS.
- [ ] **Step 6: Commit:** `feat(common): transactional outbox with a polling publisher`

---

### Task 2: Consumer idempotent và dead-letter topic trong `common`

**Files:**
- Create: `common/src/main/java/com/marketplace/common/messaging/{InboundMessage,IdempotentConsumer,InvalidMessageException,TransientFailureException,ConsumerConfiguration}.java`
- Test: `common/src/test/java/com/marketplace/common/messaging/ConsumerTests.java`. Thêm vào `MessagingTestApplication` một `@KafkaListener` thử trên topic `test-events`, có bộ đếm số lần gọi và một hành vi cấu hình được theo từng test.

**Interfaces:**
- Consumes: `MessageHeaderNames`, `Topics` (Task 1).
- Produces:
  - `public record InboundMessage(UUID id, String type, String key, String payload)`, kèm `public static InboundMessage from(ConsumerRecord<String, String> record)`. Thiếu header `message-id` hoặc `message-type`, hoặc `message-id` không phải UUID, thì ném `InvalidMessageException`.
  - `public class IdempotentConsumer`:
    - `public boolean process(InboundMessage message, Consumer<InboundMessage> work)`:
      1. trong **một transaction**, chạy `INSERT INTO processed_messages (message_id) VALUES (?) ON CONFLICT DO NOTHING`;
      2. nếu không có dòng nào được ghi (message đã xử lý) thì trả `false`, log DEBUG, không chạy `work`;
      3. ngược lại chạy `work`, commit, trả `true`.

      `work` ném lỗi thì transaction rollback, và dòng trong `processed_messages` cũng biến mất.
    - `public <T> T read(InboundMessage message, Class<T> type)`: đọc JSON bằng `JsonMapper`. `JacksonException` thì ném `InvalidMessageException`.
  - `public class InvalidMessageException extends RuntimeException`: message hỏng, vào dead-letter topic ngay.
  - `public class TransientFailureException extends RuntimeException`: thử lại không giới hạn.
  - `public class ConsumerConfiguration` (không có stereotype), gồm:
    - bean `IdempotentConsumer`;
    - bean `DefaultErrorHandler` (Boot tự gắn bean `CommonErrorHandler` vào listener container factory), cấu hình như sau:
      - recoverer là `DeadLetterPublishingRecoverer` với destination resolver `(r, e) -> new TopicPartition(r.topic() + "-dlt", r.partition())`;
      - backoff mặc định `FixedBackOff(${marketplace.kafka.retry-interval:3s}, 3)`;
      - `addNotRetryableExceptions(InvalidMessageException.class)`;
      - `setBackOffFunction((record, ex) -> isTransient(ex) ? transientBackOff : null)`. `transientBackOff` là `ExponentialBackOff(${marketplace.kafka.transient-initial:1s}, 2.0)`, `maxInterval` 30s, không giới hạn thời gian.
    - `static boolean isTransient(Throwable ex)`: duyệt chuỗi `getCause()` và so với danh sách trong Global Constraints.

- [ ] **Step 1: Viết test thất bại.** Test dùng `marketplace.kafka.retry-interval=100ms`, `marketplace.kafka.transient-initial=100ms` và `spring.datasource.hikari.connection-timeout=1000`.

```java
@Test void sameMessageIdTwice_isProcessedOnce()                 // 2 bản ghi cùng message-id → work chạy 1 lần; processed_messages 1 dòng
@Test void workThrows_rollsBackTheProcessedMark()               // lần đầu ném IllegalStateException, lần sau thành công → work chạy 2 lần, cuối cùng 1 dòng
@Test void malformedPayload_goesToDltWithoutRetry()             // payload "{" → listener gọi đúng 1 lần; bản ghi xuất hiện trên test-events-dlt, cùng partition
@Test void missingMessageIdHeader_goesToDlt()
@Test void unexpectedFailure_isRetriedThreeTimesThenDeadLettered() // luôn ném IllegalStateException → 4 lần gọi, rồi có trên DLT
@Test void databaseDown_isRetriedNotDeadLettered()              // pause container Postgres, gửi 1 message, chờ ≥ 5 lần thử thất bại,
                                                                // unpause → message được xử lý, DLT rỗng
```
- [ ] **Step 2: Chạy** `./mvnw -B -pl common test -Dtest=ConsumerTests`. Expected: FAIL.
- [ ] **Step 3: Cài đặt.**
- [ ] **Step 4: Chạy** `./mvnw -B -pl common verify`. Expected: PASS, gồm cả `OutboxTests`.
- [ ] **Step 5: Commit:** `feat(common): idempotent consumers and dead-letter topics for failing messages`

---

### Task 3: Monolith: endpoint nội bộ cho Order và consumer xoá giỏ

**Files:**
- Create: `monolith/src/main/java/com/marketplace/cart/{InternalCartController,OrderPlacedListener,CartMessagingConfig}.java`, `monolith/src/main/resources/db/migration/V11__create_processed_messages.sql` (chỉ bảng `processed_messages`)
- Modify: `catalog/InternalProductController.java`, `monolith/pom.xml` (+ `spring-boot-starter-kafka`; test: `testcontainers-kafka`, `spring-boot-starter-kafka-test`), `application.yml`, `src/test/java/com/marketplace/TestcontainersConfiguration.java` (+ `KafkaContainer` có `@ServiceConnection`)
- Test: `cart/InternalCartApiTests.java`, `cart/OrderPlacedListenerTests.java`, `catalog/InternalProductApiTests.java` (thêm test)

**Interfaces:**
- Consumes: `IdempotentConsumer`, `InboundMessage`, `ConsumerConfiguration`, `Topics` (Task 1–2).
- Produces:
  - `GET /internal/carts/{buyerId}` trả `200 {"lines":[{"productId":UUID,"quantity":int}]}` theo thứ tự thêm vào giỏ (`CartApi.linesOf`). Giỏ rỗng thì trả `{"lines":[]}`.
  - `GET /internal/products?ids=<uuid>,<uuid>…` nhận 1–100 id; hơn 100 id thì trả `400` dạng ProblemDetail. Kết quả là `200 {"products":[{"productId","name","price","shopId","shopName","ownerId"}]}`, id không tồn tại thì vắng mặt.
  - `OrderPlacedListener`:
    - `@KafkaListener(topics = Topics.ORDER_EVENTS, groupId = "monolith")`;
    - bỏ qua mọi `message-type` khác `OrderPlaced`;
    - đọc `record OrderPlaced(String buyerId, List<Line> lines)` với `record Line(UUID productId)`;
    - `IdempotentConsumer.process` gọi `CartApi.removeProducts(buyerId, productIds)`.
  - `CartMessagingConfig`: `@Import(ConsumerConfiguration.class)` và bean `Topics.consumed(Topics.ORDER_EVENTS)`.
  - Cấu hình: `spring.kafka.bootstrap-servers: ${KAFKA_BOOTSTRAP_SERVERS:localhost:9094}`, `spring.kafka.consumer.auto-offset-reset: earliest`.

- [ ] **Step 1: Viết test thất bại.**

```java
// InternalCartApiTests
@Test void cart_asService_returnsLinesInOrderAdded()
@Test void emptyCart_returnsNoLines()
@Test void internalCart_rejectsUserTokens()                     // buyer, seller → 403
// InternalProductApiTests (thêm)
@Test void products_asService_returnsNamePriceShopNameAndOwner_skippingUnknownIds()
@Test void products_moreThan100Ids_returns400()
// OrderPlacedListenerTests (Kafka thật; gửi bản ghi bằng KafkaTemplate có header)
@Test void orderPlaced_removesOrderedProductsFromThatBuyersCartOnly()
    // b1 có {p1,p2,p3}, b2 có {p1}; OrderPlaced(b1,[p1,p2]) → b1 còn {p3}, b2 còn {p1}
@Test void orderPlaced_sameMessageAgain_afterBuyerReAdded_keepsTheNewLine()
    // xử lý xong, b1 thêm lại p1; gửi lại đúng message-id đó → p1 vẫn còn
@Test void otherOrderEventTypes_areIgnored()
```
- [ ] **Step 2: Chạy** `./mvnw -B -pl monolith -am test -Dtest='InternalCartApiTests,InternalProductApiTests,OrderPlacedListenerTests'`. Expected: FAIL.
- [ ] **Step 3: Cài đặt.**
- [ ] **Step 4: Chạy** `./mvnw -B -pl monolith -am verify`. Expected: PASS, gồm `ModularityTests`. Listener nằm trong module `cart` và chỉ gọi `CartApi`.
- [ ] **Step 5: Commit:** `feat(cart): internal cart and product lookups for the order service, cart cleared on OrderPlaced`

---

### Task 4: `order-service`: ứng dụng, checkout và API đọc

**Files:**
- Create: module `order-service` (xem Cấu trúc file), `V1__create_orders.sql`, `V2__create_messaging_tables.sql` (DDL dùng chung)
- Modify: `pom.xml` (+ module), `Dockerfile`
- Test: `order-service/src/test/java/com/marketplace/order/{TestcontainersConfiguration,TestUsers,MonolithStubs,Orders,CheckoutTests,OrderApiTests,SellerOrderApiTests,OrderTests}.java`. `Orders` là helper tạo đơn ở một trạng thái bất kỳ bằng `JdbcTemplate` và đọc các dòng outbox.

**Interfaces:**
- Consumes: `Outbox`, `OutboxConfiguration`, `Topics` (Task 1); `/internal/carts`, `/internal/products` (Task 3, stub bằng WireMock).
- Produces:
  - App:
    - cổng 8084;
    - `@SpringBootApplication(scanBasePackages = {"com.marketplace.order", "com.marketplace.common"})`;
    - `MessagingConfig` có `@Import({OutboxConfiguration.class, ConsumerConfiguration.class})`, cùng bean `Topics.published(INVENTORY_COMMANDS, PAYMENT_COMMANDS, ORDER_EVENTS)` và `Topics.consumed(INVENTORY_EVENTS, PAYMENT_EVENTS)`.
  - Bảng `orders`: các cột của V9 monolith, cộng `shop_name VARCHAR(100) NOT NULL`, `seller_id VARCHAR(64) NOT NULL`, `payment_deadline TIMESTAMPTZ`, `payment_attempt_id UUID`, `payment_failure VARCHAR(64)`; `status VARCHAR(20)`. Index `(seller_id, shop_id, created_at DESC)`. `order_lines` giữ như V9.
  - `Order(UUID checkoutId, String buyerId, UUID shopId, String shopName, String sellerId, List<OrderLine> lines)`: trạng thái ban đầu `PENDING`. `confirmBySeller()` chỉ hợp lệ từ `PAID`. Chuyển sai trạng thái thì ném `ConflictException`, như hiện nay.
  - `record OrderSnapshot(UUID orderId, UUID checkoutId, String buyerId, UUID shopId, String shopName, String sellerId, OrderStatus status, CancelReason cancelReason, BigDecimal total, Instant paymentDeadline, UUID paymentAttemptId, String paymentFailure, List<Line> lines, Instant createdAt, Instant updatedAt, long version)`, với `Line(UUID productId, String productName, BigDecimal unitPrice, int quantity)`.
  - `class OrderEvents { void publish(Order order, String type) }`: chạy `flush()` để có `updatedAt`, rồi `outbox.append(ORDER_EVENTS, orderId, type, OrderSnapshot.of(order))`.
  - `class SagaCommands`:
    - `void reserveStock(Order)`: `ReserveStock{orderId, lines[{productId, quantity}]}`;
    - `void commitStock(UUID orderId)`: `CommitStock{orderId}`;
    - `void releaseStock(UUID orderId)`: `ReleaseStock{orderId}`;
    - `void chargePayment(Order)`: `ChargePayment{attemptId, orderId, buyerId, amount}`.

    Mỗi lệnh ghi một dòng outbox trên topic tương ứng, key là `orderId`.
  - `remote/MonolithClient` (HTTP interface):
    - `@GetExchange("/internal/carts/{buyerId}") CartView cart(@PathVariable String buyerId)`;
    - `@GetExchange("/internal/products") ProductsView products(@RequestParam List<UUID> ids)`.

    Nhóm HTTP service `monolith` có `base-url: ${MONOLITH_URL:http://localhost:8090}`, `connect-timeout: 1s`, `read-timeout: 2s`. Interceptor dùng client credentials của registration `marketplace-order`, giống cách `RemoteClientsConfig` của monolith đang làm.
  - `remote/MonolithDtos` gồm `CartView(List<CartLine> lines)`, `CartLine(UUID productId, int quantity)`, `ProductsView(List<Product> products)` và `Product(UUID productId, String name, BigDecimal price, UUID shopId, String shopName, String ownerId)`.
  - `remote/Monolith`:
    - `List<CartLine> cartOf(String buyerId)`;
    - `Map<UUID, Product> products(Collection<UUID> ids)`: chia lô 100 id mỗi lần gọi.

    Cả hai bọc trong `ResilientCalls.retryable("monolith", …)` (chép từ monolith; retry `max-attempts: 2`; breaker giữ giá trị của giai đoạn 3). Lỗi mạng, timeout, 5xx hay breaker đang mở thì ném `ResponseStatusException(SERVICE_UNAVAILABLE, "The cart could not be read, try again")`.
  - `CheckoutService.checkout(String buyerId): CheckoutResponse`:
    1. đọc giỏ và tra cứu sản phẩm **ngoài transaction**;
    2. giỏ rỗng thì trả `422`, thiếu sản phẩm thì `422` (thông báo như hiện nay);
    3. gom theo shop, rồi trong **một transaction**: mỗi shop một `Order`, gọi `sagaCommands.reserveStock(order)` và `orderEvents.publish(order, "OrderPlaced")`.

    Response giữ dạng `{checkoutId, orders[{orderId, shopId, status, cancelReason, total}]}`, status `200`.
  - API đọc:
    - `GET /api/orders` và `GET /api/orders/{id}`: response như cũ, thêm `shopName`, `paymentDeadline`, `paymentFailure`;
    - `GET /api/seller/shops/{shopId}/orders?status=`: lọc theo `shopId` và `sellerId = CurrentUser.id()`; người không phải chủ shop nhận trang rỗng;
    - `POST /api/orders/{id}/confirm`: chỉ khi `sellerId` khớp, nếu không thì `404`. Chuyển `PAID → SELLER_CONFIRMED` và phát `OrderSellerConfirmed`.
  - Security:
    - buyer: `POST /api/checkout`, `GET /api/orders/**`, `POST /api/orders/*/pay`, `POST /api/orders/*/cancel`;
    - seller: `POST /api/orders/*/confirm`, `GET /api/seller/**`;
    - công khai: `/actuator/health/**`, `GET /v3/api-docs/**`;
    - còn lại: `denyAll`.

- [ ] **Step 1: Viết test thất bại.** Tạo khung module trước để test biên dịch được.

```java
// CheckoutTests (WireMock: monolith + token endpoint; Postgres + Kafka thật)
@Test void checkout_twoShops_createsPendingOrdersWithSameCheckoutId_andSnapshotsShopSellerNamesAndPrices()
@Test void checkout_writesReserveStockAndOrderPlacedPerOrder()
    // outbox: 2× ReserveStock (inventory-commands, key orderId, lines), 2× OrderPlaced (order-events, buyerId, lines)
@Test void checkout_emptyCart_returns422()
@Test void checkout_productMissingFromCatalog_returns422AndCreatesNothing()
@Test void checkout_monolithDown_returns503AndCreatesNothing()      // fault CONNECTION_RESET
@Test void checkout_monolithSlow_returns503InUnder6Seconds()        // trễ 3 s > timeout 2 s, 2 lần thử
@Test void checkout_sendsServiceTokenToMonolith()
@Test void checkout_cartWith101Products_looksUpInChunks()           // 2 lời gọi /internal/products (100 + 1), 1 đơn
@Test void checkout_secondOrderFailsToSave_createsNoOrderAndNoOutboxRow()
    // stub trả giá 0.00 cho sản phẩm của shop thứ hai → vi phạm ck_orders_total → 5xx, orders và outbox rỗng
@Disabled("Known issue: scenario K3, phase 5 idempotency key")
@Test void checkoutTwiceAtOnce_createsOrdersOnce()                  // thay test K3 đang tắt ở monolith (ConcurrentCheckoutTests)
// OrderApiTests (chuyển từ monolith, sửa cho field mới)
@Test void list_returnsOnlyMyOrdersNewestFirst()
@Test void get_someoneElsesOrder_returns404()
@Test void get_includesShopNameDeadlineAndFailure()
// SellerOrderApiTests
@Test void sellerList_filtersBySellerSnapshotAndStatus()
@Test void sellerList_ofSomeoneElsesShop_returnsEmptyPage()
@Test void confirm_paidOrderByOwner_movesToSellerConfirmed_andPublishesOrderSellerConfirmed()
@Test void confirm_byAnotherSeller_returns404()
@Test void confirm_unknownOrder_returns404()
@Test void confirm_reservedOrder_returns409()
// OrderTests (domain, không Spring): total = tổng các dòng; confirmBySeller ngoài PAID → ConflictException
```
- [ ] **Step 2: Chạy** `./mvnw -B -pl order-service -am test`. Expected: FAIL.
- [ ] **Step 3: Cài đặt.** Chép `Order`, `OrderLine`, `OrderService`, các controller, DTO, `ResilientCalls`, cấu hình client credentials và Resilience4j từ monolith, rồi sửa theo Interfaces. **Chưa xoá** code trong monolith; Task 9 làm việc đó.
- [ ] **Step 4: Chạy lại.** Expected: PASS.
- [ ] **Step 5: Commit:** `feat(order): order service with asynchronous checkout written to the outbox`

---

### Task 5: `inventory-service` nhận lệnh qua Kafka

**Files:**
- Create: `inventory-service/src/main/java/com/marketplace/inventory/{InventoryCommandListener,ReservationExpiry,MessagingConfig}.java`, `V4__create_messaging_tables.sql`
- Modify: `ReservationService.java`, `InventoryDtos.java` (bỏ phần reserve), `SecurityConfig.java` (bỏ `/internal/**`), `inventory-service/pom.xml` (+ kafka), `application.yml`
- Delete: `ReservationController.java`, `ReservationApiTests.java`
- Test: `InventoryCommandTests.java` (mới), `ReservationServiceTests.java` và `ConcurrentReserveTests.java` (sửa: gọi service bên trong `TransactionTemplate`), `TestcontainersConfiguration.java` (+ Kafka)

**Interfaces:**
- Consumes: Task 1–2.
- Produces:
  - `ReservationService`:
    - `ReservationResult reserve(UUID orderId, List<ReservationLine> lines)`, `void commit(UUID orderId)`, `void release(UUID orderId)` giờ **chạy trong transaction của bên gọi** (`@Transactional(propagation = MANDATORY)`); bỏ vòng thử lại bên trong;
    - logic `released_orders`, thứ tự khoá và kết quả `Insufficient` giữ nguyên;
    - reserve cho đơn đã có trong `released_orders` thì không giữ gì, ghi WARN, trả `Released` (biến thể mới của `ReservationResult`);
    - commit khi reservation đã bị trả về kho thì ghi ERROR `"Order {} committed after its reservation was released; reconcile manually"` và không đổi tồn kho.
  - `InventoryCommandListener`: `@KafkaListener(topics = INVENTORY_COMMANDS, groupId = "inventory-service")`.
    - Đọc các record riêng `ReserveStock(UUID orderId, List<Line> lines)`, `CommitStock(UUID orderId)`, `ReleaseStock(UUID orderId)`. Thiếu `orderId`, `lines` rỗng hoặc `quantity < 1` thì ném `InvalidMessageException`.
    - Loại `ReserveStock`:
      - tối đa **4 lần**, mỗi lần một `idempotentConsumer.process(...)` riêng, gặp `OptimisticLockingFailureException` thì thử lại;
      - mỗi lần thành công ghi vào outbox: `Reserved` thì `StockReserved{orderId}`, `Insufficient` thì `StockReservationFailed{orderId, reason:"OUT_OF_STOCK", shortOf}`, `Released` thì không trả lời;
      - hết 4 lần thì để exception đi ra ngoài: nó là lỗi tạm thời, nên Kafka thử lại.
    - `CommitStock`, `ReleaseStock` thì không trả lời.
    - Loại khác thì bỏ qua.
  - `ReservationExpiry.releaseExpired(): int`:
    - `@Scheduled(fixedDelayString = "${marketplace.inventory.expiry-check-interval:1h}")`;
    - trả về kho các reservation `RESERVED` có `created_at < now - ${marketplace.inventory.reservation-ttl:24h}`;
    - mỗi đơn một transaction, ghi WARN.
  - `MessagingConfig`: `@Import({OutboxConfiguration.class, ConsumerConfiguration.class})`, cùng bean `Topics.published(INVENTORY_EVENTS)` và `Topics.consumed(INVENTORY_COMMANDS)`.

- [ ] **Step 1: Viết test thất bại.**

```java
// InventoryCommandTests (gửi lệnh bằng KafkaTemplate có header; đọc trả lời trên inventory-events)
@Test void reserveStock_enough_reservesAndRepliesStockReserved()
@Test void reserveStock_short_repliesStockReservationFailedWithShortOf_andHoldsNothing()
@Test void reserveStock_sameMessageTwice_reservesOnceAndRepliesOnce()
@Test void reserveStock_sameOrderWithNewMessageId_reservesOnce()          // tồn kho chỉ bị giữ 1 lần
@Test void commitStock_turnsReservationIntoSale()
@Test void commitStock_databaseDown_isRetriedUntilCommitted()             // M2: pause Postgres → gửi CommitStock → unpause → reserved giảm, DLT rỗng
@Test void releaseStock_returnsStockAndIsIdempotent()
@Test void releaseStock_databaseDown_isRetriedUntilReleased()             // M3
@Test void commandForUnknownOrder_isIgnored()                             // Commit/Release cho orderId lạ → không lỗi, không DLT
@Test void malformedCommand_goesToDlt()                                   // ReserveStock thiếu lines
// ReservationServiceTests (thêm)
@Test void releaseExpired_releasesOnlyReservationsOlderThanTtl()
@Test void commitAfterTtlRelease_changesNothing()
```
- [ ] **Step 2: Chạy** `./mvnw -B -pl inventory-service -am test`. Expected: FAIL.
- [ ] **Step 3: Cài đặt.**
- [ ] **Step 4: Chạy lại.** Expected: PASS, gồm `ConcurrentReserveTests` (không bán vượt).
- [ ] **Step 5: Commit:** `feat(inventory): take reserve, commit and release commands from Kafka`

---

### Task 6: `order-service`: Saga giữ hàng, hạn chót và người mua huỷ

**Files:**
- Create: `InventoryReplyListener.java`, `PaymentDeadlineJob.java`
- Modify: `Order.java`, `OrderService.java`, `OrderController.java`, `application.yml`
- Test: `ReservationSagaTests.java`, `PaymentDeadlineTests.java`, `BuyerCancelTests.java`

**Interfaces:**
- Consumes: `SagaCommands`, `OrderEvents` (Task 4); trả lời của Inventory (Task 5).
- Produces:
  - Các phương thức mới của `Order` (sai trạng thái thì ném `ConflictException`):
    - `markReserved(Instant paymentDeadline)`: `PENDING → RESERVED`;
    - `cancel(CancelReason reason)`: hợp lệ từ `PENDING` (chỉ với `OUT_OF_STOCK`) và `RESERVED`;
    - `boolean isPaymentOverdue(Instant now)`.
  - `InventoryReplyListener`: `@KafkaListener(topics = INVENTORY_EVENTS, groupId = "order-service")`, xử lý trong `IdempotentConsumer.process`:
    - `StockReserved{orderId}`: nếu đơn đang `PENDING` thì gọi `markReserved(now + ${marketplace.order.payment-deadline:15m})` và phát `OrderReserved`;
    - `StockReservationFailed{orderId, reason, shortOf}`: nếu đơn đang `PENDING` thì gọi `cancel(OUT_OF_STOCK)` và phát `OrderCancelled`;
    - trạng thái khác thì log INFO rồi bỏ qua; `orderId` không tồn tại thì WARN rồi bỏ qua.
  - `PaymentDeadlineJob.expireOverdue(): int`:
    - `@Scheduled(fixedDelayString = "${marketplace.order.deadline-check-interval:5s}")`;
    - chọn tối đa 100 id đơn `RESERVED` có `payment_deadline <= now()`;
    - mỗi đơn một transaction: đọc lại; nếu vẫn `RESERVED` và đã quá hạn thì `cancel(PAYMENT_EXPIRED)`, `releaseStock`, phát `OrderCancelled`;
    - gặp `OptimisticLockingFailureException` thì bỏ qua đơn đó.
  - `POST /api/orders/{id}/cancel` gọi `OrderService.cancelByBuyer(UUID id, String buyerId): OrderResponse`:
    - `RESERVED`: chuyển `CANCELLED(BUYER_CANCELLED)`, `releaseStock`, phát `OrderCancelled`, trả `200`;
    - đã `CANCELLED(BUYER_CANCELLED)`: trả `200`, không đổi gì;
    - trạng thái khác: `409`;
    - đơn của người khác hoặc không có: `404`.

- [ ] **Step 1: Viết test thất bại.** Trả lời của Inventory được gửi thẳng lên `inventory-events`.

```java
// ReservationSagaTests
@Test void stockReserved_movesPendingToReserved_deadline15MinutesAhead_andPublishesOrderReserved()
@Test void stockReservationFailed_cancelsAsOutOfStock_andPublishesOrderCancelled()
@Test void stockReserved_sameMessageTwice_appliedOnce()
@Test void stockReserved_newMessageIdForReservedOrder_leavesDeadlineUnchanged()
@Test void stockReserved_forCancelledOrder_isIgnored()
@Test void resultForUnknownOrder_isIgnored()                        // không lỗi, không DLT
@Test void repliesPublishedWhileListenerStopped_areProcessedAfterRestart()
    // M4: KafkaListenerEndpointRegistry.stop() → gửi StockReserved → start() → đơn RESERVED
// PaymentDeadlineTests (đặt payment_deadline về quá khứ bằng JdbcTemplate, gọi expireOverdue() trực tiếp)
@Test void overdueReservedOrder_isCancelledAsPaymentExpired_andReleaseStockWritten()   // M3
@Test void reservedOrderBeforeDeadline_isUntouched()
// BuyerCancelTests
@Test void cancel_reserved_cancelsAsBuyerCancelled_andWritesReleaseStock()
@Test void cancel_twice_secondReturns200AndWritesNothingMore()
@Test void cancel_pending_returns409()
@Test void cancel_someoneElsesOrder_returns404()
```
- [ ] **Step 2: Chạy** `./mvnw -B -pl order-service -am test -Dtest='ReservationSagaTests,PaymentDeadlineTests,BuyerCancelTests'`. Expected: FAIL.
- [ ] **Step 3: Cài đặt.**
- [ ] **Step 4: Chạy** `./mvnw -B -pl order-service -am verify`. Expected: PASS.
- [ ] **Step 5: Commit:** `feat(order): reservation saga, payment deadline and buyer cancellation`

---

### Task 7: `payment-service` theo lần thử, nhận lệnh qua Kafka

**Files:**
- Create: `PaymentAttempt.java`, `PaymentAttemptRepository.java`, `ChargeCommandListener.java`, `AttemptRunner.java`, `Wallet.java`, `WalletAnswer.java`, `FakeWallet.java`, `MessagingConfig.java`, `V2__payment_attempts_and_messaging.sql`
- Modify: `payment-service/pom.xml` (+ kafka; − resource server), `application.yml`
- Delete: `Payment`, `PaymentRepository`, `PaymentController`, `PaymentDtos`, `PaymentService`, `PaymentResult`, `FakePaymentGateway`, `PaymentProperties`, `SecurityConfig`, cùng test của chúng
- Test: `PaymentAttemptTests.java`, `TestcontainersConfiguration.java` (+ Kafka)

**Interfaces:**
- Consumes: Task 1–2.
- Produces:
  - Migration `V2`: `DROP TABLE payments`; tạo `payment_attempts`, `outbox`, `processed_messages`. Bảng `payment_attempts`:

```sql
CREATE TABLE payment_attempts (
    id             UUID          PRIMARY KEY,               -- attemptId = merchantTxnId
    order_id       UUID          NOT NULL,
    buyer_id       VARCHAR(64)   NOT NULL,
    amount         NUMERIC(19,2) NOT NULL CONSTRAINT ck_attempt_amount CHECK (amount > 0),
    status         VARCHAR(16)   NOT NULL,                  -- PENDING | SUCCEEDED | FAILED (4b thêm NEEDS_REVIEW)
    failure_reason VARCHAR(64),
    tries          INT           NOT NULL DEFAULT 0,
    next_try_at    TIMESTAMPTZ   NOT NULL,
    created_at     TIMESTAMPTZ   NOT NULL,
    updated_at     TIMESTAMPTZ   NOT NULL
);
CREATE INDEX idx_attempts_due ON payment_attempts (next_try_at) WHERE status = 'PENDING';
```
  - `interface Wallet { WalletAnswer debit(String buyerId, UUID merchantTxnId, BigDecimal amount); }` và `sealed interface WalletAnswer permits Succeeded, InsufficientFunds`. 4b thêm `NoAnswer`, `Rejected`.
  - `FakeWallet implements Wallet` là `@Component`: `amount > 10000.00` thì `InsufficientFunds`, còn lại `Succeeded`.
  - `ChargeCommandListener`: `@KafkaListener(topics = PAYMENT_COMMANDS, groupId = "payment-service")`.
    - Đọc `ChargePayment(UUID attemptId, UUID orderId, String buyerId, BigDecimal amount)`; thiếu field hoặc `amount ≤ 0` thì ném `InvalidMessageException`.
    - Trong `process`: nếu `attemptId` đã có thì không làm gì; nếu chưa thì ghi lần thử `PENDING` với `next_try_at = now()`.
    - Listener **không gọi** ví.
  - `AttemptRunner.runDue(): int`, `@Scheduled(fixedDelayString = "${marketplace.payment.poll-interval:500ms}")`:
    1. **Giữ chỗ:** trong một transaction ngắn,

       ```sql
       UPDATE payment_attempts SET next_try_at = now() + :lease, tries = tries + 1
       WHERE id IN (SELECT id FROM payment_attempts
                    WHERE status = 'PENDING' AND next_try_at <= now()
                    ORDER BY next_try_at LIMIT 20 FOR UPDATE SKIP LOCKED)
       RETURNING *
       ```

       với `lease = ${marketplace.payment.claim-lease:60s}`.
    2. **Gọi ví** cho từng lần thử đã giữ chỗ, ngoài transaction.
    3. **Ghi kết quả** trong một transaction cho mỗi lần thử:
       - `Succeeded`: chuyển `SUCCEEDED`, outbox `PaymentSucceeded{attemptId, orderId}`;
       - `InsufficientFunds`: chuyển `FAILED`, `failure_reason = "INSUFFICIENT_FUNDS"`, outbox `PaymentFailed{attemptId, orderId, reason}`.

       Cả hai ghi lên `payment-events`, key là `orderId`.

    Runner chết giữa chừng thì hết hạn giữ chỗ, lần thử được gọi lại với **cùng** `attemptId`.
  - `MessagingConfig`: `@Import({OutboxConfiguration.class, ConsumerConfiguration.class})`, cùng bean `Topics.published(PAYMENT_EVENTS)` và `Topics.consumed(PAYMENT_COMMANDS)`.

- [ ] **Step 1: Viết test thất bại.** Dùng `@MockitoSpyBean FakeWallet` để đếm số lần gọi ví.

```java
@Test void chargePayment_recordsPendingAttempt_withoutCallingTheWallet()   // poll-interval rất dài trong test này
@Test void dueAttempt_succeeds_andPublishesPaymentSucceeded()
@Test void dueAttempt_over10000_failsWithInsufficientFunds_andPublishesPaymentFailed()
@Test void sameAttemptIdUnderNewMessageId_chargesOnce()                    // wallet.debit gọi 1 lần
@Test void sameMessageTwice_recordsOnce()
@Test void attemptWhoseLeaseExpired_isCalledAgainWithTheSameAttemptId()   // dòng PENDING, next_try_at quá khứ, tries=1 → runDue gọi debit cùng id
@Test void malformedCommand_goesToDlt()
```
- [ ] **Step 2: Chạy** `./mvnw -B -pl payment-service -am test`. Expected: FAIL.
- [ ] **Step 3: Cài đặt, xoá code cũ.**
- [ ] **Step 4: Chạy lại.** Expected: PASS.
- [ ] **Step 5: Commit:** `feat(payment): payment attempts taken from Kafka and charged by a runner`

---

### Task 8: `order-service`: thanh toán

**Files:**
- Create: `PaymentResultListener.java`
- Modify: `Order.java`, `OrderService.java`, `OrderController.java`, `PaymentDeadlineJob.java` (không đổi logic; chỉ thêm test)
- Test: `PaymentSagaTests.java`, `PaymentDeadlineTests.java` (thêm)

**Interfaces:**
- Consumes: `SagaCommands.chargePayment/commitStock/releaseStock`, `OrderEvents` (Task 4); `Order.cancel`, `PaymentDeadlineJob` (Task 6); kết quả của Payment (Task 7).
- Produces:
  - Các phương thức mới của `Order`:
    - `startPayment(UUID attemptId)`: `RESERVED → PAYING`, đặt `paymentAttemptId`;
    - `boolean isCurrentAttempt(UUID attemptId)`;
    - `paymentSucceeded()`: `PAYING → PAID`;
    - `paymentFailed(String reason, Instant now)`: `PAYING → RESERVED` kèm `paymentFailure = reason` nếu `now < paymentDeadline`; nếu không thì `CANCELLED(PAYMENT_EXPIRED)`.
  - `POST /api/orders/{id}/pay` gọi `OrderService.pay(UUID id, String buyerId): OrderResponse`, trả `202`:
    - `RESERVED` và `now < paymentDeadline`: `startPayment(UUID.randomUUID())`, `chargePayment`, phát `OrderPaymentStarted`;
    - đang `PAYING`: trả nguyên đơn, không ghi gì;
    - `RESERVED` đã quá hạn: `409 "The payment deadline has passed"`;
    - trạng thái khác: `409`; đơn của người khác: `404`.

    Thua tranh chấp `version` thì đọc lại: nếu đơn đã `PAYING` thì trả `202`, nếu không thì `409`.
  - `PaymentResultListener`: `@KafkaListener(topics = PAYMENT_EVENTS, groupId = "order-service")`. Bỏ qua (log INFO) khi đơn không `PAYING` hoặc `!isCurrentAttempt`; bỏ qua (log WARN) khi `orderId` không tồn tại.
    - `PaymentSucceeded{attemptId, orderId}`: `paymentSucceeded()`, `commitStock`, phát `OrderPaid`;
    - `PaymentFailed{attemptId, orderId, reason}`: `paymentFailed(reason, now)`. Còn hạn thì phát `OrderPaymentFailed`; quá hạn thì `releaseStock` và phát `OrderCancelled`.

- [ ] **Step 1: Viết test thất bại.**

```java
// PaymentSagaTests
@Test void pay_reserved_returns202_movesToPaying_writesChargePaymentAndOrderPaymentStarted()
@Test void payTwice_startsOneAttempt()                                  // K3 (một phần): 1 dòng ChargePayment
@Test void payTwiceConcurrently_startsOneAttempt_bothGet202()
@Test void pay_afterDeadline_returns409_andWritesNothing()
@Test void pay_pendingOrder_returns409()
@Test void pay_someoneElsesOrder_returns404()
@Test void paymentSucceeded_movesToPaid_andWritesCommitStockInTheSameTransaction()   // M2
@Test void paymentFailed_beforeDeadline_returnsToReservedWithFailure_andPublishesOrderPaymentFailed()
@Test void paymentFailed_afterDeadline_cancelsAsExpired_andWritesReleaseStock()      // M3
@Test void stalePaymentResult_isIgnored()        // K6: PaymentFailed của attemptId cũ trong khi đơn PAYING với attempt mới → vẫn PAYING
@Test void paymentSucceeded_twice_writesOneCommitStock()                // K6
// PaymentDeadlineTests (thêm)
@Test void paying_pastDeadline_isNeverCancelled_thenPaid()              // M1 phía Order: expireOverdue() không đụng PAYING; PaymentSucceeded → PAID
@Test void deadlineJob_racingWithPay_neverCancelsAPayingOrder()
    // deadline = now + 200 ms; 50 lần: một luồng pay, một luồng expireOverdue sau đúng hạn →
    // trạng thái cuối luôn là PAYING (pay thắng) hoặc CANCELLED mà KHÔNG có ChargePayment (job thắng)
```
- [ ] **Step 2: Chạy** `./mvnw -B -pl order-service -am test -Dtest='PaymentSagaTests,PaymentDeadlineTests'`. Expected: FAIL.
- [ ] **Step 3: Cài đặt.**
- [ ] **Step 4: Chạy** `./mvnw -B -pl order-service -am verify`. Expected: PASS.
- [ ] **Step 5: Commit:** `feat(order): buyer-started payment attempts and payment results`

---

### Task 9: Bỏ Order khỏi monolith; client Keycloak; gateway

**Files:**
- Delete: `monolith/src/main/java/com/marketplace/order/**`, `monolith/src/test/java/com/marketplace/order/**`
- Create: `monolith/src/main/resources/db/migration/V12__drop_orders.sql`, `gateway/src/main/java/com/marketplace/gateway/RouteProxy.java` (thay `InventoryProxy`)
- Modify:
  - monolith: `monolith/pom.xml` (bỏ Resilience4j, OAuth2 client, `restclient`, WireMock), `monolith/src/main/resources/application.yml` (bỏ `serviceclient`, `client`, `resilience4j`, `marketplace.resilience`; `management…include: health`), `common/security/SecurityConfig.java` của monolith (bỏ các rule của order và `circuitbreakers`);
  - `keycloak/marketplace-realm.json`;
  - gateway: `Routes.java`, `FallbackController.java`, `application.yml`.
- Test: `ModularityTests` (giữ), `gateway/src/test/java/com/marketplace/gateway/{GatewayRoutingTests,GatewayWithoutBreakerTests}.java`

**Interfaces:**
- Produces:
  - `V12`: `DROP TABLE order_lines, orders;`.
  - Keycloak:
    - thêm confidential client `marketplace-order` (secret `order-dev-secret`, `serviceAccountsEnabled`), user `service-account-marketplace-order` có vai trò realm `service`;
    - xoá client `marketplace-monolith` cùng user service account của nó.
  - Gateway:
    - `RouteProxy(String name, Duration connectTimeout, Duration readTimeout)` là bộ proxy có HTTP client riêng, dùng cho route `inventory` và `order` (chính là `InventoryProxy` được tổng quát hoá);
    - route `order` khai báo **trước** route monolith:
      - path `/api/checkout`, `/api/orders`, `/api/orders/**`, `/api/seller/shops/*/orders`;
      - `marketplace.gateway.order.url: ${ORDER_URL:http://localhost:8084}`, `read-timeout: ${GATEWAY_ORDER_TIMEOUT:10s}`, `breaker-enabled: ${GATEWAY_BREAKER_ENABLED:true}`;
      - breaker `order` chỉ đếm `502`, `504` và lỗi kết nối hay timeout, **không đếm `503`**;
      - fallback `/fallback/order` trả `503 "The order service is not responding"`;
    - route monolith hạ timeout mặc định: `GATEWAY_MONOLITH_TIMEOUT:10s`;
    - thêm `/v3/api-docs/order` và mục `order` trong `springdoc.swagger-ui.urls`.

- [ ] **Step 1: Viết test thất bại** (gateway; thêm WireMock `order` với `baseUrlProperties = "ORDER_URL"`):

```java
@Test void orderPaths_goToOrderService()                // /api/checkout, /api/orders, /api/orders/{id}/pay, /api/seller/shops/{id}/orders
@Test void otherSellerShopPaths_stillGoToMonolith()     // /api/seller/shops, /api/seller/shops/{id}
@Test void order503s_doNotOpenTheBreaker()              // 10× 503 trên /api/checkout → /api/orders/{id} vẫn được chuyển tiếp, 200
@Test void orderTimeouts_openTheBreaker_thenFallback503IsFast()
@Test void orderApiDocs_areProxied()
```
- [ ] **Step 2: Chạy** `./mvnw -B -pl gateway -am test`. Expected: FAIL.
- [ ] **Step 3: Cài đặt gateway.** Sau đó xoá Order khỏi monolith, thêm migration và sửa Keycloak.
- [ ] **Step 4: Chạy** `./mvnw -B verify` trên toàn repo. Expected: PASS. `ModularityTests` chỉ còn catalog, cart và common.
- [ ] **Step 5: Commit:** `refactor: route orders to the order service and remove the order module from the monolith`

---

### Task 10: Web: thanh toán, huỷ đơn, hạn chót

**Files:**
- Modify: `web/src/main/java/com/marketplace/web/api/{OrderLabels,MarketplaceApi,ApiDtos}.java`, `buyer/OrderPageController.java`, `seller/SellerOrderController.java`; `templates/buyer/{order,orders,checkout-result}.html`, `templates/seller/orders.html`
- Test: `web/src/test/java/com/marketplace/web/{api/OrderLabelsTests,buyer/OrderPageTests,seller/SellerOrderPageTests}.java`

**Interfaces:**
- Consumes: `POST /api/orders/{id}/pay` (`202`), `POST /api/orders/{id}/cancel` (`200`), các field `shopName`, `paymentDeadline`, `paymentFailure` (Task 4, 6, 8).
- Produces:
  - `OrderLabels`:

    | Trạng thái | Nhãn |
    |---|---|
    | `PENDING` | Đang giữ hàng |
    | `RESERVED` | Chờ thanh toán |
    | `PAYING` | Đang thanh toán |
    | `PAID` | Đã thanh toán |
    | `SELLER_CONFIRMED` | Đã chuẩn bị hàng |
    | `CANCELLED` | Đã huỷ |

    Lý do huỷ: `OUT_OF_STOCK` "Hết hàng", `PAYMENT_EXPIRED` "Quá hạn thanh toán", `BUYER_CANCELLED` "Bạn đã huỷ đơn". Nhãn lỗi thanh toán: `INSUFFICIENT_FUNDS` "ví không đủ tiền". Xoá các nhãn cũ. `inProgress` trả `true` cho `PENDING`, `RESERVED`, `PAYING`.
  - `MarketplaceApi`: thêm `OrderView pay(UUID id)` và `OrderView cancel(UUID id)`.
  - `OrderPageController`: thêm `POST /orders/{id}/pay` và `POST /orders/{id}/cancel`. Gọi bằng HTMX, trả lại fragment trạng thái. Lỗi `409` hiện thông báo của API trong fragment alert.
  - `order.html`:
    - tên shop lấy từ `order.shopName`, controller không gọi Catalog nữa;
    - khi `RESERVED`: nút "Thanh toán", nút "Huỷ đơn", và `<span data-deadline="{paymentDeadline ISO-8601 instant}">` đếm ngược "còn mm:ss để thanh toán" bằng vài dòng JavaScript trong trang. Hết giờ thì ẩn các nút và hiện "Đã quá hạn thanh toán";
    - khi `RESERVED` và có `paymentFailure`: hiện "Lần thanh toán trước không thành công: {nhãn}";
    - khi `PAYING`: hiện "Đang thanh toán…", không có nút.
  - Trang kết quả checkout hiện các đơn `PENDING` và tự hỏi lại trạng thái.
  - Bộ lọc của người bán thêm `RESERVED` và `PAYING`.

- [ ] **Step 1: Viết test thất bại.**

```java
// OrderLabelsTests: nhãn mới; inProgress(PENDING|RESERVED|PAYING) true, PAID false
// OrderPageTests (MockApiServer)
@Test void reservedOrder_showsPayAndCancelButtons()
@Test void reservedOrder_rendersDeadlineAsIsoInstant()           // data-deadline="2026-12-09T08:15:00Z" từ API trả cùng giá trị
@Test void reservedOrderWithFailure_showsLastFailure()            // "ví không đủ tiền"
@Test void payingOrder_showsNoButtons()
@Test void pay_callsApiAndShowsPaying()
@Test void pay_api409_showsTheApiMessage()
@Test void cancel_callsApiAndShowsCancelled()
@Test void orderPage_takesShopNameFromTheOrder()                  // MockApiServer không có /api/shops/{id} mà trang vẫn 200
// SellerOrderPageTests
@Test void filterOffersReservedAndPaying()
```
- [ ] **Step 2: Chạy** `./mvnw -B -pl web test`. Expected: FAIL.
- [ ] **Step 3: Cài đặt.**
- [ ] **Step 4: Chạy lại.** Expected: PASS.
- [ ] **Step 5: Commit:** `feat(web): pay and cancel orders before the payment deadline`

---

### Task 11: Compose, CI, smoke và seed

**Files:**
- Modify: `compose.yaml`, `postgres/init/01-databases.sh` (+ `create_database orders "${ORDERS_DB_PASSWORD:-orders}"`), `toxiproxy/toxiproxy.json` (bỏ `payment`), `scripts/{lib.sh,smoke.sh,seed-demo.sh}`, `http/checkout.http`, `.github/workflows/ci.yml` (chỉ khi cần), `Dockerfile` (nếu Task 4 chưa sửa)

**Interfaces:**
- Produces:
  - Service `kafka` trong Compose:
    - image `apache/kafka:<tag của Task 1>`, mem_limit 768m;
    - các biến môi trường:

      ```
      KAFKA_NODE_ID: 1
      KAFKA_PROCESS_ROLES: broker,controller
      KAFKA_LISTENERS: INTERNAL://:9092,EXTERNAL://:9094,CONTROLLER://:9093
      KAFKA_ADVERTISED_LISTENERS: INTERNAL://kafka:9092,EXTERNAL://localhost:9094
      KAFKA_LISTENER_SECURITY_PROTOCOL_MAP: INTERNAL:PLAINTEXT,EXTERNAL:PLAINTEXT,CONTROLLER:PLAINTEXT
      KAFKA_INTER_BROKER_LISTENER_NAME: INTERNAL
      KAFKA_CONTROLLER_LISTENER_NAMES: CONTROLLER
      KAFKA_CONTROLLER_QUORUM_VOTERS: 1@localhost:9093
      KAFKA_OFFSETS_TOPIC_REPLICATION_FACTOR: 1
      KAFKA_TRANSACTION_STATE_LOG_REPLICATION_FACTOR: 1
      KAFKA_TRANSACTION_STATE_LOG_MIN_ISR: 1
      KAFKA_AUTO_CREATE_TOPICS_ENABLE: "false"
      KAFKA_HEAP_OPTS: -Xmx384m -Xms384m
      ```

      Kiểm tra lại tên các biến với tài liệu của image;
    - volume `kafkadata` mount vào thư mục log của broker (`KAFKA_LOG_DIRS`). Kiểm tra user của container có quyền ghi;
    - healthcheck dùng `/opt/kafka/bin/kafka-broker-api-versions.sh --bootstrap-server localhost:9092`;
    - cổng `9094:9094`.
  - Service `order` trong Compose:
    - cổng 8084, mem_limit 384m;
    - các biến môi trường:

      | Biến | Giá trị |
      |---|---|
      | `SPRING_DATASOURCE_URL` | `jdbc:postgresql://postgres:5432/orders` |
      | `ORDERS_DB_PASSWORD` | |
      | `KEYCLOAK_JWKS` | |
      | `KEYCLOAK_TOKEN_URI` | |
      | `MONOLITH_URL` | `http://monolith:8090` |
      | `KAFKA_BOOTSTRAP_SERVERS` | `kafka:9092` |
      | `ORDER_PAYMENT_DEADLINE` | `${ORDER_PAYMENT_DEADLINE:-15m}` |
      | `OUTBOX_POLL_INTERVAL` | `${OUTBOX_POLL_INTERVAL:-200ms}` |
    - `depends_on`: postgres và kafka healthy, keycloak healthy.
  - Các service còn lại:
    - monolith, inventory, payment: thêm `KAFKA_BOOTSTRAP_SERVERS: kafka:9092` và `depends_on: kafka (service_healthy)`;
    - monolith: bỏ các biến `INVENTORY_URL`, `PAYMENT_URL`, `INVENTORY_READ_TIMEOUT`, `MARKETPLACE_RESILIENCE_ENABLED`;
    - payment: bỏ `KEYCLOAK_JWKS`;
    - gateway: thêm `ORDER_URL: http://order:8084`, `GATEWAY_ORDER_TIMEOUT`, `depends_on: order`.
  - `lib.sh`:
    - `wait_status ORDER_ID STATUS TOKEN [TIMEOUT_SECONDS=30]`: hỏi `GET /api/orders/{id}` mỗi 0,5 s; đúng trạng thái thì trả 0, hết giờ thì `fail` kèm trạng thái cuối;
    - `wait_cart_empty_of PRODUCT_ID TOKEN [TIMEOUT_SECONDS=10]`.
  - `smoke.sh`, viết lại theo spec mục 8, tiêu chí 1 của 4a, theo thứ tự:
    1. Nội bộ: `GET /internal/carts/x` qua gateway trả `404`; gọi thẳng monolith bằng token buyer trả `403`.
    2. Seller tạo shop A với sản phẩm 19.99 và shop B với sản phẩm 20000.00, mỗi sản phẩm tồn kho 5.
    3. Buyer thêm 2 cái A và 1 cái B, checkout: `200`, 2 đơn `PENDING`, cùng `checkoutId`. Chờ cả hai sang `RESERVED`. Chờ giỏ hết cả hai sản phẩm.
    4. Thanh toán đơn A: `202`, chờ `PAID`. Tồn kho A còn 3.
    5. Thanh toán đơn B: chờ quay về `RESERVED` với `paymentFailure == "INSUFFICIENT_FUNDS"`.
    6. Huỷ đơn B: `200`, `CANCELLED/BUYER_CANCELLED`. Chờ tồn kho B về lại 5.
    7. Seller xác nhận đơn A: `SELLER_CONFIRMED`.
    8. In `SMOKE OK`.
  - `seed-demo.sh`: sửa chú thích "fake card limit" thành "fake wallet limit (phase 4a)".
  - `http/checkout.http`: thêm request pay và cancel.

- [ ] **Step 1: Sửa script `smoke.sh` trước.** Chạy trên stack cũ phải FAIL.
- [ ] **Step 2: Sửa Compose, script khởi tạo Postgres và Toxiproxy.**
- [ ] **Step 3: Chạy** `docker compose down -v && docker compose up -d --build && bash scripts/smoke.sh && bash scripts/seed-demo.sh`. Expected: `SMOKE OK`, seed không lỗi. `docker compose ps` cho thấy mọi service healthy hoặc running.
- [ ] **Step 4: Kiểm tra trên web**, chạy tay: buyer1 đặt hàng, thấy "Chờ thanh toán" kèm đồng hồ đếm ngược; bấm "Thanh toán" thì sang "Đã thanh toán".
- [ ] **Step 5: Commit:** `build: run Kafka and the order service in compose; asynchronous smoke test`

---

### Task 12: Script kịch bản lỗi

**Files:**
- Create: `scripts/demo-outage-recovery.sh`, `scripts/k6-duplicate-replay.sh`
- Modify: `scripts/k5-slow-inventory.sh`, `scripts/k6/k5-slow-inventory.js`, `scripts/k6/checkout-baseline.js`, `scripts/demo-payment-timeout.sh`

**Interfaces:**
- Consumes: `lib.sh` (Task 11).
- Produces:
  - **`demo-outage-recovery.sh`** chạy bốn phần liên tiếp. Phần nào sai thì `fail`. Cuối cùng in `DEMO OK` kèm thời gian phục hồi của từng phần.
    1. `docker compose stop kafka`: checkout vẫn trả `200`, đơn ở `PENDING` sau 5 s. `start kafka`: đơn sang `RESERVED`. Kiểm tra topic vẫn còn bằng `kafka-topics.sh --list`.
    2. Checkout, rồi `docker compose kill order` ngay lập tức. Sau đó `start order`, chờ healthy: đơn sang `RESERVED`.
    3. `docker compose stop monolith`: đơn `RESERVED` có sẵn vẫn thanh toán được tới `PAID` và seller xác nhận được (gọi thẳng order-service qua gateway). Checkout trả `503`. Sau đó `start monolith`.
    4. `docker compose stop order`: `GET /api/products` trả `200`, `PUT /api/cart/items/…` trả `200`. Sau đó `start order`.
  - **`k6-duplicate-replay.sh`**:
    1. Chạy 3 đơn tới `SELLER_CONFIRMED`, 1 đơn bị huỷ, 1 đơn hết hàng.
    2. Chụp trạng thái: các đơn (`id`, `status`, `version`), tồn kho các sản phẩm, số dòng `payment_attempts`, số dòng outbox của mỗi service. Đọc bằng `psql` trong container postgres, như tiền lệ ở giai đoạn 3.
    3. `docker compose stop order inventory payment monolith`.
    4. Đưa offset về đầu: chạy `kafka-consumer-groups.sh --reset-offsets --to-earliest --execute` cho từng group trên các topic nó đọc.
    5. `start` lại, chờ healthy, chờ consumer lag về 0 (đọc bằng `kafka-consumer-groups.sh --describe`).
    6. Chụp trạng thái lần nữa, phải **y hệt** lần trước, rồi in `K6 OK`.
  - **`k5-slow-inventory.sh`**: chỉ còn chạy mức 3. Công tắc áp vào gateway. Trạng thái breaker lấy từ gateway (`/actuator/circuitbreakers` của gateway, inventory và order). Phần checkout trong tải trộn giờ trỏ `/api/checkout` của order-service. Kết quả ghi vào `scripts/k6/results/k5-level-3-phase-4.json`, không ghi đè số liệu của giai đoạn 3.
  - **`checkout-baseline.js`**, theo spec 9.3:
    - mỗi vòng: thêm sản phẩm, checkout (đo phần này), rồi chờ tới khi giỏ rỗng (không đo; hỏi lại tối đa 5 s);
    - kiểm tra mọi đơn trả về ở `PENDING`;
    - kết quả ghi vào `scripts/k6/results/checkout-baseline-phase-4.json`.
  - **`demo-payment-timeout.sh`**: ở 4a, in ra rằng kịch bản này chờ 4b (wallet-provider), rồi `exit 0`. Lý do: không còn proxy `payment` để làm chậm.

- [ ] **Step 1: Viết hai script mới và sửa các script cũ.**
- [ ] **Step 2: Chạy trên stack của Task 11:** `bash scripts/demo-outage-recovery.sh` và `bash scripts/k6-duplicate-replay.sh`. Expected: `DEMO OK`, `K6 OK`.
- [ ] **Step 3: Chạy** `bash scripts/k5-slow-inventory.sh 3` và `bash scripts/k6/run-baseline.sh`. Expected: hai file kết quả mới, không có threshold nào hỏng.
- [ ] **Step 4: Commit:** `test: outage recovery and duplicate replay scenarios for the saga`

---

### Task 13: Số liệu và tài liệu của mốc 4a

**Files:**
- Create: `docs/adr/0003-transactional-outbox.md`, `docs/adr/0004-split-order-in-phase-4.md`, `docs/journal/phase-4-event-driven-saga.md`
- Modify: `README.md`, `docs/superpowers/specs/2026-12-08-marketplace-microservices-design.md` (mục 9)

**Interfaces:**
- Consumes: kết quả của Task 12.
- Produces:
  - **Số liệu**, theo spec 9.3:
    - độ trễ checkout p50/p95/p99, so với giai đoạn 3 (66,7 / 120,8 / 174,3 ms). Throughput ghi riêng và ghi rõ là không so được;
    - thời gian từ `PENDING` tới `RESERVED` (p50, p95) lúc không tải và trong lần chạy baseline. Tính từ `order-events` bằng `OrderReserved.updatedAt − createdAt`: đọc topic bằng `kafka-console-consumer.sh --from-beginning` qua `jq`, hoặc viết một script nhỏ trong `scripts/`;
    - thời gian phục hồi in ra từ `demo-outage-recovery.sh`;
    - p95 của checkout ở K5 mức 3, giai đoạn 4 so với giai đoạn 3.
  - **ADR-003** (outbox tự viết):
    - bối cảnh: M1–M4;
    - quyết định: những gì 6.3.4 của thiết kế tổng và 6.3 của spec giai đoạn 4 đã chốt;
    - at-least-once và các chỗ có thể gửi trùng;
    - vì sao dùng `pg_try_advisory_xact_lock`;
    - mục "khi nào chuyển sang Debezium".
  - **ADR-004** (tách Order ở giai đoạn 4): 6.2.1 của thiết kế tổng, phần đối chiếu với production, mặt trái về đơn trùng, và lựa chọn đã cân nhắc (gộp Order với Cart).
  - **Journal**, phần "4a":
    - M2, M3, M4 trước và sau, mỗi trường hợp chỉ ra test và script chứng minh;
    - K6;
    - số liệu ở trên;
    - giới hạn đã biết: đơn trùng trong khoảng trễ của outbox; dòng giỏ vừa thêm lại có thể bị xoá; ví giả tạm thời; `processed_messages` không được dọn; message trong dead-letter topic phải xử lý tay;
    - cách xem dead-letter topic: `kafka-console-consumer.sh --topic <topic>-dlt --from-beginning --property print.headers=true`.
  - **README**:
    - sơ đồ container mới (mermaid) và luồng Saga của 4a;
    - bảng cổng, có Kafka;
    - cách chạy `demo-outage-recovery.sh` và `k6-duplicate-replay.sh`;
    - ghi chú `docker compose down -v` khi nâng từ giai đoạn 3;
    - dòng "Trạng thái".
  - **Thiết kế tổng mục 9:**
    - dòng giai đoạn 4 ghi "🔄 Đang làm — 4a xong";
    - bảng K1–K6: K6 "Đạt", K1 "Một phần", K3 "Một phần", K4 "Một phần" (Kafka hoặc Order chết thì vẫn phục hồi; Payment và ví ở 4b);
    - nợ đã trả: M2–M4; reservation TTL; lỗi "403 hoặc 404" khi xác nhận đơn; lỗi "500 giữa chừng" khi checkout; gateway chờ checkout 30 s;
    - nợ mới: các giới hạn ghi trong journal.

- [ ] **Step 1: Đo và ghi số liệu.**
- [ ] **Step 2: Viết ADR-003, ADR-004, phần 4a của journal, README, mục 9.**
- [ ] **Step 3: Kiểm tra** mọi link tương đối trong các file vừa sửa đều trỏ tới file có thật: `grep -o '](\.\./[^)]*)' …`, rồi `ls` từng đường dẫn.
- [ ] **Step 4: Commit:** `docs: phase 4a measurements, ADR-003, ADR-004, journal and README`
