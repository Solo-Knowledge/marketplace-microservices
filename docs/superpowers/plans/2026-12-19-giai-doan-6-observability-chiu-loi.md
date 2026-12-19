# Giai đoạn 6 — Observability và chịu lỗi Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Mở một trace là thấy cả hành trình của một đơn, nhìn dashboard là thấy K4 và K5, rồi dùng chính hai thứ đó để giải thích bốn số liệu còn bỏ ngỏ.

**Architecture:**
- Mỗi app gửi trace và metrics qua OTLP tới một container `grafana/otel-lgtm`, nằm trong profile `observability` và mặc định tắt.
- Ngữ cảnh trace được lưu cùng dữ liệu ở mọi chỗ công việc phải chờ: dòng outbox, đơn hàng, lần thử thanh toán, vận đơn. Job và request về sau tiếp tục trace đó.
- Gateway có breaker và timeout riêng cho Catalog và Cart.

**Tech Stack:** Java 25, Spring Boot 4.1.3 (`spring-boot-starter-opentelemetry`), Micrometer Tracing, Spring Kafka, Resilience4j 2.4.0, `grafana/otel-lgtm:0.44.0`, Docker Compose, bash + curl + jq, k6 2.4.0.

**Spec:** `docs/superpowers/specs/2026-12-19-giai-doan-6-observability-chiu-loi-design.md`

## Global Constraints

- **Phần làm dở đã được commit trên nhánh `phase-6`** (2026-12-19), cùng hai sửa lỗi ở Task 1 Step 1 và Step 3. Cả 11 module xanh. Những file ghi "Keep as drafted" nằm trong các commit đó; các task còn phải thêm test cho chúng. Mỗi task chỉ `git add` đúng file của mình.
- Telemetry không bao giờ làm hỏng nghiệp vụ: thiếu ngữ cảnh, ngữ cảnh hỏng hay collector chết đều không được gây lỗi.
- `TELEMETRY_ENABLED` mặc định `false`. `docker compose up` không có profile phải chạy như cũ.
- `spring.kafka.template.observation-enabled` giữ `false`: outbox tự đặt header `traceparent`.
- Migration đã commit là bất biến, kể cả ba migration mới của giai đoạn 6 (order `V7`, payment `V3`, shipping `V2`). Cần đổi thì thêm file mới.
- Cho tới khi Task 4 thêm cấu hình, starter dùng mặc định của Boot: metrics được gửi tới `localhost:4318` và log có thể có cảnh báo gửi thất bại. Không phát hành nhánh trước Task 4.
- Message chỉ được thêm field. Trace đi trong header Kafka, không vào payload.
- Đơn `PAYING` không bao giờ bị huỷ. Gọi HTTP ở ngoài transaction.
- Code, comment, tên test và commit viết bằng tiếng Anh. Tài liệu và chữ trên dashboard viết bằng tiếng Việt.
- Chỉ ghi số đã đo, kèm điều kiện đo.
- Chạy test luôn kèm `-am`. Cần Docker đang chạy.

| Biến | Mặc định | Nghĩa |
|---|---|---|
| `TELEMETRY_ENABLED` | `false` | Gửi trace và metrics |
| `TRACING_SAMPLING` | `1.0` | Tỉ lệ lấy mẫu |
| `OTLP_URL` | `http://localhost:4318` | Collector; trong Compose là `http://lgtm:4318` |
| `GATEWAY_CATALOG_TIMEOUT`, `GATEWAY_CART_TIMEOUT` | `2s`, `5s` | Timeout của hai route |

## Review Focus

- **Collector chết khi telemetry đang bật.** Kỳ vọng: nghiệp vụ không đổi, log không bị ngập. Kiểm tra ở Task 4, Step 7.
- **Dữ liệu cũ hoặc hỏng:** đơn, vận đơn, dòng outbox có trước giai đoạn 6 (ngữ cảnh `NULL`) hoặc JSON hỏng. Kỳ vọng: vẫn được xử lý, chỉ là không có trace. Test `unreadableContext_runsTheWorkUntraced` (Task 1) và `attemptWithoutTrace_isStillCharged` (Task 3).
- **Kafka chết rồi sống lại:** dòng outbox được gửi lại nhiều lần. Kỳ vọng: trace chỉ có một span cho mỗi message. Test `publishBatch_notAcknowledged_exportsNoSpan` (Task 1).
- **Người mua thanh toán ở một request khác, rất lâu sau checkout.** Kỳ vọng: lệnh trừ tiền thuộc trace của checkout. Test `pay_continuesTheTraceOfTheCheckout` (Task 3).
- **Catalog chết trong lúc người mua xem giỏ.** Cart trả `503` cho thao tác thêm hàng. Kỳ vọng: breaker của Cart vẫn đóng, giỏ vẫn mở được. Test `cart503s_doNotOpenTheBreaker` (Task 5).

## Cấu trúc file

```
common/…/tracing/TraceContexts, TracingConfiguration   lưu và nối ngữ cảnh trace (có sẵn, sửa)
common/…/messaging/Outbox*, KafkaErrorHandling         trace và metrics của message (có sẵn, thêm test)
common/…/security/ServiceToken                         token service có timeout (có sẵn, thêm test)
order-service/…/OrderMetrics                           metrics của Saga (có sẵn, thêm SLO và test)
payment-service/…/PaymentMetrics                       mới
gateway/…/Routes, FallbackController, application.yml  breaker cho Catalog và Cart
*/src/main/resources/application.yml                   khối management giống nhau ở mười app
observability/dashboards.yaml                          khai báo nơi nạp dashboard
observability/dashboards/orders.json, services.json    hai dashboard
scripts/trace-order.sh, scripts/check-dashboards.sh    kiểm tra tự động
docs/adr/0008-traces-across-database-waits.md
docs/journal/phase-6-observability-and-resilience.md
docs/images/phase-6-*.png
```

---

## Mốc 6a — Trace

### Task 1: Trace đi qua outbox

**Files:**
- Modify: `common/pom.xml`, `common/src/main/java/com/marketplace/common/tracing/TraceContexts.java`, `common/src/main/java/com/marketplace/common/messaging/OutboxConfiguration.java`
- Keep as drafted: `Outbox`, `OutboxPublisher`, `OutboxMetrics`, `KafkaErrorHandling`, `TracingConfiguration`
- Test: `common/src/test/java/com/marketplace/common/tracing/TraceContextsTests.java` (mới), `OutboxTests.java`, `ConsumerTests.java`

**Interfaces:**
- Produces (class `TraceContexts`):
  - `@Nullable String current()`
  - `@Nullable String continuing(@Nullable String stored)`: ngữ cảnh hiện tại nếu cùng trace với `stored`, nếu không thì trả `stored`
  - `void continueIn(@Nullable String stored, String spanName, Runnable work)`
  - `@Nullable Span startSpan(@Nullable String stored, String name, Span.@Nullable Kind kind, @Nullable Instant startedAt)`
  - `@Nullable String traceparent(Span span)`, `void tagCurrent(String key, String value)`
- Produces: `Outbox.append(topic, key, type, payload)` dùng trace hiện tại; bản năm tham số nhận thêm `@Nullable String traceContext`.

- [x] **Step 1: Sửa lỗi biên dịch.** `Span.Kind` chỉ có `SERVER`, `CLIENT`, `PRODUCER`, `CONSUMER`. Đổi tham số `kind` của `startSpan` thành `Span.@Nullable Kind` (`null` nghĩa là span nội bộ, không gọi `builder.kind`), và `continueIn` truyền `null`.

  Run: `./mvnw -B -q test-compile`
  Expected: thoát 0.

- [x] **Step 2: Thấy test hiện có đang đỏ.**

  Run: `./mvnw -B -pl common test`
  Expected: FAIL, 13 lỗi `No qualifying bean of type '…TraceContexts'` ở `OutboxTests` và `ConsumerTests`.

- [x] **Step 3: Thêm `@Import(TracingConfiguration.class)` vào `OutboxConfiguration`.** Ai bật outbox thì có đủ thứ nó cần, không phụ thuộc vào việc app quét package nào. Còn lại, làm cùng Step 4: sửa comment "Tests run without tracing beans" ở `TracingConfiguration`: `@SpringBootTest` chỉ tắt việc xuất trace, `Tracer` vẫn có.

  Run: `./mvnw -B -pl common test`
  Expected: PASS.

- [ ] **Step 4: Viết `TraceContextsTests`.** Dùng `@SpringBootTest` với một app nhỏ chỉ import `TracingConfiguration`.

  ```java
  static final String STORED = "{\"traceparent\":\"00-0af7651916cd43dd8448eb211c80319c-b7ad6b7169203331-01\"}";
  static final String TRACE_ID = "0af7651916cd43dd8448eb211c80319c";

  @Test void current_withoutASpan_isNull()                    // assertThat(traces.current()).isNull()
  @Test void continueIn_runsTheWorkInTheStoredTrace()         // inside: traces.current() contains TRACE_ID, and a span id other than b7ad6b7169203331
  @Test void continueIn_workThrows_rethrowsTheSameException() // isSameAs(thrown)
  @Test void continuing_insideTheSameTrace_returnsTheCurrentContext()   // contains TRACE_ID, isNotEqualTo(STORED)
  @Test void continuing_insideAnotherTrace_returnsTheStoredContext()    // isEqualTo(STORED)
  @ParameterizedTest @NullSource @ValueSource(strings = {"", "not json", "{}", "{\"traceparent\":\"x\"}", "{\"traceparent\":5}"})
  void unreadableContext_runsTheWorkUntraced(String stored)   // work ran once, nothing thrown
  ```

  Chuỗi có dạng `a-b-c-d` nhưng không phải trace id hợp lệ cũng phải chạy được: thêm `"{\"traceparent\":\"a-b-c-d\"}"` vào danh sách.

- [ ] **Step 5: Thêm vào `OutboxTests`.** Thêm dependency scope test `org.springframework.boot:spring-boot-micrometer-tracing-test` và `io.opentelemetry:opentelemetry-sdk-testing` (cả hai có phiên bản trong BOM của Boot). Đặt `@AutoConfigureTracing` lên class, thêm bean `InMemorySpanExporter`, đặt `management.tracing.sampling.probability=1.0`.

  ```java
  @Test void publishBatch_tracedRow_sendsTraceparentOfTheSameTrace()
  // header "traceparent" contains TRACE_ID; exported span "outbox Type0" has kind PRODUCER, that trace id,
  // and its start equals the row's created_at (within 1 ms)
  @Test void publishBatch_untracedRow_hasNoTraceparentHeader()
  @Test void publishBatch_notAcknowledged_exportsNoSpan()
  // Kafka paused: publishBatch() == 0 and no span; after resume and a successful publish: exactly one span
  @Test void metrics_reportUnsentRowsAndTheAgeOfTheOldest()
  // one row with created_at = now() - 60 s: unsent == 1.0, oldest.age in [60, 70]; after publishing both are 0.0
  ```

  Span được xuất theo lô, nên chờ bằng Awaitility.

- [ ] **Step 6: Thêm vào `ConsumerTests`:** `malformedPayload_incrementsTheDeadLetterCounter`. Counter `marketplace.dead.letters` với tag `topic=test-events` tăng đúng 1.

- [ ] **Step 7: Chạy và commit.**

  Run: `./mvnw -B -pl common test`
  Expected: PASS.

  ```bash
  git add common/pom.xml common/src/main/java/com/marketplace/common/tracing common/src/main/java/com/marketplace/common/messaging common/src/test
  git commit -m "feat(common): traces follow a message through the outbox; outbox and dead-letter metrics"
  ```

### Task 2: Token service có timeout (D1)

**Files:**
- Keep as drafted: `common/…/security/ServiceToken.java`, `cart-service/…/CatalogClientConfig.java`, `inventory-service/…/CatalogClientConfig.java`, `order-service/…/remote/RemoteClientsConfig.java`, `notification-service/…/KeycloakClientConfig.java`
- Modify: `cart-service/src/test/java/com/marketplace/cart/CatalogStubs.java`
- Test: `cart-service/src/test/java/com/marketplace/cart/TokenEndpointTests.java` (mới)

**Interfaces:**
- Produces: `ServiceToken.interceptor(String registrationId, ClientRegistrationRepository, OAuth2AuthorizedClientService, ObservationRegistry)`; timeout kết nối 1 s, đọc 2 s.

- [ ] **Step 1: Viết test.** Cần một class riêng, vì token được cache theo context: `@DirtiesContext(classMode = BEFORE_EACH_TEST_METHOD)`. Thêm `CatalogStubs.tokenEndpointHangs()`, trả token sau 8 s.

  ```java
  @Test void tokenEndpointHangs_cartStillOpensWithoutDetails()
  // GET /api/cart → 200, $.detailsUnavailable == true, answered in under 4 s
  @Test void tokenEndpointHangs_addingAProductAnswers503()
  // PUT /api/cart/items/{id} → 503 problem, answered in under 4 s
  ```

- [ ] **Step 2: Chứng minh test bắt được lỗi cũ.** Tạm dùng token client mặc định của Spring Security trong `ServiceToken` (bỏ lời gọi `accessTokenResponseClient`).

  Run: `./mvnw -B -pl cart-service -am test -Dtest=TokenEndpointTests -Dsurefire.failIfNoSpecifiedTests=false`
  Expected: FAIL vì chờ khoảng 8 s. Ghi lại kết quả cho D1: đây là bằng chứng của nghi vấn trong journal 5a. Nếu test **xanh** thì nghi vấn sai, ghi đúng như vậy và để D1 lại cho Task 8. Khôi phục code.

- [ ] **Step 3: Chạy lại với code thật, rồi chạy bốn service.**

  Run: `./mvnw -B -pl cart-service,inventory-service,order-service,notification-service -am test`
  Expected: PASS. Code của `order-service` trong lần chạy này gồm cả phần làm dở của Task 3.

- [ ] **Step 4: Commit.** Không thêm file nào khác của `order-service`.

  ```bash
  git add common/src/main/java/com/marketplace/common/security/ServiceToken.java cart-service inventory-service notification-service \
    order-service/src/main/java/com/marketplace/order/remote/RemoteClientsConfig.java
  git commit -m "fix: fetching a service token times out instead of hanging with Keycloak"
  ```

### Task 3: Một hành trình, một trace

**Files:**
- Keep as drafted: `order-service` (`Order`, `OrderEvents`, `SagaCommands`, `CheckoutService`, `FlashSaleOrders`, `OrderService`, `V7__trace_context_and_waiting_orders.sql`), `V3__…` của payment, `V2__…` của shipping
- Modify: `order-service/…/OrderMetrics.java`
- Modify: `payment-service/…/{PaymentAttempt,ChargeCommandListener,AttemptRunner}.java`
- Create: `payment-service/…/PaymentMetrics.java`
- Modify: `shipping-service/…/{Shipment,ShipmentRepository,SellerConfirmedListener,ShipmentJob}.java`
- Modify: `application.yml` của order, payment, inventory, shipping, cart, notification: `spring.kafka.listener.observation-enabled: true`
- Test: `OrderTraceTests.java` (mới, order), `WalletCallTests.java`, `ShippingTests.java`

**Interfaces:**
- Consumes: `TraceContexts` và `Outbox` của Task 1.
- Produces: cột `trace_context` ở `orders`, `payment_attempts`, `shipments`. Metrics `marketplace.order.events{type}`, `marketplace.orders.waiting{status}`, `marketplace.order.reservation`, `marketplace.payments.open{status}`.

- [ ] **Step 1: Viết `OrderTraceTests`.** Dùng `Orders` sẵn có, đặt `orders.trace_context` bằng SQL. `TRACE_ID` và `STORED` như Task 1.

  ```java
  @Test void pay_continuesTheTraceOfTheCheckout()
  // RESERVED order with STORED; POST /pay sent with a traceparent of another trace;
  // outbox rows ChargePayment and OrderPaymentStarted both contain TRACE_ID
  @Test void paymentDeadline_continuesTheTraceOfTheCheckout()
  // expired RESERVED order; PaymentDeadlineJob runs; rows ReleaseStock and OrderCancelled contain TRACE_ID
  @Test void orderWithoutTrace_canStillBePaid()      // trace_context NULL → 202
  @Test void orderReserved_recordsTheReservationTimer()   // StockReserved consumed → timer count +1, counter {type=OrderReserved} +1
  @Test void rolledBackChange_isNotCounted()         // OrderMetrics.published in a rolled-back transaction → counter unchanged
  ```

- [ ] **Step 2: Chạy.** Phần code của order đã có, nên test có thể xanh ngay. Test nào đỏ là lỗi thật của phần làm dở: sửa code, không sửa test. Thêm `.serviceLevelObjectives(Duration.ofSeconds(1))` vào timer `marketplace.order.reservation`.

  Run: `./mvnw -B -pl order-service -am test`
  Expected: PASS.

- [ ] **Step 3: Viết test của Payment** trong `WalletCallTests`. Message `ChargePayment` được gửi kèm header `traceparent`.

  ```java
  @Test void charge_callsTheWalletAndAnswersInTheTraceOfTheCommand()
  // payment_attempts.trace_context contains TRACE_ID; the WireMock debit request has a traceparent header with TRACE_ID;
  // the outbox row PaymentSucceeded contains TRACE_ID
  @Test void walletDownThenUp_everyTryIsInTheSameTrace()   // two debit requests, both with TRACE_ID
  @Test void attemptWithoutTrace_isStillCharged()          // trace_context set to NULL → SUCCEEDED, one debit
  @Test void openAttempts_areReportedByStatus()            // one PENDING, one NEEDS_REVIEW row → each gauge 1.0
  ```

  Run: `./mvnw -B -pl payment-service -am test -Dtest=WalletCallTests -Dsurefire.failIfNoSpecifiedTests=false`
  Expected: FAIL, `trace_context` là `NULL`.

- [ ] **Step 4: Viết code của Payment.**
  - `PaymentAttempt` có thêm field `traceContext` và tham số cuối cùng của constructor.
  - `ChargeCommandListener` truyền `traces.current()`.
  - `AttemptRunner.runDue` bọc cả lời gọi ví lẫn `settle` hoặc `retryLater` của **một** lần thử trong `traces.continueIn(attempt.getTraceContext(), "charge wallet", …)`. Vòng lặp và thứ tự xử lý lỗi giữ nguyên: một lần thử lỗi không chặn các lần sau.
  - `PaymentMetrics implements MeterBinder`: gauge `marketplace.payments.open` với tag `status` là `PENDING` và `NEEDS_REVIEW`, đếm theo index `idx_attempts_open`.

- [ ] **Step 5: Viết test rồi code của Shipping** trong `ShippingTests`: `confirmedOrder_isDispatchedAndDeliveredInItsTrace`. Message có `traceparent`; sau hai lần job chạy, dòng outbox `ShipmentDispatched` và `ShipmentDelivered` đều chứa `TRACE_ID`. Thêm `shipmentWithoutTrace_isStillDelivered`.
  - `ShipmentRepository.createIfAbsent(UUID orderId, double delaySeconds, @Nullable String traceContext)`.
  - `ShipmentJob.advanceNext` chạy phần đổi trạng thái và `outbox.append` trong `traces.continueIn(shipment.getTraceContext(), "advance shipment", …)`, vẫn trong cùng transaction.

- [ ] **Step 6: Bật observation cho listener ở sáu service có consumer, chạy test và commit.**

  Run: `./mvnw -B -pl order-service,payment-service,shipping-service,inventory-service,cart-service,notification-service -am test`
  Expected: PASS.

  ```bash
  git add order-service payment-service shipping-service inventory-service cart-service notification-service
  git commit -m "feat: one trace follows an order from checkout to delivery; saga and payment metrics"
  ```

### Task 4: Grafana trong Compose, và kiểm tra trace trên stack thật

**Files:**
- Modify: `compose.yaml`, `.env.example`, `application.yml` của cả mười app
- Keep as drafted: `gateway/pom.xml`, `web/pom.xml`, `wallet-provider/pom.xml`
- Create: `scripts/trace-order.sh`
- Modify: `scripts/lib.sh`

**Interfaces:**
- Consumes: `orders.trace_context` (Task 3).
- Produces: service Compose `lgtm`, profile `observability`, cổng 3000 (Grafana), 3200 (Tempo), 9090 (Prometheus), 4318 (OTLP). Trong `lib.sh`: `TEMPO_URL`, `PROMETHEUS_URL`, `observability_up`, `trace_id_of ORDER_ID`.

- [ ] **Step 1: Thêm khối này vào `application.yml` của mười app**, gộp với khối `management` đang có.

  ```yaml
  management:
    tracing:
      sampling:
        probability: ${TRACING_SAMPLING:1.0}
      export:
        enabled: ${TELEMETRY_ENABLED:false}
    opentelemetry:
      tracing:
        export:
          otlp:
            endpoint: ${OTLP_URL:http://localhost:4318}/v1/traces
    otlp:
      metrics:
        export:
          enabled: ${TELEMETRY_ENABLED:false}
          url: ${OTLP_URL:http://localhost:4318}/v1/metrics
          step: 10s
          base-time-unit: seconds
    logging:
      export:
        enabled: false
    observations:
      enable:
        # The outbox polls every 200 ms: a span for each run would bury the real traces.
        tasks.scheduled.execution: false
        spring.security: false
    metrics:
      distribution:
        percentiles-histogram:
          "[http.server.requests]": true
        slo:
          "[http.server.requests]": 250ms
  server:
    tomcat:
      mbeanregistry:
        enabled: true
  ```

- [ ] **Step 2: Compose.** Neo YAML `x-telemetry` gồm `TELEMETRY_ENABLED: ${TELEMETRY_ENABLED:-false}`, `TRACING_SAMPLING: ${TRACING_SAMPLING:-1.0}`, `OTLP_URL: http://lgtm:4318`, gộp vào `environment` của mười app bằng `<<: *telemetry`. Service `lgtm`:
  - image `grafana/otel-lgtm:0.44.0`, `profiles: ["observability"]`, `mem_limit: 2g`
  - `GF_AUTH_ANONYMOUS_ENABLED: "true"`, `GF_AUTH_ANONYMOUS_ORG_ROLE: Admin`
  - bốn cổng ở trên, không gắn volume cho `/data`
  - không app nào `depends_on` nó

  Run: `docker compose config -q && docker compose --profile observability config -q`
  Expected: thoát 0.

- [ ] **Step 3: `lib.sh`.**
  - `observability_up`: `TELEMETRY_ENABLED=true docker compose --profile observability up -d "$@"`, rồi chờ Grafana (`/api/health`) và Tempo (`/ready`).
  - `trace_id_of ORDER_ID`: đọc `trace_context` trong database `orders`, in 32 ký tự trace id, `fail` nếu trống.

- [ ] **Step 4: `scripts/trace-order.sh [ORDER_ID]`.** Không có tham số thì tự tạo sản phẩm, checkout, nạp tiền, thanh toán, xác nhận, chờ `DELIVERED`. Sau đó hỏi `GET $TEMPO_URL/api/traces/<id>` tới khi đủ tám `service.name` sau, tối đa 60 s: `gateway`, `order-service`, `inventory-service`, `payment-service`, `wallet-provider`, `shipping-service`, `cart-service`, `notification-service`. Thiếu thì in tên service thiếu và thoát khác 0. Đủ thì in số span, thời gian chờ dài nhất trong outbox, link Grafana và `TRACE OK`.

- [ ] **Step 5: Chạy trên stack thật.**

  ```bash
  export TELEMETRY_ENABLED=true SHIPPING_DISPATCH_DELAY=2s SHIPPING_DELIVERY_DELAY=2s
  docker compose --profile observability up -d --build
  bash scripts/seed-demo.sh && bash scripts/trace-order.sh
  ```

  Expected: `TRACE OK`. Thiếu service nào thì lần theo chỗ đứt đầu tiên bằng superpowers:systematic-debugging.

- [ ] **Step 6: Kiểm tra nhiễu.** Để stack không tải 60 s, rồi tìm trace mới trong Tempo (`/api/search`). Expected: không có trace nào của job theo lịch. Có thì sửa tên trong `management.observations.enable`.

- [ ] **Step 7: `smoke.sh` trong ba trường hợp.**
  1. Telemetry bật: `SMOKE OK`.
  2. `docker compose --profile observability stop lgtm`: `SMOKE OK`. Đếm cảnh báo export của một service trong 60 s và ghi lại. Nếu quá 1 dòng mỗi 10 s thì hạ mức log của logger đó.
  3. Telemetry tắt, không có profile: `SMOKE OK`, và `docker compose ps` không có `lgtm`.

- [ ] **Step 8: Commit.**

  Run: `./mvnw -B verify`
  Expected: BUILD SUCCESS.

  ```bash
  git add compose.yaml .env.example scripts/lib.sh scripts/trace-order.sh '*/src/main/resources/application.yml' gateway/pom.xml web/pom.xml wallet-provider/pom.xml
  git commit -m "feat: traces and metrics to Grafana behind the observability profile; trace-order.sh checks a whole order"
  ```

---

## Mốc 6b — Breaker và dashboard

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

### Task 6: Hai dashboard

**Files:**
- Create: `observability/dashboards.yaml`, `observability/dashboards/orders.json`, `observability/dashboards/services.json`, `scripts/check-dashboards.sh`
- Modify: `compose.yaml`; `pom.xml` của gateway và order nếu Step 1 cho thấy thiếu metrics Resilience4j

**Interfaces:**
- Consumes: metrics của Task 1, 3 và 4; nhãn `service_name` (image đã đưa `service.name` thành nhãn).
- Produces: dashboard uid `orders` và `services`.

- [ ] **Step 1: Lấy tên metrics thật.** Sau khi chạy `smoke.sh`, đọc `GET $PROMETHEUS_URL/api/v1/label/__name__/values`. Phải có metrics bắt đầu bằng `http_server_requests_seconds`, `hikaricp_connections`, `tomcat_threads`, `kafka_consumer_fetch_manager_records_lag`, `resilience4j_circuitbreaker_state`, `marketplace_`. Thiếu nhóm Resilience4j thì thêm `io.github.resilience4j:resilience4j-micrometer`. Chỉ dùng tên đọc được ở bước này trong các bước sau.

- [ ] **Step 2: Viết `scripts/check-dashboards.sh`.** Với mỗi `expr` trong hai file JSON (kể cả panel nằm trong hàng thu gọn), thay `$__rate_interval` bằng `1m` và `$service` bằng `.*`, gọi `/api/v1/query`. Truy vấn lỗi hoặc không có chuỗi nào thì in tên panel và thoát khác 0. Đủ thì in `DASHBOARDS OK: <n> queries`. Counter có thể chưa từng tăng phải viết `… or vector(0)` trong chính dashboard.

  Run: `bash scripts/check-dashboards.sh`
  Expected: FAIL, chưa có dashboard.

- [ ] **Step 3: Dashboard "Đơn hàng và Saga" (`orders.json`).** Chữ tiếng Việt, từ trên xuống:
  1. Ba ô SLO trong 30 phút: checkout không `5xx` (99,5%), checkout dưới 250 ms (95%), giữ hàng trong 1 s (95%). Đỏ khi dưới mục tiêu.
  2. Checkout mỗi giây, và p50, p95, p99.
  3. Đơn đổi trạng thái theo loại event.
  4. Đơn đang chờ (`PENDING`, `PAYING`); lần thử thanh toán đang mở, `NEEDS_REVIEW` màu đỏ khi lớn hơn 0.
  5. Thời gian giữ hàng p50, p95, p99.
  6. Outbox: số dòng chờ và tuổi dòng cũ nhất, theo service.
  7. Consumer lag theo service; message vào dead-letter topic.

- [ ] **Step 4: Dashboard "Service" (`services.json`)**, biến `$service`:
  1. RED: request mỗi giây, tỉ lệ `5xx`, p95.
  2. Trạng thái breaker theo service và tên; lời gọi bị từ chối.
  3. HikariCP: đang dùng, đang chờ, tối đa.
  4. Thread Tomcat: đang bận, tối đa.
  5. Heap đang dùng so với tối đa; thời gian GC.

- [ ] **Step 5: Nạp sẵn dashboard.** Gắn `observability/dashboards.yaml` vào `/otel-lgtm/grafana/conf/provisioning/dashboards/marketplace.yaml` và thư mục JSON vào `/otel-lgtm/marketplace-dashboards`, cả hai chỉ đọc. `orders.json` là trang chủ (`GF_DASHBOARDS_DEFAULT_HOME_DASHBOARD_PATH`).

  Run: `docker compose --profile observability up -d lgtm && bash scripts/smoke.sh && bash scripts/check-dashboards.sh`
  Expected: `SMOKE OK`, `DASHBOARDS OK`.

- [ ] **Step 6: Commit.**

  ```bash
  git add observability compose.yaml scripts/check-dashboards.sh gateway/pom.xml order-service/pom.xml
  git commit -m "feat: dashboards for orders and services, with SLOs; check-dashboards.sh runs every query"
  ```

---

## Mốc 6c — Dùng nó

Số đo chính thức của Task 7 và 8 lấy trên máy local 16 nhân, để so được với 5c.

**Khi chạy bằng workflow `Execute plan`**, runner vẫn làm hai task này, theo các quy tắc sau:
- Ghi `nproc`, RAM và chữ "đo trên runner" cạnh mọi số liệu. Không so với 5c hay với baseline "before". Chỉ so các lần đo trên cùng runner, trong cùng một vòng chạy.
- Không đổi giá trị mặc định nào (`TRACING_SAMPLING`, pool, timeout) chỉ dựa vào số đo của runner. Code chỉ được sửa khi bằng chứng không phụ thuộc cấu hình máy, ví dụ outbox còn việc mà vẫn nghỉ (D3), và phải có test.
- Yêu cầu về tính đúng đắn của K1 đến K6 giữ nguyên. Kịch bản trượt chỉ vì máy yếu (`5xx` do quá tải, ngưỡng độ trễ) thì ghi đúng output, không sửa ngưỡng, không ghi là đạt.
- Mục nào của D1 đến D4 chưa đủ bằng chứng thì ghi "chưa kết luận, cần đo trên máy local".
- Những phép đo phải làm lại trên máy local được liệt kê, kèm lệnh, dưới "Cần người kiểm tra" trong ledger và trong journal. Hai task vẫn được coi là `complete` khi các quy tắc này đã được thực hiện.

Tạo `docs/journal/phase-6-observability-and-resilience.md` ngay từ Task 7 và ghi số liệu tới đâu đo tới đó.

### Task 7: Chi phí telemetry, và K1–K6 có quan sát

**Files:**
- Create: `docs/journal/phase-6-observability-and-resilience.md`, `docs/images/phase-6-{trace,k4,k5}.png`, kết quả trong `scripts/k6/results/`
- Modify: `scripts/k5-slow-inventory.sh` (thêm biến `RESULT`, mặc định giữ tên cũ)

- [ ] **Step 1: Đo chi phí.** Từ volume trống, `seed-demo.sh`, một lần baseline làm nóng không tính. Rồi xen kẽ tắt, bật, ba lần mỗi bên, chờ load trung bình 1 phút dưới 3 trước mỗi lần. `lgtm` chạy trong cả hai phía, chỉ đổi `TELEMETRY_ENABLED`, để so đúng phần việc của app.

  ```bash
  TELEMETRY_ENABLED=false docker compose --profile observability up -d   # rồi true
  RESULT=checkout-baseline-phase-6-off-1 bash scripts/k6/run-baseline.sh
  ```

  Ghi trung vị p50, p95, p99, checkout mỗi giây và RAM từng container. p95 tăng quá 20% thì thử `TRACING_SAMPLING=0.1`, đo lại, và đổi mặc định nếu nó giải quyết được.

- [ ] **Step 2: Chạy K1 đến K6 khi telemetry bật.** `export TELEMETRY_ENABLED=true` trước: các script gọi `docker compose up` và sẽ tắt telemetry nếu thiếu biến này.

  ```bash
  bash scripts/k1-payment-retry.sh
  RESULT=k2-flash-sale-redis-phase-6 bash scripts/k2-flash-sale.sh redis
  RESULT=k3-duplicate-checkout-phase-6 bash scripts/k3-duplicate-checkout.sh
  bash scripts/k4-payment-outage.sh
  RESULT=k5-level-3-phase-6 bash scripts/k5-slow-inventory.sh 3
  bash scripts/k6-duplicate-replay.sh
  docker compose up -d --force-recreate gateway payment order inventory shipping
  ```

  Expected: mỗi script in dòng `OK` của nó. K2 được phép chỉ trượt ngưỡng độ trễ. Lỗi về độ đúng thì dừng và điều tra trước khi đi tiếp. Ghi giờ bắt đầu và kết thúc của từng kịch bản để mở đúng khoảng thời gian trên dashboard.

- [ ] **Step 3: Đọc dashboard như người trực.** Với K4 và K5, trả lời chỉ bằng dashboard: cái gì hỏng, từ lúc nào, hết lúc nào. Không trả lời được thì sửa dashboard, chạy lại `check-dashboards.sh`, rồi mới chụp.

- [ ] **Step 4: Chụp ba ảnh** (dashboard trong K4, dashboard trong K5, một trace từ `trace-order.sh`) bằng trình duyệt headless trong Docker, khổ 1600×1000, với khoảng thời gian trong URL. Mở ảnh ra xem: có dữ liệu, đọc được chữ. Không chụp tự động được thì ghi vào "Cần người kiểm tra", không dùng ảnh khác thay.

- [ ] **Step 5: Commit.**

  ```bash
  git add docs/journal docs/images scripts/k5-slow-inventory.sh scripts/k6/results
  git commit -m "docs: the cost of telemetry, and K1 to K6 seen on the dashboards"
  ```

### Task 8: Bốn số liệu bỏ ngỏ

**Files:**
- Modify: `docs/journal/phase-6-observability-and-resilience.md`; code chỉ khi bằng chứng chỉ vào đó

Quy trình cho mỗi mục, theo superpowers:systematic-debugging: tái hiện, đo, kết luận. Mỗi mục trong journal có đúng bốn phần: hiện tượng, bằng chứng, kết luận, việc đã làm. **Không sửa khi chưa có bằng chứng.** Cách sửa quá 50 dòng hoặc đổi thiết kế thì ghi thành đề xuất, không làm trong giai đoạn này.

- [ ] **Step 1: D3, p99 `PENDING` → `RESERVED`.** Trong lúc chạy baseline, xem `marketplace_outbox_unsent`. Nếu nó vượt 100 cùng lúc p99 tăng thì nghi vấn đúng. Cách sửa dự kiến: `OutboxPublisher.publishBatch` chạy tiếp ngay khi lô vừa gửi đủ 100 dòng, tối đa 10 lô mỗi lượt, mỗi lô một transaction. Nó vẫn trả về tổng số dòng đã gửi. Test: `publishBatch_moreThanOneBatch_sendsThemAllInOrder` (250 dòng, một lần gọi trả 250, đúng thứ tự `seq`). Đo lại baseline và so.

- [ ] **Step 2: D2, độ trễ K2.** Trong K2, đọc thread Tomcat và kết nối HikariCP đang chờ ở gateway, order, inventory. Mở ba trace chậm nhất của người thua và chỉ ra span chiếm thời gian. Lưu ý: thời gian chờ thread Tomcat nằm **trước** span của server, nên nó hiện ra là khoảng hở giữa span client của gateway và span server của order. Thử đúng một thay đổi cấu hình nhắm vào chỗ nghẽn đã thấy, mỗi phía chạy ba lần.

- [ ] **Step 3: D4, Order bị `kill`.** Chạy phần 2 của `demo-outage-recovery.sh` năm lần, ghi thời gian, cùng log `rebalance` của order và log group coordinator của Kafka. So với `session.timeout.ms` đang có hiệu lực. Nếu nghi vấn đúng, ghi rõ phần nào là chờ session timeout, phần nào là khởi động. Rút ngắn session timeout có giá của nó (service chậm bị đuổi khỏi group), nên chỉ ghi đề xuất.

- [ ] **Step 4: D1, `GET /api/cart` treo.** Kết hợp kết quả Task 2 với một lần K3 rồi baseline ngay sau khi dựng stack. Tìm trong Tempo các request tới `/api/cart` dài hơn 2 s. Không có thì ghi: lỗi ở lời gọi lấy token đã được tái hiện bằng test và đã sửa; triệu chứng gốc không xuất hiện trong lần chạy này. Không ghi "đã giải quyết" nếu chưa thấy nó xảy ra rồi biến mất.

- [ ] **Step 5: Kiểm tra và commit.** Mỗi lần sửa code là một commit riêng, kèm test.

  Run: `./mvnw -B verify && bash scripts/smoke.sh`
  Expected: BUILD SUCCESS, `SMOKE OK`.

  ```bash
  git add docs/journal scripts/k6/results
  git commit -m "docs: what the traces and metrics say about the four unexplained figures"
  ```

### Task 9: Tài liệu và đóng giai đoạn

**Files:**
- Create: `docs/adr/0008-traces-across-database-waits.md`
- Modify: `README.md`, `docs/guides/{architecture,development,troubleshooting}.md`, `CLAUDE.md`, `docs/superpowers/specs/2026-12-08-marketplace-microservices-design.md` (mục 9), `docs/journal/phase-6-observability-and-resilience.md`

- [ ] **Step 1: ADR-008.** Vì sao ngữ cảnh trace nằm trong database; vì sao một trace cho cả hành trình thay vì nhiều trace có liên kết; vì sao starter thay vì agent. Nêu cái giá: trace dài, trace thay đổi khi đọc lại message. ADR-003 chỉ thêm một dòng đính chính ở chỗ nói `tracingspancontext` chưa ghi gì.

- [ ] **Step 2: README.** Trạng thái 6/8. Mục mới "Quan sát hệ thống" với một lệnh bật, hai link dashboard, ba ảnh. Thêm cổng 3000, 3200, 9090, 4318; biến môi trường mới; `trace-order.sh`, `check-dashboards.sh`. Catalog hay Cart không phản hồi trả `503` (trước là `502` và `504`). Thêm dòng ở "Tiến hoá". Nâng cấp từ 5c **không** cần `down -v`.

- [ ] **Step 3: Hướng dẫn.**
  - `troubleshooting.md`: mục "Đơn bị kẹt" bắt đầu bằng trace của đơn, rồi mới tới SQL; mục breaker có bốn route.
  - `architecture.md`: một đoạn về trace ở "Ba cơ chế phải hiểu"; dòng "Service chết thì sao" của catalog và cart.
  - `development.md`: checklist service mới có khối `management` và neo `x-telemetry`; checklist thêm job có việc chờ trong database thì lưu `trace_context`.
  - `CLAUDE.md`, mục Bất biến, thêm: "**Việc chờ trong database mang theo trace của nó** (`TraceContexts`). Thiếu trace không bao giờ làm hỏng việc."

- [ ] **Step 4: Thiết kế tổng, mục 9.** Giai đoạn 6 ✅ kèm link (nếu Task 7 và 8 mới chỉ đo trên runner thì ghi "đã xây xong, chờ đo trên máy local", README giữ 5/8, và commit ở Step 6 không ghi "phase 6 complete"); bảng tiêu chí 6a, 6b, 6c; K5 bỏ "Dashboard theo thời gian thực" khỏi cột còn thiếu; nợ đã trả và nợ mới. Sửa dòng CI của 5c: xanh trên `main` tại `4c8603a` (chạy tay ngày 2026-12-19). Spec giai đoạn 6 đổi trạng thái.

- [ ] **Step 5: Kiểm tra lần cuối từ volume trống**, đúng theo lệnh vừa viết trong README.

  ```bash
  docker compose --profile observability down -v
  ./mvnw -B verify
  # lệnh bật trong README, rồi:
  bash scripts/seed-demo.sh && bash scripts/smoke.sh && bash scripts/trace-order.sh && bash scripts/check-dashboards.sh
  ```

  Expected: BUILD SUCCESS, `SMOKE OK`, `TRACE OK`, `DASHBOARDS OK`.

- [ ] **Step 6: Commit.**

  ```bash
  git add README.md CLAUDE.md docs
  git commit -m "docs: phase 6 complete: one trace per order, dashboards, and what they explained"
  ```

- [ ] **Step 7: Push, mở PR và chạy CI** sau khi người dùng đồng ý. Khi chạy bằng workflow `Execute plan` thì bỏ qua bước này. Trước khi merge, `gh workflow run CI --ref phase-6` phải xanh cả `test`, `compose-smoke`, `plan-runner`.

**Cần người kiểm tra:**
- Hai dashboard và một trace trong Grafana (`http://localhost:3000`): đọc có hiểu không.
- Giao diện web ở `http://localhost:8081` (nợ từ 4a tới 5c): trang sản phẩm, giỏ, đơn hàng với đếm ngược, shop của người bán, khung flash sale; và email ở `http://localhost:8025`.
