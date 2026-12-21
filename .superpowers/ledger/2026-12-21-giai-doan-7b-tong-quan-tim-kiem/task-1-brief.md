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

