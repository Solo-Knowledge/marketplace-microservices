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

