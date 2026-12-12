### Task 3: order-service: giỏ từ cart-service, chống checkout trùng

**Files:**
- Create: `order-service/src/main/resources/db/migration/V5__checkouts.sql`, `order-service/src/main/java/com/marketplace/order/Checkouts.java`, `order-service/src/main/java/com/marketplace/order/remote/{CartClient,CartDtos,Carts}.java`
- Modify: `CheckoutService.java`, `CheckoutController.java`, `Order.java`, `OrderSnapshot.java`, `OrderRepository.java`, `remote/Monolith.java`, `remote/MonolithClient.java`, `remote/MonolithDtos.java`, `remote/RemoteClientsConfig.java`, `src/main/resources/application.yml`
- Test: `order-service/src/test/java/com/marketplace/order/{CheckoutTests,MonolithStubs}.java`

**Interfaces:**
- Consumes: `GET /internal/carts/{buyerId}` → `{version, lines[{productId, quantity}]}` (Task 1).
- Produces:
  - `remote/Carts.cartOf(String buyerId): CartDtos.CartView`, với `public record CartView(long version, List<CartLine> lines)` và `public record CartLine(UUID productId, int quantity)`. Không gọi được thì `503`, `detail` = `"The cart could not be read, try again"`.
  - `Monolith` chỉ còn `products(...)`; câu `503` của nó đổi thành `"The product details could not be read, try again"`.
  - `CheckoutService.checkout(String buyerId, @Nullable String idempotencyKey): CheckoutResult`, với `record CheckoutResult(CheckoutResponse response, boolean replayed)`.
  - Event của Order có field `cartVersion` (Task 2 đọc nó).

- [ ] **Step 1: Migration `V5__checkouts.sql`.**

  ```sql
  -- One row per checkout that created orders: what makes a second checkout of the same cart, or a resent
  -- request with the same Idempotency-Key, return the first one's orders (phase 5 design, 4.5 and 7.2).
  CREATE TABLE checkouts (
      checkout_id     UUID         PRIMARY KEY,
      buyer_id        VARCHAR(64)  NOT NULL,
      cart_version    BIGINT       NOT NULL,
      idempotency_key VARCHAR(100),
      created_at      TIMESTAMPTZ  NOT NULL DEFAULT now(),
      CONSTRAINT uq_checkouts_cart_version UNIQUE (buyer_id, cart_version),
      CONSTRAINT uq_checkouts_idempotency_key UNIQUE (buyer_id, idempotency_key)
  );
  ALTER TABLE orders ADD COLUMN cart_version BIGINT;
  CREATE INDEX idx_orders_checkout ON orders (checkout_id);
  ```

- [ ] **Step 2: Sửa test helper.**
  - `MonolithStubs.cart(String buyerId, long version, CartItem... items)` trả `{"version":…, "lines":[…]}`.
  - Thêm hằng `CART_URL = "spring.http.serviceclient.cart.base-url"`. Các test class dùng `MonolithStubs` khai báo `@ConfigureWireMock(name = "monolith", baseUrlProperties = {MonolithStubs.MONOLITH_URL, MonolithStubs.CART_URL})`: cùng một WireMock giả cả hai service, vì đường dẫn không trùng nhau.
  - Mọi lời gọi `cart(...)` hiện có truyền thêm một phiên bản (ví dụ `1`).

- [ ] **Step 3: Viết test (failing)** trong `CheckoutTests`.
  - Bỏ `@Disabled` khỏi `checkoutTwiceAtOnce_createsOrdersOnce`. Assert thêm: cả hai câu trả lời là `200` và cùng `checkoutId`.
  - Thêm các test sau:

  ```java
  @Test void checkout_sameCartVersionAgain_replaysTheSameOrders() {
      // cart b1 version 7; checkout → 200; checkout lần 2 (giỏ vẫn version 7) → 200, cùng checkoutId,
      // header Idempotent-Replayed == "true"; orders.count() == 1; orders.outbox("OrderPlaced") có 1 dòng
  }
  @Test void checkout_sameKeyAfterCartCleared_replaysWithoutReadingTheCart() {
      // header Idempotency-Key: k1 → 200; stub giỏ đổi thành version 8, rỗng; gửi lại với k1 → 200 cùng checkoutId, replayed;
      server.verify(1, getRequestedFor(urlPathEqualTo("/internal/carts/b1")));
  }
  @Test void checkout_differentKeysSameCartAtOnce_createsOrdersOnce() { /* 2 luồng, key k1 và k2, cùng version → cả hai 200 cùng checkoutId; orders.count() == 1 */ }
  @Test void checkout_noKey_afterCartCleared_is422() { /* giỏ rỗng → 422 "Cart is empty", không có dòng checkouts mới */ }
  @Test void replay_showsTheOrdersCurrentStatus() { /* checkout, đổi đơn sang RESERVED qua Orders helper, replay → $.orders[0].status == "RESERVED" */ }
  @Test void checkout_writesCartVersionIntoTheOrderAndItsEvents() { /* version 42 → orders.cart_version = 42; payload OrderPlaced có $.cartVersion == 42 */ }
  @Test void checkout_badIdempotencyKey_is400() { /* key 101 ký tự, và key có dấu cách → 400 problem; không đọc giỏ */ }
  @Test void checkout_cartServiceDown_returns503AndCreatesNothing() { /* đổi tên từ checkout_monolithDown_…; assert detail "The cart could not be read, try again" */ }
  ```

- [ ] **Step 4: Chạy test, xác nhận fail.**
  Run: `./mvnw -B -pl order-service -am verify -Dtest=CheckoutTests -Dsurefire.failIfNoSpecifiedTests=false`
  Expected: FAIL.

- [ ] **Step 5: Cài đặt.**
  - `remote/CartClient`: `@GetExchange("/internal/carts/{buyerId}") CartDtos.CartView cart(@PathVariable String buyerId)`.
  - `RemoteClientsConfig`: thêm `@ImportHttpServices(group = "cart", types = CartClient.class)`.
  - `remote/Carts`: như `Monolith.call`, `TARGET = "cart"`.
  - `application.yml`:
    - `spring.http.serviceclient.cart` (base-url theo Global Constraints, connect 1s, read 2s);
    - `resilience4j` thêm instance `cart` cho circuitbreaker, bulkhead, retry, cùng cấu hình với `monolith`.
  - Xoá phần giỏ khỏi `MonolithClient` và `MonolithDtos`.
  - `Order`: field `@Nullable Long cartVersion` (cột `cart_version`), thêm tham số vào cuối constructor. `OrderSnapshot` thêm `@Nullable Long cartVersion` ngay sau `trackingCode`.
  - `OrderRepository.findByCheckoutIdOrderByCreatedAtAscIdAsc(UUID checkoutId): List<Order>`.
  - `Checkouts` (JdbcTemplate):
    - `Optional<UUID> byKey(String buyerId, String key)`;
    - `Optional<UUID> byCartVersion(String buyerId, long cartVersion)`;
    - `void record(UUID checkoutId, String buyerId, long cartVersion, @Nullable String key)`.
  - `CheckoutService.checkout`, đúng thứ tự spec 7.2:
    1. có key và `byKey` thấy: trả lại;
    2. `carts.cartOf`; `byCartVersion` thấy: trả lại;
    3. giỏ rỗng: `422 "Cart is empty"`;
    4. tra sản phẩm, rồi trong **một transaction** tạo các đơn (mang `cartVersion`) và `checkouts.record(...)`.

    Transaction ném `DuplicateKeyException` thì tra lại theo key (nếu có) rồi theo phiên bản giỏ, và trả kết quả đó. Vẫn không thấy thì ném tiếp lỗi gốc.
    Trả lại = `CheckoutResponse(checkoutId, findByCheckoutId…(…).map(CheckoutOrder::from))`, `replayed = true`.
  - `CheckoutController`: `@RequestHeader(name = "Idempotency-Key", required = false)`, kiểm tra theo Global Constraints (sai thì `ResponseStatusException(BAD_REQUEST, "Idempotency-Key must be 1 to 100 printable ASCII characters")`). Trả `ResponseEntity` kèm header `Idempotent-Replayed: true` khi `replayed`.

- [ ] **Step 6: Chạy toàn bộ test của order-service.**
  Run: `./mvnw -B -pl order-service -am verify`
  Expected: BUILD SUCCESS, không còn test nào `@Disabled` trong `CheckoutTests`.

- [ ] **Step 7: Commit.**

  ```bash
  git add order-service
  git commit -m "feat(order): checkout reads the cart service and returns the first checkout's orders for the same cart or Idempotency-Key"
  ```

