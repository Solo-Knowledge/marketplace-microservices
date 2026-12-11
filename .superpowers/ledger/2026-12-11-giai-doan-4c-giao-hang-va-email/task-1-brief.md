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

