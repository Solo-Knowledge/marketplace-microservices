### Task 5: Bỏ phần đọc khỏi order-service

**Files:**
- Create: `order-service/src/main/resources/db/migration/V8__drop_read_indexes.sql`
- Modify: `OrderController`, `OrderService`, `OrderRepository`, `OrderDtos`, `SecurityConfig`; test `OrderApiTests`, `SellerOrderApiTests`, `FlashSaleOrderTests`, `ShippingSagaTests`

**Interfaces:**
- Produces: order-service không còn endpoint `GET` nào dưới `/api`.

- [ ] **Step 1: Viết test (chưa đạt).** Trong `OrderApiTests`:

  ```java
  @Test
  void orderReads_areNotServedHere() {
      var orderId = orders.insert("b1", shopId, "s1", OrderStatus.PAID);

      assertThat(mvc.get().uri("/api/orders").with(buyer("b1"))).hasStatus(HttpStatus.FORBIDDEN);
      assertThat(mvc.get().uri("/api/orders/{id}", orderId).with(buyer("b1"))).hasStatus(HttpStatus.FORBIDDEN);
      assertThat(mvc.get().uri("/api/seller/shops/{id}/orders", shopId).with(seller("s1")))
              .hasStatus(HttpStatus.FORBIDDEN);
  }
  ```

- [ ] **Step 2: Chạy để thấy fail.**
  Run: `./mvnw -B -pl order-service -am test -Dtest=OrderApiTests -Dsurefire.failIfNoSpecifiedTests=false`
  Expected: FAIL, nhận `200`.

- [ ] **Step 3: Xoá phần đọc.**
  - Ba `@GetMapping`, `listForBuyer`, `getForBuyer`, `listForSeller`, `newestFirst`, `NEWEST_FIRST`, ba method `Page<Order>` của repository, record `OrderSummary`, hai rule `GET /api/orders/**` và `GET /api/seller/**`, khối `spring.data.web.pageable`.
  - Xoá các test đọc đã chuyển ở Task 2. `flashSaleOrder_showsItsSaleInTheBuyersList` đổi thành `flashSaleOrder_announcesItsSale`: `$.flashSaleId` trong event `OrderPlaced` ở outbox bằng `saleId`. `getOrder_showsTrackingCode` đổi thành `shipmentDispatched_announcesTheTrackingCode`: `$.trackingCode` trong `OrderShipped` ở outbox bằng `CODE` (bỏ nếu test khác đã khẳng định đúng điều này).
  - Migration:

  ```sql
  -- The order lists are served by order-query-service; nothing here reads by buyer or by shop any more.
  DROP INDEX idx_orders_buyer;
  DROP INDEX idx_orders_seller_shop;
  ```

- [ ] **Step 4: Chạy toàn bộ.** Run: `./mvnw -B verify`. Expected: `BUILD SUCCESS` ở mọi module.

- [ ] **Step 5: Commit.** `refactor(order): drop the order reads, order-query serves them`

---

