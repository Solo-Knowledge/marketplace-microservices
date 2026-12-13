### Task 5: Web: khung sale, "Mua ngay", form tạo đợt sale

**Files:**
- Create: `buyer/FlashSalePageController.java`, `seller/SellerFlashSaleController.java`, `templates/seller/flash-sale.html`; test `FlashSalePageTests.java`, `SellerFlashSalePageTests.java`
- Modify: `api/{ApiDtos,MarketplaceApi,ApiClientConfig,ApiException,ApiErrorAdvice}.java`, `buyer/ProductPageController.java`, `templates/{layout,buyer/product,buyer/order,seller/products}.html`, `application.yml` (`marketplace.web.zone`), test `ProductPageTests.java`, `OrderPageTests.java`

**Interfaces:**
- Consumes: `GET`/`POST /api/inventory/flash-sales` (Task 1), `POST /api/flash-sales/{id}/orders` (Task 4), `code` trong ProblemDetail (Task 2).
- Produces:
  - `MarketplaceApi`:
    - `List<FlashSale> listFlashSales(@RequestParam UUID productId)`;
    - `FlashSale createFlashSale(@RequestBody CreateFlashSale request)`;
    - `OrderDetail buyNow(@PathVariable UUID saleId)`, gọi `POST /flash-sales/{saleId}/orders`.
  - `ApiException.code(): @Nullable String`.

- [ ] **Step 1: Viết test (failing).** Câu chữ phải đúng từng ký tự như sau (spec 7.6):

  | Trường hợp | Câu |
  |---|---|
  | `SOLD_OUT` | `Đã hết suất. Suất có thể mở lại nếu người mua trước không thanh toán.` |
  | `SALE_NOT_OPEN` | `Đợt sale chưa bắt đầu hoặc đã kết thúc.` |
  | `ALREADY_USED` | `Bạn đã dùng lượt mua của đợt sale này.` |
  | `429` (mọi trang) | `Bạn thao tác quá nhanh, thử lại sau vài giây.` |

  ```java
  // ProductPageTests
  @Test void product_withOpenSale_showsTheSaleBoxAndBuyNow() {
      // "⚡ Flash sale", giá sale, giá thường trong <s>, "Còn khoảng 7/10 suất", data-countdown-to == endsAt, nút "Mua ngay"
  }
  @Test void product_withScheduledSale_showsTheCountdownWithoutTheButton() { /* data-countdown-to == startsAt; không có "Mua ngay" */ }
  @Test void product_withoutSale_hasNoSaleBox() { }
  @Test void product_whenSalesCannotBeRead_stillShowsTheProduct() { /* listFlashSales trả 503 → trang 200, không có khung sale */ }
  // FlashSalePageTests
  @Test void buyNow_redirectsToTheOrder() { /* POST /flash-sales/{id}/buy?productId= → 302 /orders/{orderId} */ }
  @ParameterizedTest @CsvSource({"SOLD_OUT,…", "SALE_NOT_OPEN,…", "ALREADY_USED,…"}) // câu theo bảng
  void buyNow_refused_returnsToTheProductWithTheMessage(String code, String message) { /* 302 /products/{productId}; flash attribute hiện câu */ }
  @Test void buyNow_tooFast_showsTheRateLimitMessage() { /* 429 → câu 429 */ }
  // SellerFlashSalePageTests
  @Test void createSale_convertsLocalTimeToInstant() { /* form startsAt "2026-12-20T20:00" → request startsAt "2026-12-20T13:00:00Z" */ }
  @Test void createSale_rejected_showsTheErrorNextToTheForm() { /* API 422 → trang form, detail hiện trong form-error */ }
  // OrderPageTests
  @Test void order_fromAFlashSale_isLabelled() { /* flashSaleId khác null → "Flash sale" */ }
  ```

- [ ] **Step 2: Chạy test, xác nhận fail.**
  Run: `./mvnw -B -pl web verify -Dtest='ProductPageTests,FlashSalePageTests,SellerFlashSalePageTests,OrderPageTests' -Dsurefire.failIfNoSpecifiedTests=false`
  Expected: FAIL.

- [ ] **Step 3: Cài đặt.**
  - `ApiClientConfig.toApiException` đọc `problem.path("code")`. `ApiErrorAdvice`: `status == 429` thì dùng câu `429` thay cho `detail`.
  - `ApiDtos.FlashSale(UUID id, UUID productId, UUID shopId, BigDecimal price, int quota, int remaining, Instant startsAt, Instant endsAt, String status)` và `CreateFlashSale(UUID productId, BigDecimal price, int quota, Instant startsAt, Instant endsAt)`. `OrderSummary`, `OrderDetail` thêm `@Nullable UUID flashSaleId`.
  - `ProductPageController.product`: `flashSale` = phần tử đầu của `listFlashSales`, hoặc `null` nếu rỗng hay `ApiException`.
  - `buyer/product.html`: khung theo bản phác ở spec 7.6.
    - Dòng đếm: `Còn khoảng {remaining}/{quota} suất · ` cộng span `data-countdown-to` (`endsAt` khi `OPEN`, `startsAt` khi `SCHEDULED`) và `data-countdown-prefix` (`kết thúc sau `, `bắt đầu sau `).
    - Nút là form `POST /flash-sales/{id}/buy?productId=`, chỉ hiện cho `hasRole('BUYER')` khi `OPEN`.
  - `layout.html`: trong `tick()` hiện có, thêm vòng lặp cho `[data-countdown-to]`, ghi `prefix + mm:ss`. Hết giờ thì tải lại trang một lần, để khung chuyển trạng thái.
  - `FlashSalePageController`: thành công thì redirect tới trang đơn. `ApiException` `409` có `code` trong bảng, hay `429`, thì redirect về trang sản phẩm với flash attribute `alert` (dùng fragment `alert` có sẵn). Lỗi khác để `ApiErrorAdvice` xử lý.
  - `SellerFlashSaleController`:
    - `GET`/`POST /seller/products/{id}/flash-sales`, trang `seller/flash-sale.html` với các trường giá, số suất, `datetime-local` bắt đầu và kết thúc;
    - đổi giờ bằng `ZoneId.of("${marketplace.web.zone:Asia/Ho_Chi_Minh}")`;
    - thành công thì redirect về trang sản phẩm của shop; lỗi form thì hiện như các form hiện có.
    
    `seller/products.html` thêm liên kết "Tạo flash sale" ở mỗi dòng.
  - `buyer/order.html`: nhãn `Flash sale` cạnh trạng thái khi `flashSaleId` khác null.

- [ ] **Step 4: Chạy toàn bộ test của web.**
  Run: `./mvnw -B -pl web verify`
  Expected: BUILD SUCCESS.

- [ ] **Step 5: Commit.**

  ```bash
  git add web
  git commit -m "feat(web): flash sale box with Buy now on the product page, a form for sellers, a label on orders"
  ```

