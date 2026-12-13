### Task 4: Order: "Mua ngay" và cart bỏ qua đơn sale

**Files:**
- Create: `V6__flash_sale_orders.sql`, `FlashSaleOrderController.java`, `FlashSaleOrders.java`, `remote/{InventoryClient,Inventory,InventoryDtos}.java`; test `FlashSaleOrderTests.java`, `InventoryStubs.java`
- Modify: `Order.java`, `OrderSnapshot.java`, `OrderDtos.java`, `OrderRepository.java`, `OrderService.java`, `InventoryReplyListener.java`, `SagaCommands.java`, `SecurityConfig.java`, `remote/RemoteClientsConfig.java`, `application.yml`, test `ReservationSagaTests.java`; `cart-service/.../OrderPlacedListener.java`, `OrderPlacedListenerTests.java`

**Interfaces:**
- Consumes: `POST /internal/flash-sales/{id}/claims` (Task 2); `ReserveStock` có `flashSaleId`, `buyerId` (Task 3).
- Produces:
  - `POST /api/flash-sales/{saleId}/orders` (buyer) theo Hợp đồng; `409` mang lại đúng `code` của Inventory.
  - `OrderResponse`, `OrderSummary` thêm `@Nullable UUID flashSaleId`.
  - `Order.forFlashSale(UUID flashSaleId, String buyerId, UUID shopId, String shopName, String sellerId, OrderLine line): Order` (`checkoutId` ngẫu nhiên, `cartVersion` null), `boolean isFlashSale()`.
  - `OrderService.stockReserved(UUID orderId, Instant now)`: thay cho `(UUID, Instant paymentDeadline)`.

- [ ] **Step 1: Migration `V6__flash_sale_orders.sql`.**

  ```sql
  ALTER TABLE orders ADD COLUMN flash_sale_id UUID;
  -- One order per buyer per flash sale (phase 5 design, 7.2): a second "Buy now" returns the first order.
  CREATE UNIQUE INDEX uq_orders_flash_sale_buyer ON orders (flash_sale_id, buyer_id) WHERE flash_sale_id IS NOT NULL;
  ```

- [ ] **Step 2: Viết test (failing).**
  - `InventoryStubs`: stub `POST /internal/flash-sales/{id}/claims` trả `200`, `409` kèm `code`, `404`, `500`, lỗi kết nối. Inventory giả bằng WireMock như `MonolithStubs`, với `spring.http.serviceclient.inventory.base-url` trỏ vào WireMock.
  - `FlashSaleOrderTests`:

  ```java
  @Test void buyNow_claimed_createsAPendingOrderAtTheSalePrice() {
      // claim → 200 {flashSaleId, productId, price 29.00}; monolith trả sản phẩm giá 59.00
      // → 200, $.status PENDING, $.flashSaleId == saleId, một dòng số lượng 1, unitPrice 29.00, total 29.00
      // outbox: ReserveStock {orderId, lines[{productId, 1}], flashSaleId, buyerId}; OrderPlaced {flashSaleId, cartVersion null}
  }
  @ParameterizedTest @ValueSource(strings = {"SOLD_OUT", "SALE_NOT_OPEN", "ALREADY_USED"})
  void buyNow_refused_is409WithTheSameCode_andNoOrder(String code) { /* $.code == code; không có đơn, không có dòng outbox */ }
  @Test void buyNow_again_returnsTheSameOrder() { /* hai lần → cùng $.id; 1 đơn trong DB */ }
  @Test void buyNow_twiceAtOnce_createsOneOrder() { /* 5 luồng cùng người mua → 5 × 200, cùng id, 1 đơn */ }
  @Test void buyNow_inventoryFailsOnce_isRetried() { /* 500 rồi 200 → 200, 2 request tới stub */ }
  @Test void buyNow_inventoryDown_is503_andNoOrder() { }
  @Test void buyNow_catalogDown_is503_andNoOrder() { }
  @Test void buyNow_unknownSale_is404() { }
  @Test void buyNow_asSeller_is403() { }
  ```

  - `ReservationSagaTests` thêm:

  ```java
  @Test void stockReserved_flashSaleOrder_hasFiveMinutesToPay() { /* paymentDeadline trong [now+5m−5s, now+5m+5s] */ }
  ```

    Test hạn 15 phút hiện có của đơn thường giữ nguyên.
  - `cart-service` `OrderPlacedListenerTests` thêm:

  ```java
  @Test void orderPlaced_flashSaleOrder_isIgnored() { /* flashSaleId có, cartVersion null → giỏ không đổi, không có gì vào order-events-dlt */ }
  ```

- [ ] **Step 3: Chạy test, xác nhận fail.**
  Run: `./mvnw -B -pl order-service,cart-service -am verify -Dtest='FlashSaleOrderTests,ReservationSagaTests,OrderPlacedListenerTests' -Dsurefire.failIfNoSpecifiedTests=false`
  Expected: FAIL.

- [ ] **Step 4: Cài đặt.**
  - `RemoteClientsConfig`: thêm `@ImportHttpServices(group = "inventory", types = InventoryClient.class)`. `application.yml`: service client `inventory`, `marketplace.order.flash-sale-payment-deadline`, Resilience4j `inventory` theo Global Constraints.
  - `Inventory.claim(UUID saleId, String buyerId): Claim`, gọi qua `ResilientCalls.retryable("inventory", …)`. Giành suất idempotent theo người mua nên thử lại được.
    - `409`: đọc `ProblemDetail` của body và ném `ConflictException(detail, code)`.
    - `404`: `NotFoundException("Flash sale", saleId)`.
    - Mọi lỗi khác (như `Carts`): `503` `"The flash sale could not be reached, try again"`.
  - `FlashSaleOrders.buyNow(UUID saleId, String buyerId): OrderResponse`, theo thứ tự của spec 7.2:
    1. gọi `Inventory.claim`;
    2. tra `Monolith.products(List.of(productId))`; sản phẩm không còn thì `422`;
    3. trong một transaction: `Order.forFlashSale` với giá sale, `commands.reserveStock(order)`, `events.publish(order, "OrderPlaced")`.
    
    `DataIntegrityViolationException` trên `uq_orders_flash_sale_buyer` thì đọc lại đơn đó (`OrderRepository.findByFlashSaleIdAndBuyerId`) và trả nó.
  - `SagaCommands.reserveStock` thêm `flashSaleId` và `buyerId` vào `ReserveStock`. `OrderSnapshot` và hai DTO thêm `flashSaleId`.
  - `OrderService.stockReserved(orderId, now)` chọn hạn theo `order.isFlashSale()`. `InventoryReplyListener` truyền `Instant.now()` và bỏ `@Value` hạn chót.
  - `SecurityConfig`: `POST /api/flash-sales/*/orders` `hasRole("BUYER")`.
  - `cart-service` `OrderPlaced` thêm `UUID flashSaleId`. Khác null thì `return` trước khi kiểm tra `cartVersion`.

- [ ] **Step 5: Chạy toàn bộ test hai module.**
  Run: `./mvnw -B -pl order-service,cart-service -am verify`
  Expected: BUILD SUCCESS.

- [ ] **Step 6: Commit.**

  ```bash
  git add order-service cart-service
  git commit -m "feat(order): Buy now claims a flash sale slot from inventory, then places one order at the sale price"
  ```

