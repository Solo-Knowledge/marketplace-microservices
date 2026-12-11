### Task 4: Web: nhãn giao hàng

**Files:**
- Modify: `web/src/main/java/com/marketplace/web/api/{OrderLabels,ApiDtos}.java`, `web/src/main/java/com/marketplace/web/seller/SellerOrderController.java`, `web/src/main/resources/templates/buyer/order.html`
- Test: `web/src/test/java/com/marketplace/web/api/OrderLabelsTests.java`, `web/src/test/java/com/marketplace/web/seller/SellerOrderPageTests.java`, test trang chi tiết đơn của người mua đang có (tìm bằng `grep -rl "order.html\|/orders/" web/src/test`)

**Interfaces:**
- Consumes: field `trackingCode` của `GET /api/orders/{id}` (Task 1).
- Produces: `ApiDtos.OrderDetail` có thêm `@Nullable String trackingCode`.

- [ ] **Step 1: Viết test hỏng.**
  - `OrderLabelsTests`: `status("SHIPPING") == "Đang giao"`, `status("DELIVERED") == "Đã giao"`. `inProgress` đúng `true` với `PENDING`, `RESERVED`, `PAYING`, `SELLER_CONFIRMED`, `SHIPPING`, và `false` với `PAID`, `DELIVERED`, `CANCELLED`. `PAID` không nằm trong danh sách của spec 7.9, nên giữ là `false`.
  - Test trang chi tiết đơn:
    - đơn `SHIPPING` có `trackingCode` `MP3F9A0C21BE` thì HTML chứa `Mã vận đơn: MP3F9A0C21BE`;
    - đơn `DELIVERED` cũng hiện mã;
    - đơn `PAID` không có dòng đó.
  - `SellerOrderPageTests`: bộ lọc có thêm option `SHIPPING` ("Đang giao") và `DELIVERED` ("Đã giao").

- [ ] **Step 2: Chạy test, phải hỏng.**
  Run: `./mvnw -B -pl web -am test`
  Expected: FAIL ở các test vừa thêm.

- [ ] **Step 3: Cài đặt.**
  - `STATUSES` thêm 2 nhãn. `Map.of` chỉ nhận tối đa 10 cặp, nên 8 cặp vẫn dùng được.
  - `inProgress` theo danh sách ở Step 1.
  - `FILTERS` thêm `"SHIPPING", "DELIVERED"` sau `"SELLER_CONFIRMED"`.
  - Trong fragment `status-text`, thêm `<span th:if="${order.trackingCode}" th:text="|· Mã vận đơn: ${order.trackingCode}|">`.

- [ ] **Step 4: Chạy test, phải qua.**
  Run: `./mvnw -B -pl web -am verify`
  Expected: PASS.

- [ ] **Step 5: Commit.**

  ```bash
  git add web
  git commit -m "feat(web): shipping and delivered labels, tracking code on the order page"
  ```

---

