### Task 4: Web chờ đơn vừa đặt

**Files:**
- Create: `web/src/main/resources/templates/buyer/order-pending.html`
- Modify: `OrderPageController.java`, `FlashSalePageController.java`, `templates/buyer/checkout-result.html`
- Test: `OrderPageTests`, `FlashSalePageTests`, `CartPageTests`

**Interfaces:**
- Produces: `/orders/{id}?placed=N`, `N` là số lần đã thử, bắt đầu từ 1.

- [ ] **Step 1: Viết test (chưa đạt).** API trả `404` trong ba test đầu.

  ```java
  @Test
  void placedOrder_notInTheReadModelYet_showsWaitingPageThatReloads() {
      // GET /orders/{id}?placed=1
      assertThat(result).hasStatusOk();
      assertThat(result).hasHeader("Refresh", "1; url=/orders/" + ORDER + "?placed=2");
      assertThat(result).bodyText().contains("Đang ghi nhận đơn");
  }

  @Test
  void placedOrder_stillMissingAfterTenTries_shows404() {
      // GET /orders/{id}?placed=10
      assertThat(result).hasStatus(HttpStatus.NOT_FOUND);
      assertThat(result).doesNotContainHeader("Refresh");
  }

  @Test
  void statusPoll_orderNotInTheReadModelYet_changesNothing() {
      // GET /orders/{id}/status, HX-Request: true
      assertThat(result).hasStatus(HttpStatus.NO_CONTENT);
      assertThat(result).doesNotContainHeader("HX-Retarget");
  }
  ```

  Thêm `placedOrder_found_showsTheOrderPage` (API `200`, `?placed=3`: trang đơn, không có header `Refresh`) và `placedOrder_apiDown_isNotTreatedAsWaiting` (API `503`, `?placed=1`: `503`, không có `Refresh`). `orderPage_ofAnotherBuyer_shows404` giữ nguyên. `FlashSalePageTests`: redirect thành `/orders/<id>?placed=1`. `CartPageTests`: link "Xem đơn" chứa `/orders/<id>?placed=1`.

- [ ] **Step 2: Chạy để thấy fail.** Run: `./mvnw -B -pl web test`. Expected: FAIL ở các test mới.

- [ ] **Step 3: Viết code.**
  - `order(UUID id, @Nullable Integer placed, Model model, HttpServletResponse response)`: chỉ bắt `ApiException` có `status() == 404`, và chỉ khi `placed` từ 1 đến 9; trường hợp khác ném lại.
  - `order-pending.html`: `layout`, tiêu đề `Đang ghi nhận đơn…`, dòng `Đơn đã được đặt. Trang sẽ tự hiện chi tiết sau giây lát.`, link tới `/orders`.
  - `status`: `404` thì đặt mã `204` và trả view `fragments/alert :: empty`. Không trả `null`: Spring sẽ đoán tên view từ URL. HTMX không thay nội dung khi nhận `204`, nên phần tử cũ tiếp tục hỏi mỗi 3 giây.

- [ ] **Step 4: Chạy lại.** Expected: PASS.

- [ ] **Step 5: Commit.** `feat(web): wait for an order the read model has not seen yet`

---

