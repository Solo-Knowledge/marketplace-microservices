### Task 3: Web — dòng thời gian và ô tìm kiếm

**Files:**
- Modify: `web/…/api/{ApiDtos,MarketplaceApi,OrderLabels}.java`, `PageLinks.java`, `buyer/OrderPageController.java`, `seller/SellerOrderController.java`, `templates/buyer/order.html`, `templates/seller/orders.html`
- Test: `OrderPageTests`, `SellerOrderPageTests`, `OrderLabelsTests`, `ApiJson`, `PageLinksTests` (mới)

**Interfaces:**
- Consumes: JSON của Task 1.
- Produces:
  - `ApiDtos.TimelineEntry` cùng field như Task 1; `OrderDetail` thêm field cuối `@Nullable List<TimelineEntry> timeline` (vắng mặt ở phản hồi của `POST` và ở danh sách của người bán).
  - `Page<OrderDetail> MarketplaceApi.listShopOrders(@PathVariable UUID shopId, @RequestParam MultiValueMap<String, String> filters, @RequestParam int page, @RequestParam int size)`; `filters` không chứa giá trị rỗng.
  - `@Nullable String OrderLabels.event(TimelineEntry entry)`, `null` nghĩa là không hiện.

- [ ] **Step 1: Viết test (chưa đạt).**
  - `OrderLabelsTests.timelineLabels`:

    | `type` | Nhãn |
    |---|---|
    | `OrderPlaced` | `Đã đặt hàng` |
    | `OrderReserved` | `Đã giữ hàng` |
    | `OrderPaymentStarted` | `null` (dòng kết quả ngay sau nó đã đủ, như bản phác ở mục 7.4 của spec) |
    | `OrderPaymentFailed`, `INSUFFICIENT_FUNDS` | `Thanh toán không thành công: ví không đủ tiền` |
    | `OrderPaid` | `Đã thanh toán` |
    | `OrderSellerConfirmed` | `Người bán đã chuẩn bị hàng` |
    | `OrderShipped`, mã `MP123` | `Đang giao · Mã vận đơn: MP123` |
    | `OrderDelivered` | `Đã giao` |
    | `OrderCancelled`, `OUT_OF_STOCK` | `Đã huỷ · Hết hàng` |
    | loại lạ, `status` `RETURNED` | `RETURNED` |

    Lý do, lỗi hay mã vận đơn vắng mặt thì bỏ phần sau dấu `:` hoặc `·`.
  - `OrderPageTests`: `orderPage_showsTheTimeline` (hai dòng, đúng thứ tự, giờ Việt Nam theo `labels.time`); `orderPage_withoutTimeline_stillRenders` (JSON không có field); `statusPoll_whenStatusMoved_alsoSendsTheTimeline` (body có `id="order-timeline-<id>"` và `hx-swap-oob`); `statusPoll_whenNothingMoved_sendsNoTimeline`.
  - `PageLinksTests.reservedCharactersInAFilter_surviveThePageLink`: `prefix("/x", Map.of("q", "50% + quà & {thẻ}"))` cộng `page=1`, đọc lại bằng `UriComponentsBuilder` rồi giải mã, cho đúng chuỗi ban đầu; chuỗi thô chứa `%2B`, `%26`, `%25`.
  - `SellerOrderPageTests`: `ordersPage_passesEveryFilter` (API nhận `q`, `from`, `to`, `minTotal`, `maxTotal`, `status`, và `q` = `áo & 50%+` tới nơi nguyên vẹn; ô nhập giữ giá trị); `ordersPage_leavesOutBlankFilters`; `ordersPage_keepsFiltersInPageLinks` (2 trang); `ordersPage_rejectedFilter_showsTheReasonAndKeepsTheInput` (API `400`: trang `200`, có `detail`, giữ giá trị đã gõ, không có bảng); `ordersPage_noMatch_saysSo` (`Không có đơn nào khớp bộ lọc.`; không lọc thì vẫn `Chưa có đơn nào.`).

- [ ] **Step 2: Chạy để thấy fail.** Run: `./mvnw -B -pl web -am test`. Expected: FAIL ở các test mới.

- [ ] **Step 3: Viết code.**
  - `PageLinks.prefix`: khai báo `queryParam(name, "{name}")` rồi `.encode().buildAndExpand(values)`. Chỉ cách này mã hoá chặt giá trị, kể cả `+` ([tài liệu Spring](https://docs.spring.io/spring-framework/reference/web/webmvc/mvc-uri-building.html)).
  - `order.html`: `<section>` tiêu đề `Dòng thời gian`, đặt sau bảng hàng, là fragment `timeline(oob)` có `th:id="|order-timeline-${order.id}|"`. `status-update` gửi kèm nó dạng `hx-swap-oob="outerHTML"` khi `changed`, như `status-actions`.
  - `seller/orders.html`: form `GET` gồm `Tên sản phẩm` (`maxlength="100"`), `Từ ngày`, `Đến ngày` (`type="date"`), `Tổng tiền từ`, `đến` (`type="number" min="0" step="0.01"`), trạng thái, nút `Lọc`, link `Bỏ lọc`. Bộ lọc giữ dạng `String` ở controller; kiểm tra là việc của API.
  - API trả lỗi mà `isRejectedInput()` thì đặt `formError` và một trang rỗng, dùng fragment `form-error` sẵn có. Đường xử lý Catalog chết giữ nguyên.

- [ ] **Step 4: Chạy lại.** Expected: PASS.

- [ ] **Step 5: Commit.** `feat(web): order timeline and seller order search`

---

