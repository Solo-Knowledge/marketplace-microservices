# Giai đoạn 7b — Dòng thời gian, tổng quan, tìm kiếm và phép đo Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Người bán có trang tổng quan và tìm được đơn, người mua thấy dòng thời gian của đơn; độ trễ đọc, tốc độ dựng lại và tốc độ tìm kiếm được đo, ADR-009 chốt kho lưu read model.

**Architecture:**
- Mọi thứ đọc từ các bảng mà 7a đã ghi sẵn (`order_timeline`, `paid_at`, `search_text`): không đổi projection, không phải dựng lại dữ liệu.
- `order-query-service` thêm field `timeline`, bộ lọc cho danh sách của người bán và endpoint `summary`; web hiển thị chúng.
- Index mới chỉ vào migration sau khi phép đo trên 1 triệu đơn, ở một database riêng, cho thấy nó có ích.

**Tech Stack:** Java 25, Spring Boot 4.1.3 (webmvc, jdbc, validation), PostgreSQL 18 (`unaccent`, `pg_trgm`), Thymeleaf + HTMX + Pico CSS, Testcontainers, bash + curl + jq, k6, Grafana.

**Spec:** `docs/superpowers/specs/2026-12-21-giai-doan-7-cqrs-read-model-design.md`: mục 6, 7.4, 7.5 (phần `smoke.sh`), 9, 10 và 11 "7b". Nối tiếp [plan 7a](2026-12-21-giai-doan-7a-tach-phan-doc.md).

## Global Constraints

- Phản hồi cũ chỉ được **thêm** field `timeline`, và chỉ ở `GET /api/orders/{id}`. Danh sách của người mua và của người bán giữ nguyên hình dạng.
- Phân quyền giữ nguyên: đơn của người khác trả `404`; shop của người khác cho danh sách rỗng và tổng quan toàn số 0.
- Order Query không gọi service nào và không đọc database `orders`. Không quyết định nghiệp vụ nào dựa trên read model.
- Truy cập dữ liệu bằng `JdbcClient`, không JPA. Mọi giá trị từ người dùng đi qua tham số, không ghép vào SQL.
- Ngày tính theo `Asia/Ho_Chi_Minh`. `from`, `to` dạng `yyyy-MM-dd`, tính cả hai đầu. Tổng quan mặc định 30 ngày gần nhất, tối đa 366 ngày. `q` tối đa 100 ký tự.
- Tham số sai trả `400` dạng ProblemDetail, không bao giờ `500`.
- Web dùng Pico CSS và HTMX sẵn có, không thêm thư viện. Giao diện và tài liệu tiếng Việt; code, comment, commit tiếng Anh.
- Không sửa migration đã commit, kể cả comment. Class package-private trừ khi package khác cần.
- **Không chạy `docker compose down -v` trên project mặc định.** Mọi kiểm tra trên stack chạy với `export COMPOSE_PROJECT_NAME=mp7b`; stack mặc định đang chạy thì `docker compose stop` nó trước (không `-v`).
- **Chạy trên runner GitHub Actions:** mỗi vòng là một máy mới, không còn container, image hay volume của vòng trước. Task nào cần stack thì tự dựng lại; hai bên của một phép so sánh, và Step 1–2 của Task 7, phải đo trong cùng một job. `f9a0009` chưa có thì `git fetch` nó. Worktree tạm ở Task 7 chỉ để dựng bản "trước", không để code.
- Chỉ ghi số đã đo, kèm `nproc`, RAM, load và nơi đo (máy local hay runner). Trượt mục tiêu thì ghi là trượt.

## Review Focus

- **`q` có ký tự đặc biệt sau khi bỏ dấu.** `unaccent` đổi `％` (toàn khổ) thành `%` và `½` thành ` 1/2`. Kỳ vọng: vẫn là chữ thường, không khớp mọi đơn. Test `search_wildcardsAreLiteral` (Task 1).
- **`q` có ký tự NUL (`%00`), hay `minTotal=1e999999999`.** PostgreSQL từ chối NUL, còn số mũ lớn có thể làm phình bộ nhớ khi đổi ra chữ. Kỳ vọng: NUL coi như khoảng trắng, số quá lớn trả `400`. Test `search_hostileInput_isNever500` (Task 1).
- **Người bán tìm `50% + quà & thẻ` rồi sang trang 2.** `PageLinks` hiện không mã hoá `+`, nên trang 2 sẽ tìm chữ khác. Kỳ vọng: bộ lọc y hệt. Test `reservedCharactersInAFilter_surviveThePageLink` (Task 3).
- **Đơn đặt 23:30 giờ Việt Nam, trả tiền 00:10 hôm sau** (cùng một ngày UTC). Kỳ vọng: danh sách lọc theo ngày đặt, doanh thu tính ngày trả tiền, đều theo giờ Việt Nam. Test `summary_revenueFallsOnTheVietnamDayOfPayment` (Task 2) và `search_dayBoundsAreVietnamDays` (Task 1).
- **Trang đơn đang mở khi trạng thái đổi.** Nhãn trạng thái tự cập nhật mà dòng thời gian đứng yên thì trang tự mâu thuẫn. Kỳ vọng: dòng thời gian cập nhật cùng lúc. Test `statusPoll_whenStatusMoved_alsoSendsTheTimeline` (Task 3).

## Cấu trúc file

```
order-query-service/src/main/java/com/marketplace/orderquery/
  DayRange.java            (mới) khoảng ngày theo giờ Việt Nam, kiểm tra biên
  OrderFilter.java         (mới) tham số lọc danh sách của người bán
  ShopSummaries.java       (mới) mọi câu SQL của tổng quan
  SummaryDtos.java         (mới)
  OrderViews.java, OrderController.java, OrderDtos.java
order-query-service/src/main/resources/db/migration/V2__seller_read_indexes.sql   (chỉ khi phép đo cho thấy cần)
gateway/        chỉ thêm test: route `/api/seller/shops/*/orders/**` đã có từ 7a
web/            OrderLabels, ApiDtos, MarketplaceApi, PageLinks, SellerOrderController,
                SellerOverviewController (mới), seller/overview.html (mới), buyer/order.html, seller/*.html
scripts/        measure-read-lag.sh, measure-order-search.sh (mới); smoke.sh, rebuild-order-query.sh
observability/dashboards/orders.json, compose.yaml, .env.example, .github/workflows/ci.yml
docs/           adr/0009-…, journal, README, guides, thiết kế tổng, thiết kế giai đoạn 7
```

---

### Task 1: API dòng thời gian và tìm kiếm đơn của shop

**Files:**
- Create: `DayRange.java`, `OrderFilter.java`; test `SellerSearchTests.java`
- Modify: `OrderViews.java`, `OrderController.java`, `OrderDtos.java`; test `OrderApiTests.java`

**Interfaces:**
- Produces:
  - `record DayRange(@Nullable LocalDate from, @Nullable LocalDate to)`: `static final ZoneId ZONE` (`Asia/Ho_Chi_Minh`); constructor ném `ResponseStatusException(BAD_REQUEST, …)` khi `from` sau `to` hoặc một ngày nằm ngoài `2000-01-01..2100-12-31`; `@Nullable OffsetDateTime start()` là 00:00 của `from`; `@Nullable OffsetDateTime end()` là 00:00 của ngày sau `to` (biên mở), cả hai đổi sang UTC.
  - `record OrderFilter(@Nullable OrderStatus status, @Size(max = 100) @Nullable String q, @DateTimeFormat(iso = DATE) @Nullable LocalDate from, … to, @PositiveOrZero @Digits(integer = 17, fraction = 2) @Nullable BigDecimal minTotal, … maxTotal)`.
  - `PageResponse<OrderResponse> OrderViews.forSeller(UUID shopId, String sellerId, OrderFilter filter, Pageable page)`.
  - `record TimelineEntry(String type, String status, @Nullable String cancelReason, @Nullable String paymentFailure, @Nullable String trackingCode, Instant at)`.
  - `record BuyerOrderResponse(@JsonUnwrapped OrderResponse order, List<TimelineEntry> timeline)`; `oneForBuyer` trả `Optional<BuyerOrderResponse>`.

- [ ] **Step 1: Viết test (chưa đạt).** Nạp dữ liệu qua `OrderProjection.apply` như `OrderApiTests`; helper chung nào cần thì đưa vào `OrderEvents`.

  `OrderApiTests`: thêm `timeline` vào tập khoá của `detail_hasExactlyTheFieldsOfTheOldApi` và đổi tên thành `detail_hasTheFieldsOfTheOldApiPlusTimeline`; danh sách của người bán **không** có khoá `timeline`. Thêm `detail_timelineIsOrderedByVersion`: áp dụng v2, v0, v1 thì `$.timeline[*].type` là `OrderPlaced, OrderReserved, OrderPaymentStarted`; khoá của `$.timeline[0]` là `type, status, cancelReason, paymentFailure, trackingCode, at`; `at` bằng `updatedAt` của event.

  `SellerSearchTests`, gọi `GET /api/seller/shops/{shopId}/orders?…`:

  | Test | Dữ liệu và tham số | Khẳng định |
  |---|---|---|
  | `search_ignoresAccentsAndCase` | `Áo dài lụa`, `Điện thoại`; `q=ao DAI`, `q=áo`, `q=dien`, `q=Điện` (dạng NFD) | mỗi câu ra đúng một đơn tương ứng |
  | `search_needsEveryWord_acrossLines` | đơn có hai dòng `Áo dài` và `Mũ len`; `q=len ao`, `q=ao giay` | 1 đơn; 0 đơn |
  | `search_wildcardsAreLiteral` | `Giảm 50% a_b c\d` và `Khác`; `q` lần lượt `%`, `％`, `_`, `\` | mỗi câu chỉ ra đơn đầu |
  | `search_blankQuery_isNoFilter` | `q=%20%20` | mọi đơn |
  | `search_hostileInput_isNever500` | `q=ao%00dai`; `minTotal=1e999999999`; `from=+999999999-12-31` | `200` và ra đơn `Áo dài`; `400`; `400` |
  | `search_dayBoundsAreVietnamDays` | `createdAt` `2026-12-01T16:59:59Z`, `…T17:00:00Z`; `from=to=2026-12-02` | chỉ đơn thứ hai |
  | `search_totalBoundsAreInclusive` | tổng 10, 20, 30; `minTotal=10&maxTotal=20` | đơn 10 và 20 |
  | `search_combinesWithStatus_andPages` | 3 đơn `PAID` và 1 đơn `RESERVED` cùng tên; `q=ao&status=PAID&size=2` | `totalElements` 3, `totalPages` 2, mới nhất trước |
  | `search_neverShowsAnotherSellersOrders` | người bán khác, cùng `q` | `totalElements` 0 |
  | `search_invalidParameters_return400` | `from=2026-02-30`; `from=x`; `from` sau `to`; `minTotal=-1`; `minTotal=20&maxTotal=10`; `q` 101 ký tự; `status=NOPE` | mỗi câu `400`, `application/problem+json` |

- [ ] **Step 2: Chạy để thấy fail.**
  Run: `./mvnw -B -pl order-query-service -am test -Dtest='OrderApiTests,SellerSearchTests' -Dsurefire.failIfNoSpecifiedTests=false`
  Expected: FAIL.

- [ ] **Step 3: Viết code.**
  - Controller nhận `@Valid @ModelAttribute @ParameterObject OrderFilter` (`@ParameterObject` của springdoc). `minTotal` lớn hơn `maxTotal` ném `ResponseStatusException(BAD_REQUEST, …)`.
  - Tách từ, đúng thứ tự này: thay mọi `\p{Cntrl}` trong `q` bằng khoảng trắng; `SELECT lower(unaccent(normalize(:q, NFC)))` (cùng biểu thức với lúc ghi `search_text`); tách theo `\s+`, bỏ từ rỗng; escape `\`, `%`, `_`. Escape **sau** `unaccent`, vì chính nó sinh ra `%`.
  - Mỗi từ một điều kiện `search_text LIKE :word0 AND search_text LIKE :word1…` với giá trị `%từ%`. Không dùng `LIKE ALL (array)`: đã thử trên PostgreSQL 18, dạng đó không dùng được index trigram.
  - Câu lấy trang và câu `count(*)` dùng chung một đoạn `WHERE` và một map tham số.
  - `timeline` đọc `order_timeline … ORDER BY version`.

- [ ] **Step 4: Chạy test cả module.** Run: `./mvnw -B -pl order-query-service -am test`. Expected: PASS.

- [ ] **Step 5: Commit.** `feat(order-query): order timeline and seller order search`

---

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

### Task 5: Smoke test, dashboard và đo tốc độ phát lại

**Files:**
- Modify: `scripts/smoke.sh`, `scripts/rebuild-order-query.sh`, `observability/dashboards/orders.json`, `compose.yaml`, `.env.example`, `order-query-service/src/main/resources/application.yml`

**Interfaces:**
- Produces:
  - Biến `ORDER_QUERY_CONSUMERS`, nối tới `spring.kafka.listener.concurrency`, mặc định `1`.
  - `rebuild-order-query.sh` in thêm, trước dòng `REBUILD OK`: `Replay alone: <n> messages in <s>s (<r>/s), consumers=<c>`; hạn chờ đổi được bằng biến môi trường `REPLAY_TIMEOUT`, mặc định 600.

- [ ] **Step 1: `smoke.sh`.** Đổi tên sản phẩm A từ `Cheap` thành `Áo dài lụa`. Ngay sau phần danh sách của đơn A đã `DELIVERED`:
  - `timeline` của đơn A có đúng dãy `type`: `OrderPlaced, OrderReserved, OrderPaymentStarted, OrderPaid, OrderSellerConfirmed, OrderShipped, OrderDelivered`.
  - `GET /api/seller/shops/$shop_a/orders?q=ao%20DAI&status=DELIVERED` chứa đơn A; `q=khongco` cho `totalElements == 0`; `from=2026-02-30` trả `400`.
  - `GET …/orders/summary` của `seller1`: `.revenue.total == 39.98`, `.revenue.paidOrders == 1`, `(.revenue.byDay | length) == 30`, `.statusCounts.DELIVERED == 1`, `.statusCounts.CANCELLED == 1`, `.topProducts[0].quantity == 2`. Của `seller2`: tổng 0.

- [ ] **Step 2: Đo riêng việc phát lại.** Sau khi phát lại xong, script đọc từ database `order_query`: `count(*)` và `max(processed_at) - min(processed_at)` của `processed_messages`. Bảng vừa bị `TRUNCATE` nên con số này không gồm thời gian JVM khởi động. Khoảng thời gian bằng 0 thì in `n/a` thay cho tốc độ.

- [ ] **Step 3: Dashboard.** Panel `Consumer lag` đã gồm mọi service. Thêm vào `orders.json` panel stat `Read model: message chưa đọc` với `sum(kafka_consumer_fetch_manager_records_lag{service_name="order-query-service"})`, ngưỡng vàng 100, đỏ 1000, cạnh panel đó.

- [ ] **Step 4: Chạy trên stack mới.**

  ```bash
  export COMPOSE_PROJECT_NAME=mp7b
  export SHIPPING_DISPATCH_DELAY=2s SHIPPING_DELIVERY_DELAY=2s
  docker compose build
  TELEMETRY_ENABLED=true docker compose --profile observability up -d
  bash scripts/smoke.sh                                       # SMOKE OK
  bash scripts/check-dashboards.sh                            # DASHBOARDS OK
  bash scripts/rebuild-order-query.sh                         # Replay alone: … rồi REBUILD OK
  ORDER_QUERY_CONSUMERS=3 docker compose up -d order-query
  bash scripts/rebuild-order-query.sh                         # REBUILD OK, consumers=3
  bash scripts/k6-duplicate-replay.sh                         # K6 OK
  ```

- [ ] **Step 5: Commit.** `feat(order-query): check overview, search and timeline in smoke; replay rate and lag panel`

---

### Task 6: Script đo, và index theo kết quả đo

**Files:**
- Create: `scripts/measure-read-lag.sh`, `scripts/measure-order-search.sh`; có điều kiện: `V2__seller_read_indexes.sql`
- Modify: `.github/workflows/ci.yml` (thêm `scripts/measure-*.sh` vào `paths-ignore`)

**Interfaces:**
- Produces:
  - `measure-read-lag.sh [N=50]` in `READ LAG: n=<N> p50=<ms> p95=<ms> max=<ms>`.
  - `measure-order-search.sh [ORDERS=1000000]` in một bảng Markdown mỗi bộ index, rồi `SEARCH MEASURED`.

- [ ] **Step 1: `measure-read-lag.sh`.** Chuẩn bị shop, sản phẩm, giỏ như `pending-to-reserved.sh`. Mỗi vòng: ghi `$EPOCHREALTIME` ngay khi `POST /api/checkout` trả lời, gọi `GET /api/orders/{id}` liên tục không nghỉ tới khi `200` (hạn 10 s), ghi khoảng cách; chờ giỏ rỗng rồi nghỉ 0,5 s. In kèm thời gian trung vị của một lời gọi `GET` đã thành công: đó là độ phân giải của phép đo.

- [ ] **Step 2: `measure-order-search.sh`.** Dữ liệu nằm ở database `order_query_bench`, tách hẳn khỏi dữ liệu demo:
  1. `CREATE DATABASE order_query_bench OWNER order_query` (xoá cái cũ nếu có).
  2. Chạy một container từ image của service, để Flyway tự dựng schema thật:

     ```bash
     docker compose run -d --no-deps --name "${COMPOSE_PROJECT_NAME:-mp}-oq-bench" -p 8091:8090 \
       -e SPRING_DATASOURCE_URL=jdbc:postgresql://postgres:5432/order_query_bench \
       -e SPRING_KAFKA_LISTENER_AUTO_STARTUP=false order-query
     ```

     Phải tắt listener: nếu không, container này vào group `order-query-service` và lấy mất event của service thật.
  3. Sinh dữ liệu bằng `generate_series`: một shop 100.000 đơn của `seller1`, một shop 1.000 đơn của `seller2`, phần còn lại chia đều cho các shop 1.000 đơn của người bán giả. `seller_id` của hai shop đầu là `sub_of` token thật. Ngày đặt trải đều 365 ngày; 80% có `paid_at`; mỗi đơn 1–3 dòng hàng. `search_text` tính bằng đúng biểu thức của `OrderProjection`. Trong shop lớn, từ `áo` có ở khoảng một nửa số đơn, từ `hiem7731` ở đúng 10 đơn, `khongco` không có ở đâu. Cuối cùng `VACUUM (ANALYZE)`.
  4. Đo qua HTTP ở cổng 8091 (`curl -w '%{time_total}'`), 5 lần làm nóng rồi 100 lần tuần tự cho mỗi dòng: không lọc, từ hiếm, từ phổ biến, từ không khớp, hai từ (`ao hiem7731`), tổng quan 30 ngày, tổng quan 366 ngày; ở shop lớn và shop nhỏ. Ghi p50, p95, max. Bất kỳ phản hồi nào khác `200` là hỏng.
  5. Lặp bước 4 cho ba bộ index, luôn `DROP INDEX IF EXISTS` hai index dưới đây trước mỗi bộ: `V1` (không thêm gì); `trigram` là `CREATE INDEX idx_orders_search ON orders USING gin (search_text gin_trgm_ops)`; `paid` là `CREATE INDEX idx_orders_shop_paid ON orders (seller_id, shop_id, paid_at) INCLUDE (total) WHERE paid_at IS NOT NULL`. In kèm kích thước index và `idx_scan` của nó (`pg_stat_user_indexes`): 0 nghĩa là PostgreSQL không chọn nó.
  6. `trap` luôn xoá container và database.

- [ ] **Step 3: Chạy thử rồi chạy thật** trên stack `mp7b`.
  Run: `bash scripts/measure-read-lag.sh 5 && bash scripts/measure-order-search.sh 20000`, rồi cả hai với giá trị mặc định.
  Expected: `READ LAG: …`, `SEARCH MEASURED`; `docker ps -a` và `psql -l` không còn gì của phép đo. Với 20.000 đơn, shop lớn thu nhỏ còn 10% tổng số.

- [ ] **Step 4: Quyết định index.** Giữ một index khi nó đưa một dòng từ trượt thành đạt mục tiêu (tìm kiếm p95 < 200 ms, tổng quan p95 < 500 ms ở shop lớn), **hoặc** giảm ít nhất một nửa p95 của một dòng; và không làm dòng nào khác chậm hơn 20%. Index nào được giữ thì vào `V2__seller_read_indexes.sql`, comment nêu lý do; không index nào đạt thì không tạo file. Có V2 thì chạy lại `./mvnw -B -pl order-query-service -am test` (PASS) và đo lại một lần với đúng schema đó.

- [ ] **Step 5: Commit.** `perf(order-query): measure read lag and seller queries on a million orders` (nêu trong thân commit index nào được giữ hay bỏ, kèm số).

---

### Task 7: Đo lần cuối, ADR-009 và tài liệu

**Files:**
- Create: `docs/adr/0009-postgresql-for-the-order-read-model.md`, `scripts/k6/results/checkout-baseline-phase-7b-{before,after}.json`
- Modify: `docs/journal/phase-7-cqrs-read-model.md`, `README.md`, `docs/guides/{architecture,development,troubleshooting}.md`, thiết kế tổng (mục 9), thiết kế giai đoạn 7 (trạng thái); có thể `application.yml` và `compose.yaml` (số consumer)

- [ ] **Step 1: Baseline trước và sau giai đoạn 7, cùng máy, cùng buổi.** Cách làm y như Task 7 Step 1 của plan 7a: "trước" từ worktree tại `f9a0009` (project `mp7before`), "sau" từ nhánh này (`mp7after`), mỗi bên một lần làm nóng và ba lần đo, lưu lần có p95 ở giữa; ghi `nproc`, `free -g`, load. Lần này **xen kẽ** hai bên nếu máy đủ RAM để dựng lại nhanh, nếu không thì ghi rõ là lần lượt. Xong thì `down -v` `mp7before` và xoá worktree; giữ `mp7after` cho Step 2.

- [ ] **Step 2: Tốc độ dựng lại trên topic lớn.** Trên `mp7after`, topic đã có hàng chục nghìn event từ baseline. `docker compose stop order` để không còn event mới (job hết hạn vẫn huỷ đơn sau khi đo tải), rồi chạy `REPLAY_TIMEOUT=1800 bash scripts/rebuild-order-query.sh` hai lần với `ORDER_QUERY_CONSUMERS=1` và hai lần với `3`. Lấy số ở dòng `Replay alone`. Mặc định thành `3` nếu nhanh hơn ít nhất 1,5 lần, nếu không giữ `1`.

- [ ] **Step 3: Chạy lại toàn bộ script nghiệm thu** trên `mp7b` dựng từ volume mới, với code cuối cùng: `smoke.sh`, `rebuild-order-query.sh`, `k6-duplicate-replay.sh`, `demo-outage-recovery.sh`, `measure-read-lag.sh`, `measure-order-search.sh`. K1–K4 không cần chạy lại: 7b không đụng tới đường ghi.

- [ ] **Step 4: ADR-009** theo khuôn của ADR-008. Quyết định: chỉ PostgreSQL. Gồm: ba hướng ở mục 3 của spec; bảng số đo của Task 6; index nào giữ, index nào bỏ, vì sao; cái giá (không xếp hạng, không sửa lỗi gõ, `count(*)` lớn dần theo shop, dựng lại thì gián đoạn phần đọc). Điều kiện chọn lại OpenSearch, viết thành ngưỡng: p95 tìm kiếm ở shop lớn nhất vượt 200 ms với index đã chọn, kèm cỡ shop mà số đo cho thấy điều đó xảy ra (ghi rõ là ngoại suy nếu chưa đo); hoặc có yêu cầu xếp hạng, sửa lỗi gõ, hay tìm kiếm cho người mua trên toàn sàn.

- [ ] **Step 5: Tài liệu.**
  - Journal: mục `## 7b` cùng cấu trúc với 7a (đã xây, quyết định, số liệu kèm điều kiện đo, giới hạn, cần người kiểm tra). Bảng năm phép đo của mục 9 spec, mỗi dòng ghi đạt hay trượt. Giới hạn phải có: sau khi người mua huỷ đơn, dòng `Đã huỷ` chỉ hiện khi tải lại trang (huỷ xong thì trang ngừng hỏi trạng thái).
  - README: trạng thái giai đoạn 7, bảng API (`timeline`, tham số lọc, `summary`), `ORDER_QUERY_CONSUMERS`, hai script đo, dòng `Replay alone`, mục "Tiến hoá". Thay câu "độ trễ này chưa được đo" bằng số đo.
  - `architecture.md`: mục về phần đọc thêm tổng quan, tìm kiếm và link ADR-009; bảng "Service chết thì sao": Order Query chết thì mất cả tổng quan. `development.md`: thêm cột vào `search_text` hay đổi cách bỏ dấu thì phải dựng lại read model. `troubleshooting.md`: tổng quan lệch với danh sách vì một bên tính ngày trả tiền, bên kia ngày đặt.
  - Thiết kế tổng: trạng thái giai đoạn 7, bảng "Tiêu chí hoàn thành mốc 7b" (tiêu chí 5–7), mục "Còn nợ". Giai đoạn 7 chỉ được ghi ✅ khi tiêu chí 4 của 7a cũng đã có người xem trên trình duyệt; nếu chưa thì 🟨.
  - Đo trên máy local thì ghi phần nợ nào của giai đoạn 6, 7a đã trả; đo trên runner thì ghi là cần đo lại.

- [ ] **Step 6: Danh sách cho người kiểm tra trên trình duyệt**, ghi vào journal: "Mua ngay" không dừng ở 404 (tiêu chí 4 của 7a); dòng thời gian tự dài thêm khi đơn đổi trạng thái; trang tổng quan ở màn hình hẹp; tìm không dấu rồi sang trang 2.

- [ ] **Step 7: Kiểm tra lần cuối và commit.** Run: `./mvnw -B verify`. Expected: `BUILD SUCCESS`. Xoá stack và volume của `mp7b`, `mp7after`. Commit: `docs: phase 7b, overview, search and the read store decision`.

- [ ] **Step 8: PR.** Đẩy nhánh `phase-7b`, mở PR vào `main`, tiêu đề `Giai đoạn 7b — Dòng thời gian, tổng quan, tìm kiếm`. Chạy bằng workflow `Execute plan` thì bỏ qua bước này: runner tự làm. Trước khi merge phải chạy tay `gh workflow run CI --ref phase-7b`.
