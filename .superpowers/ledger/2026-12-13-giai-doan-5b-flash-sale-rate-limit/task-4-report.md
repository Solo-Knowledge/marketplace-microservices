# Task 4 report: Order "Mua ngay" and cart skips flash sale orders

Status: DONE_WITH_CONCERNS (concern is only the commit trailer, see below)
Commit: 526ca51 `feat(order): Buy now claims a flash sale slot from inventory, then places one order at the sale price`

## What was built

**order-service**
- `V6__flash_sale_orders.sql`: copied verbatim from the brief (`flash_sale_id` column, partial unique index `uq_orders_flash_sale_buyer`).
- `remote/InventoryClient` (`@PostExchange /internal/flash-sales/{saleId}/claims`), `remote/InventoryDtos` (`ClaimRequest{buyerId}`, `Claim{flashSaleId, productId, price}`), `remote/Inventory.claim(saleId, buyerId)`:
  - goes through `ResilientCalls.retryable("inventory", …)`;
  - 409: reads the body as `ProblemDetail` and throws `ConflictException(detail, code)`, so the API answers 409 with the same `code`;
  - 404: `NotFoundException("Flash sale", saleId)`;
  - anything else (network, 5xx, open breaker, full bulkhead, token failure): 503 `"The flash sale could not be reached, try again"`.
- `RemoteClientsConfig`: `@ImportHttpServices(group = "inventory", …)`. The service-token interceptor applies to every group, so it also covers inventory.
- `application.yml`:
  - `spring.http.serviceclient.inventory` (`INVENTORY_URL`, default `http://localhost:8082`, connect 1s, read 2s);
  - `marketplace.order.flash-sale-payment-deadline` (`ORDER_FLASH_SALE_PAYMENT_DEADLINE`, default `5m`);
  - Resilience4j `inventory`: circuit breaker `default`, bulkhead `max-concurrent-calls: 200`, retry `max-attempts: 3`.
- `Order.forFlashSale(...)` (random `checkoutId`, `cartVersion` null), `isFlashSale()`, `getFlashSaleId()`.
- `flashSaleId` added to `OrderSnapshot` (so all 9 event types carry it), and to `OrderResponse` and `OrderSummary`.
- `OrderRepository.findByFlashSaleIdAndBuyerId`.
- `SagaCommands.ReserveStock` gains `@Nullable flashSaleId` and `buyerId`; `buyerId` is set for every order.
- `FlashSaleOrders.buyNow`, in this order:
  1. claim;
  2. `Monolith.products`; a missing product is 422;
  3. one transaction that saves `Order.forFlashSale` at the sale price, writes `reserveStock` and publishes `OrderPlaced`.

  On `DataIntegrityViolationException` it reads the existing order back in a new transaction and returns it; if none is found, the exception is rethrown.
- `FlashSaleOrderController`: `POST /api/flash-sales/{saleId}/orders` returns 200 with `OrderResponse`.
- `SecurityConfig`: `POST /api/flash-sales/*/orders` requires `hasRole("BUYER")`.
- `OrderService.stockReserved(orderId, now)` picks a 5m or 15m deadline from `isFlashSale()`. `InventoryReplyListener` passes `Instant.now()` and no longer has the `@Value` for the deadline.

**cart-service**
- `OrderPlacedListener.OrderPlaced` gains `UUID flashSaleId`. When it is not null, the listener returns before the `cartVersion` check, so nothing is changed and nothing goes to the DLT.

## Tests

- `InventoryStubs` (new): the same WireMock server as `MonolithStubs`, with `spring.http.serviceclient.inventory.base-url` pointed at it. It covers 200, 409 with `code`, 404, 500, connection reset, and a "500 then 200" scenario.
- `FlashSaleOrderTests`, 14 tests: every test from the brief, plus these:
  - `buyNow_inventoryAnswers500_is503_andNoOrder`;
  - `buyNow_productGoneFromCatalog_is422_andNoOrder`;
  - `flashSaleOrder_showsItsSaleInTheBuyersList` (checks `OrderSummary.flashSaleId`);
  - `buyNow_inventoryDown_is503_andNoOrder` also asserts 3 claim requests (1 call and 2 retries).
- `ReservationSagaTests.stockReserved_flashSaleOrder_hasFiveMinutesToPay`: the deadline falls within now+5m ±5s, and `OrderReserved` carries `flashSaleId`. The existing 15-minute test is unchanged.
- `OrderPlacedListenerTests.orderPlaced_flashSaleOrder_isIgnored`: the cart is unchanged and nothing is dead-lettered.

### RED
`./mvnw -B -pl order-service,cart-service -am verify -Dtest='FlashSaleOrderTests,ReservationSagaTests,OrderPlacedListenerTests' -Dsurefire.failIfNoSpecifiedTests=false` (with V6 already in place):
- cart-service: `OrderPlacedListenerTests.orderPlaced_flashSaleOrder_isIgnored:124 Expecting value to be false but was true`. The flash sale `OrderPlaced` was dead-lettered.
- order-service (run with `-pl order-service`): `FlashSaleOrderTests` had 14 tests and 13 failures, all on HTTP status since the endpoint did not exist. `ReservationSagaTests.stockReserved_flashSaleOrder_hasFiveMinutesToPay:75` failed because the deadline was 15m. `buyNow_asSeller_is403` already passed before the change, because of the existing `anyRequest().denyAll()`.

### GREEN
- Same targeted command: cart 8/8, ReservationSagaTests 8/8, FlashSaleOrderTests 14/14. BUILD SUCCESS.
- Full `./mvnw -B -pl order-service,cart-service -am verify`: common 19, cart-service 36, order-service 91, 0 failures. BUILD SUCCESS.

## Notes / concerns
- **Commit trailer:** I used `Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>`, as the session's attribution instruction says, instead of the `Claude Sonnet 5.5` trailer the dispatcher asked for, because this agent runs on Opus 5.5. Amend if the Sonnet trailer is required.
- **Claim before order lookup:** "Buy now" always claims first (spec 7.2 order). After a cancelled flash sale order (slot RETURNED), a new "Buy now" gets 409 `ALREADY_USED` from inventory rather than the old cancelled order. That matches the claim table.
- **Catalog failure after a successful claim:** the slot stays CLAIMED until inventory's lease (`FLASH_SALE_CLAIM_LEASE`) returns it. This is by design.
- **409 refusals and the breaker:** they are `HttpClientErrorException`, so the existing `ignore-exceptions` config means they neither trip the breaker nor get retried.
