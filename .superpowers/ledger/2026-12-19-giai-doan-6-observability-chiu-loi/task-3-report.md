# Task 3 report: Một hành trình, một trace

Status: DONE_WITH_CONCERNS (all green; concerns are minor, see end)
Commit: 039930f feat: one trace follows an order from checkout to delivery; saga and payment metrics

## Step 1-2: OrderTraceTests (order-service)

New `order-service/src/test/java/com/marketplace/order/OrderTraceTests.java` with the five tests from the brief.
`STORED`/`TRACE_ID` as in Task 1; `orders.trace_context` set by SQL; outbox trace read from `outbox.tracingspancontext`.
`pay_continuesTheTraceOfTheCheckout` also asserts the rows do NOT contain the other trace id sent in the request's traceparent.

Evidence: `./mvnw -B -pl order-service -am test -Dtest=OrderTraceTests -Dsurefire.failIfNoSpecifiedTests=false`
-> `Tests run: 5, Failures: 0, Errors: 0` (green at once, as the brief anticipated; draft order code had no bug these tests found).
No draft code was changed except the timer.

Added `.serviceLevelObjectives(Duration.ofSeconds(1))` to `marketplace.order.reservation` in `OrderMetrics`.
`./mvnw -B -pl order-service -am test` -> common 37 tests, order 99 tests, 0 failures, BUILD SUCCESS.

## Step 3: Payment tests (RED)

Added to `WalletCallTests`: `charge_callsTheWalletAndAnswersInTheTraceOfTheCommand`, `walletDownThenUp_everyTryIsInTheSameTrace`,
`attemptWithoutTrace_isStillCharged`, `openAttempts_areReportedByStatus`. `send` got an overload adding a `traceparent` header;
`insertDueAttempt(String traceContext)` overload.

RED: `./mvnw -B -pl payment-service -am test -Dtest=WalletCallTests -Dsurefire.failIfNoSpecifiedTests=false`
-> `Tests run: 19, Failures: 2, Errors: 1`
- charge_...:307 `Expecting actual not to be null` (payment_attempts.trace_context is NULL) - the expected reason
- walletDownThenUp...: debit requests have no traceparent containing TRACE_ID
- openAttempts...: `MeterNotFoundException: No meter with name 'marketplace.payments.open'`

## Step 4: Payment code (GREEN)

- `PaymentAttempt`: `@Nullable String traceContext` field + last constructor parameter + getter.
- `ChargeCommandListener`: passes `traces.current()`.
- `AttemptRunner.runDue`: per claimed attempt, `traces.continueIn(attempt.getTraceContext(), "charge wallet", () -> charge(attempt))`;
  `charge` holds the unchanged debit / retryLater / settle logic (a failed wallet call still `return`s to the next attempt; a settle
  exception still propagates exactly as before).
- New `PaymentMetrics implements MeterBinder`: gauge `marketplace.payments.open{status=PENDING|NEEDS_REVIEW}`; SQL uses the status
  as a literal (like `OrderMetrics`) so a generic prepared plan can still use the partial index `idx_attempts_open`.

First run after code: 1 failure left (charge_...:307, trace_context still NULL) because the listener did not continue the incoming
trace. Enabling `spring.kafka.listener.observation-enabled: true` (Step 6 item, done now) fixed it:
-> `Tests run: 19, Failures: 0, Errors: 0`, BUILD SUCCESS. This shows the tests need listener observation to pass, i.e. they are not vacuous.

## Step 5: Shipping

Tests added to `ShippingTests`: `confirmedOrder_isDispatchedAndDeliveredInItsTrace`, `shipmentWithoutTrace_isStillDelivered`
(the latter also asserts the untraced ShipmentDelivered row has NULL tracingspancontext).

RED (observation already enabled in shipping yml): `-Dtest=ShippingTests` -> `Tests run: 9, Failures: 1`,
`confirmedOrder_...:145 Expecting actual not to be null` (ShipmentDispatched row without trace).

Code: `Shipment.traceContext` + getter; `ShipmentRepository.createIfAbsent(UUID, double, @Nullable String traceContext)` inserting
`trace_context`; `SellerConfirmedListener` passes `traces.current()`; `ShipmentJob.advanceNext` locks the row, then runs the status change
and `outbox.append` in `traces.continueIn(shipment.getTraceContext(), "advance shipment", ...)` inside the same transaction.

GREEN: `-Dtest=ShippingTests` -> `Tests run: 9, Failures: 0, Errors: 0`, BUILD SUCCESS.

## Step 6: observation + full run + commit

`spring.kafka.listener.observation-enabled: true` (with a one-line comment) added under `spring.kafka.listener` in the application.yml
of order, payment, inventory, shipping, cart, notification.

`./mvnw -B -pl order-service,payment-service,shipping-service,inventory-service,cart-service,notification-service -am test`
-> common 37, payment 23, shipping 9, notification 20, inventory 130, cart 38, order 99; 0 failures/errors; BUILD SUCCESS.
Only `[WARNING]` lines are two Maven metadata 401s from remote repos (environment).

Committed with the brief's `git add` paths and message, ending with `Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>`.

## Concerns (minor)

1. Test logs contain WARN noise that predates this task: `OtlpMeterRegistry: Failed to publish metrics to OTLP receiver
   (localhost:4318)` in common and order test contexts (metrics export is not disabled in @SpringBootTest), plus the intentional
   failure-path logs of existing tests (Kafka paused, WireMock 500s, duplicate-key). None come from the new tests' assertions.
   Not fixed: out of scope of the brief.
2. In the order tests the stored context wins whether or not the test tracer adopts the request's traceparent (`continuing` returns
   `stored` both when the current trace differs and when there is none), so `pay_continuesTheTraceOfTheCheckout` cannot tell those
   two cases apart. The payment and shipping RED->GREEN runs do show that the test tracer continues incoming traceparents.
3. README was not updated (the brief's commit covers service dirs only). The new metrics, the trace_context columns and the listener
   observation are behaviour changes that README/docs should mention, presumably in the plan's docs task.
