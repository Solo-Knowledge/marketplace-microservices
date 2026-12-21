### Task 2: API đọc của Order Query

**Files:**
- Create: `OrderDtos.java`, `OrderStatus.java`, `OrderViews.java`, `OrderController.java`, `OpenApiConfig.java`; test `TestUsers.java`, `OrderApiTests.java`
- Modify: `order-query-service/…/SecurityConfig.java`

**Interfaces:**
- Consumes: bảng và `OrderProjection.apply` của Task 1 (test nạp dữ liệu bằng `apply` trong `TransactionTemplate`, không cần Kafka).
- Produces:
  - `PageResponse<OrderSummary> OrderViews.forBuyer(String buyerId, Pageable page)`
  - `Optional<OrderResponse> OrderViews.oneForBuyer(UUID orderId, String buyerId)`
  - `PageResponse<OrderResponse> OrderViews.forSeller(UUID shopId, @Nullable OrderStatus status, String sellerId, Pageable page)`
  - `OrderSummary`, `OrderResponse`, `LineResponse` cùng field, cùng thứ tự như `order-service/…/OrderDtos.java`; `status` và `cancelReason` là `String`.
  - `OrderStatus`: tám giá trị như order-service, chỉ dùng để kiểm tra tham số `status`.

- [ ] **Step 1: Viết `OrderApiTests` (chưa đạt).** `@AutoConfigureMockMvc`, `TestUsers` chép từ order-service, xoá bảng ở `@BeforeEach`. Chuyển nguyên phần khẳng định của `list_returnsOnlyMyOrdersNewestFirst`, `get_someoneElsesOrder_returns404`, `get_includesShopNameDeadlineAndFailure` (order-service `OrderApiTests`) và `sellerList_filtersBySellerSnapshotAndStatus`, `sellerList_ofSomeoneElsesShop_returnsEmptyPage` (`SellerOrderApiTests`). Thêm:

  | Test | Khẳng định |
  |---|---|
  | `get_unknownOrder_returns404` | `404`, `application/problem+json`, `$.detail` = `Order <id> not found` |
  | `detail_hasExactlyTheFieldsOfTheOldApi` | tập khoá của `$` = `id, checkoutId, flashSaleId, shopId, shopName, status, cancelReason, total, paymentDeadline, paymentFailure, trackingCode, createdAt, updatedAt, lines`; của `$.lines[0]` = `productId, productName, unitPrice, quantity, lineTotal` |
  | `summary_hasExactlyTheFieldsOfTheOldApi` | tập khoá của `$.content[0]` = các khoá trên, trừ `updatedAt` và `lines` |
  | `lines_keepTheirOrder` | đơn ba dòng trả về đúng thứ tự trong event |
  | `list_sameCreatedAt_pagesDoNotOverlap` | 5 đơn cùng `createdAt`, `size=2`: ba trang gộp lại đủ 5 id khác nhau |
  | `list_sizeAboveLimit_isCappedAt100` | `size=1000` cho `$.size` = 100 |
  | `list_ignoresTheSortParameter` | `sort=total,asc` vẫn mới nhất trước, `200` |
  | `sellerList_unknownStatus_returns400` | `status=NOPE` cho `400` dạng ProblemDetail |
  | `roles_areEnforced` | không token `401`; người bán gọi `/api/orders` `403`; người mua gọi đường dẫn người bán `403`; `POST /api/orders/{id}/pay` với người mua `403` |

- [ ] **Step 2: Chạy để thấy fail.**
  Run: `./mvnw -B -pl order-query-service -am test -Dtest=OrderApiTests -Dsurefire.failIfNoSpecifiedTests=false`
  Expected: FAIL.

- [ ] **Step 3: Viết code.**
  - `OrderViews`: sắp xếp `created_at DESC, order_id`; `count(*)` riêng cho tổng. Danh sách của người bán đọc dòng hàng của cả trang bằng **một** câu `WHERE order_id IN (:ids)`, không đọc từng đơn.
  - `OrderController`: ba `@GetMapping`, chữ ký như controller cũ; đơn không thấy thì ném `NotFoundException("Order", id)`.
  - `SecurityConfig`: `GET /v3/api-docs/**` mở; `GET /api/orders/**` vai trò `BUYER`; `GET /api/seller/**` vai trò `SELLER`; cuối là `denyAll()`; phần resource server, `ProblemDetailAuthHandlers` và `JwtAuthenticationConverter` như order-service.
  - `OpenApiConfig`: tiêu đề `Order query service`, version `phase-7`.

- [ ] **Step 4: Chạy test cả module.** Run: `./mvnw -B -pl order-query-service -am test`. Expected: PASS.

- [ ] **Step 5: Commit.** `feat(order-query): serve the order reads`

---

