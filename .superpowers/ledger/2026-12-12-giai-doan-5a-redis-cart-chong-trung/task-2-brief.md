### Task 2: Consumer `OrderPlaced` của cart-service

**Files:**
- Create: `common/src/main/java/com/marketplace/common/messaging/KafkaErrorHandling.java`, `cart-service/src/main/java/com/marketplace/cart/{OrderPlacedListener,MessagingConfig}.java`, `cart-service/src/test/java/com/marketplace/cart/OrderPlacedListenerTests.java`
- Modify: `common/src/main/java/com/marketplace/common/messaging/ConsumerConfiguration.java`

**Interfaces:**
- Consumes: `CartStore.removeOrdered(String buyerId, long cartVersion, Collection<UUID> productIds)` (Task 1).
- Produces: `KafkaErrorHandling`, cấu hình dùng được với `@Import` mà không cần JDBC. Nó gồm bean `DefaultErrorHandler kafkaErrorHandler(...)` và `static boolean isTransient(Throwable)`, chuyển nguyên từ `ConsumerConfiguration`. `ConsumerConfiguration` thêm `@Import(KafkaErrorHandling.class)` và chỉ còn bean `IdempotentConsumer`. Các service đang `@Import(ConsumerConfiguration.class)` không phải sửa.

- [ ] **Step 1: Tách `KafkaErrorHandling`.** Chạy lại test của `common` để chắc việc tách không đổi hành vi.
  Run: `./mvnw -B -pl common verify`
  Expected: BUILD SUCCESS (`ConsumerTests` vẫn xanh).

- [ ] **Step 2: Viết `OrderPlacedListenerTests` (failing)** (gửi record lên `order-events` bằng `KafkaTemplate`, với header `message-id`, `message-type`; chờ bằng Awaitility như `monolith/src/test/java/com/marketplace/cart/OrderPlacedListenerTests.java`):

  ```java
  @Test void orderPlaced_removesTheOrderedLinesOfThatBuyerOnly() { /* b1 và b2 cùng có p1; OrderPlaced(b1, cartVersion = phiên bản hiện tại, [p1]) → giỏ b1 không còn p1, giỏ b2 giữ p1 */ }
  @Test void orderPlaced_lineChangedAfterCheckout_isKept() {
      long atCheckout = store.setQuantity(b, p1, 1);
      store.setQuantity(b, p1, 2);                       // thêm lại sau checkout
      send(orderPlaced(b, atCheckout, p1));
      // mốc đồng bộ: ngay sau đó gửi OrderPlaced cho người mua b2 (đã có p2) với CÙNG record key,
      // nên cùng partition và được xử lý sau; chờ tới khi giỏ b2 mất p2, rồi:
      assertThat(store.read(b).lines()).extracting(StoredLine::productId, StoredLine::quantity).containsExactly(tuple(p1, 2));
  }
  @Test void orderPlaced_sameMessageAgain_changesNothing() { /* gửi 2 lần cùng message-id, ở giữa người mua thêm lại p1 → p1 vẫn còn */ }
  @Test void otherOrderEventTypes_areIgnored() { /* OrderReserved mang lines → giỏ không đổi */ }
  @Test void orderPlaced_withoutCartVersion_isDeadLettered() { /* record xuất hiện trên order-events-dlt; giỏ không đổi */ }
  @Test void orderPlaced_withoutBuyerIdOrLines_isDeadLettered() { /* như monolith */ }
  @Test void redisDown_isRetriedThenApplied() { /* pause Redis, gửi OrderPlaced, chờ 3 s, unpause → dòng bị xoá; không có gì trên -dlt */ }
  ```

- [ ] **Step 3: Chạy test, xác nhận fail.**
  Run: `./mvnw -B -pl cart-service -am verify -Dtest=OrderPlacedListenerTests -Dsurefire.failIfNoSpecifiedTests=false`
  Expected: FAIL.

- [ ] **Step 4: Cài đặt.**
  - `MessagingConfig`: `@Import(KafkaErrorHandling.class)`, bean `Topics.consumed(Topics.ORDER_EVENTS)`.
  - `OrderPlacedListener`: `@KafkaListener(topics = Topics.ORDER_EVENTS, groupId = "cart-service")`.
    - Bỏ qua mọi loại khác `OrderPlaced`.
    - Đọc `record OrderPlaced(String buyerId, Long cartVersion, List<Line> lines)` bằng `JsonMapper`. JSON hỏng, thiếu `buyerId`, `cartVersion`, `lines` hay `productId`: ném `InvalidMessageException`.
    - Gọi `store.removeOrdered(...)`. Không có `processed_messages`: việc xoá có điều kiện tự nó idempotent (spec 7.1).
  - `remove-ordered.lua`: với mỗi `productId` có trong hash và có `changedAtVersion ≤ ARGV[cartVersion]` thì `HDEL`. Có xoá ít nhất một dòng thì tăng phiên bản. Trả số dòng đã xoá.

- [ ] **Step 5: Chạy toàn bộ test của cart-service và common.**
  Run: `./mvnw -B -pl common,cart-service -am verify`
  Expected: BUILD SUCCESS.

- [ ] **Step 6: Commit.**

  ```bash
  git add common cart-service
  git commit -m "feat(cart): OrderPlaced removes only the lines unchanged since checkout; error handling without JDBC"
  ```

