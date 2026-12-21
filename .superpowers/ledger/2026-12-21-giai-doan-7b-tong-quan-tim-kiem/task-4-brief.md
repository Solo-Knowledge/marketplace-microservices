### Task 4: Web — trang tổng quan của shop

**Files:**
- Create: `web/…/seller/SellerOverviewController.java`, `templates/seller/overview.html`; test `SellerOverviewPageTests.java`
- Modify: `MarketplaceApi.java`, `ApiDtos.java`, `ApiJson.java`, `templates/seller/{shops,orders,products}.html`

**Interfaces:**
- Consumes: JSON của Task 2; `SellerOrderController.FILTERS`, `CATALOG_DOWN`; bộ lọc `status` của trang đơn.
- Produces: `ShopSummary getShopSummary(UUID shopId, @Nullable String from, @Nullable String to)`; trang `GET /seller/shops/{shopId}/overview?from=&to=`.

- [ ] **Step 1: Viết `SellerOverviewPageTests` (chưa đạt).**

  | Test | Khẳng định |
  |---|---|
  | `overview_showsFiguresAndLinksToFilteredOrders` | `Chờ thanh toán`, `Cần chuẩn bị`, tổng `1,250.00`, `42 đơn`, sản phẩm bán chạy; link `/seller/shops/<id>/orders?status=PAID` |
  | `overview_hidesDaysWithoutPayments` | `byDay` ba ngày, một ngày 0: hai dòng, và câu `Ngày không có đơn trả tiền được ẩn.` |
  | `overview_withoutSales_saysSo` | `Chưa có đơn nào được trả tiền trong khoảng này.`, không có thanh nào |
  | `overview_passesTheRange_andLeavesOutBlanks` | API nhận đúng `from`; `to` rỗng thì không gửi |
  | `overview_defaultRange_fillsTheForm` | hai ô ngày mang `from`, `to` mà API trả |
  | `overview_rejectedRange_showsTheReasonAndKeepsTheInput` | API `400`: `200`, có `detail`, giữ ngày đã gõ, không có số liệu |
  | `overview_ofShopThatIsNotMine_shows404` | `404` |
  | `overview_whenCatalogIsDown_stillShowsFigures` | tiêu đề dùng mã shop, có `CATALOG_DOWN` |
  | `overview_needsTheSellerRole` | người mua bị từ chối, như các trang `/seller/**` khác |

- [ ] **Step 2: Chạy để thấy fail.**
  Run: `./mvnw -B -pl web -am test -Dtest=SellerOverviewPageTests -Dsurefire.failIfNoSpecifiedTests=false`
  Expected: FAIL.

- [ ] **Step 3: Viết code** theo bản phác ở mục 7.4 của spec.
  - Trạng thái: bảy giá trị khác rỗng của `FILTERS`, theo thứ tự đó, kể cả số 0. Nhãn lấy từ `labels.status`, riêng `PAID` là `Cần chuẩn bị`. Bỏ `PENDING`: nó chỉ kéo dài trong chốc lát và trang đơn không lọc theo nó.
  - Mỗi ngày một dòng: ngày `dd/MM`, `<progress th:max="ngày cao nhất" th:value="doanh thu ngày">`, số tiền, `(n đơn)`. Khoảng ngày qua hai năm thì ngày là `dd/MM/yyyy`.
  - Tiền định dạng như các trang hiện có (`1,250.00`).
  - Ghi dưới tiêu đề doanh thu: `Tính theo ngày trả tiền, giờ Việt Nam.`
  - Link `Tổng quan` ở `shops.html`, `orders.html`, `products.html`.

- [ ] **Step 4: Chạy lại cả module.** Run: `./mvnw -B -pl web -am test`. Expected: PASS.

- [ ] **Step 5: Commit.** `feat(web): shop overview for sellers`

---

