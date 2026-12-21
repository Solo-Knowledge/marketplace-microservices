### Task 2: API tổng quan của shop

**Files:**
- Create: `ShopSummaries.java`, `SummaryDtos.java`; test `ShopSummaryTests.java`
- Modify: `DayRange.java`, `OrderController.java`, `gateway/…/GatewayRoutingTests.java`

**Interfaces:**
- Consumes: `DayRange` của Task 1.
- Produces:
  - `static DayRange DayRange.forSummary(@Nullable LocalDate from, @Nullable LocalDate to, LocalDate today)`: thiếu `to` thì là `today`; thiếu `from` thì là `to` trừ 29 ngày; quá 366 ngày (tính cả hai đầu) ném `400`.
  - `ShopSummary ShopSummaries.of(UUID shopId, String sellerId, DayRange range)`.
  - `ShopSummary(LocalDate from, LocalDate to, Map<String, Long> statusCounts, Revenue revenue, List<TopProduct> topProducts)`, `Revenue(BigDecimal total, long paidOrders, List<Day> byDay)`, `Day(LocalDate date, BigDecimal total, long paidOrders)`, `TopProduct(UUID productId, String productName, long quantity, BigDecimal revenue)`.
  - `GET /api/seller/shops/{shopId}/orders/summary?from=&to=`.

- [ ] **Step 1: Viết `ShopSummaryTests` (chưa đạt).** Đơn đã trả tiền được nạp bằng `OrderPlaced` rồi `OrderPaid` với `updatedAt` chọn sẵn.

  | Test | Khẳng định |
  |---|---|
  | `summary_ofAShopWithoutOrders_isAllZeros` | `200`; `statusCounts` đủ tám trạng thái, đều 0; `revenue.total` `0.00`; `byDay` đủ số ngày; `topProducts` rỗng |
  | `summary_ofSomeoneElsesShop_isAllZeros` | như trên dù shop có đơn |
  | `summary_countsEveryOrderByCurrentStatus_whateverTheRange` | đơn đặt trước `from` vẫn được đếm |
  | `summary_keepsAStatusItDoesNotKnow` | đơn `RETURNED` hiện thành `statusCounts.RETURNED` = 1 |
  | `summary_revenueFallsOnTheVietnamDayOfPayment` | đặt `2026-12-01T16:30:00Z`, trả `2026-12-01T17:10:00Z`: doanh thu nằm ở `2026-12-02`, ngày `2026-12-01` là 0 |
  | `summary_daysWithoutPayments_areZero` | `from=2026-12-01&to=2026-12-05`, trả tiền ngày 2 và 4: `byDay` có 5 phần tử, đúng thứ tự ngày |
  | `summary_unpaidAndCancelledOrders_earnNothing` | `RESERVED`, `CANCELLED` không vào doanh thu và `topProducts` |
  | `summary_topProducts_byQuantityThenRevenueThenName` | 6 sản phẩm, có cặp bằng số lượng và cặp bằng cả doanh thu: đúng 5 phần tử, đúng thứ tự |
  | `summary_topProductName_isTheNewestOrders` | cùng `productId`, hai tên: lấy tên trên đơn có `created_at` mới nhất trong khoảng |
  | `summary_defaultsToTheLast30Days` | không tham số: `to` = hôm nay giờ Việt Nam, `byDay` có 30 phần tử |
  | `summary_invalidRange_returns400` | 367 ngày; `from` sau `to`; `from=x`; `from` ở tương lai và không có `to` |
  | `summary_366Days_isAccepted` | `200`, `byDay` có 366 phần tử |
  | `summary_needsTheSellerRole` | người mua `403`, không token `401` |

  `GatewayRoutingTests`: thêm `/api/seller/shops/{id}/orders/summary?from=2026-12-01` vào `orderReads_goToOrderQuery`, kiểm tra query string đi nguyên vẹn (test này đạt ngay).

- [ ] **Step 2: Chạy để thấy fail.**
  Run: `./mvnw -B -pl order-query-service -am test -Dtest=ShopSummaryTests -Dsurefire.failIfNoSpecifiedTests=false`
  Expected: FAIL, `404` hoặc `403`.

- [ ] **Step 3: Viết code.**
  - `ShopSummaries.of` chạy ba truy vấn trong một transaction `readOnly`, `REPEATABLE_READ`, để các con số khớp nhau khi event vẫn đang tới.
  - Doanh thu và sản phẩm lọc `paid_at >= :start AND paid_at < :end`; ngày là `(paid_at AT TIME ZONE 'Asia/Ho_Chi_Minh')::date`. Ngày trống điền ở Java.
  - Sản phẩm xếp `quantity DESC, revenue DESC, product_name, product_id`, `LIMIT 5`.
  - `statusCounts` là `LinkedHashMap` theo thứ tự `OrderStatus`, trạng thái lạ nối vào cuối.
  - Rule `GET /api/seller/**` trong `SecurityConfig` đã phủ đường dẫn mới.

- [ ] **Step 4: Chạy lại.** Run: `./mvnw -B -pl order-query-service,gateway -am test`. Expected: PASS.

- [ ] **Step 5: Commit.** `feat(order-query): shop summary with revenue by day and best sellers`

---

