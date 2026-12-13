# Giai đoạn 5b — Flash sale, rate limit và bảng so sánh Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Thêm flash sale bản tối thiểu. Người bán tạo đợt sale, người mua bấm "Mua ngay" lúc mở bán, hệ thống bán đúng số suất. Người thua bị Redis từ chối ngay mà không vào Saga. Có rate limit ở gateway. Chứng minh bằng load test K2 (1.000 người tranh 10 suất) và bảng so sánh 4 chiến lược giành suất.

**Architecture:**
- **inventory-service** sở hữu đợt sale. Khi tạo đợt, số suất được chuyển từ `available` sang một **ngăn riêng** (`flash_sales.remaining`, nguồn sự thật). **Giành suất** (`POST /internal/flash-sales/{id}/claims`) đi qua một `ClaimStrategy` chọn bằng cấu hình:
  - `redis`: một Lua script trên bộ đếm và bảng người đã giành;
  - ba cách PostgreSQL: khoá bi quan, khoá lạc quan, `UPDATE` có điều kiện.
  
  Bộ đếm chỉ dùng để từ chối nhanh. PostgreSQL quyết định có bán vượt hay không, lúc xử lý `ReserveStock`.
- **order-service** nhận "Mua ngay" (`POST /api/flash-sales/{saleId}/orders`). Nó hỏi Inventory trước, rồi tra Catalog, rồi mới tạo đơn `PENDING` có `flash_sale_id` và hạn thanh toán 5 phút. Từ đó đơn đi theo Saga như giai đoạn 4.
- **gateway** thêm route "Mua ngay" và một bộ lọc rate limit tự viết (token bucket trong Redis, khoá theo `sub` của token) cho ba thao tác ghi.
- **web** có khung sale và nút "Mua ngay" trên trang sản phẩm, form tạo đợt sale cho người bán, nhãn "Flash sale" trên trang đơn.

**Tech Stack:** Java 25, Spring Boot 4.1.3 (`spring-boot-starter-data-redis` với Lettuce, `JdbcClient`, Spring Data JPA), Spring Cloud Gateway Server MVC 2025.1.5, Resilience4j, Redis `redis:8.12.2-alpine` (đã ghim ở 5a), PostgreSQL 18, Flyway, Testcontainers 2.x, WireMock, Thymeleaf + HTMX, k6 2.4.0, bash + curl + jq, Keycloak Admin API.

**Spec:** `docs/superpowers/specs/2026-12-12-giai-doan-5-dong-thoi-va-tai-cao-design.md`. Plan này phủ phần "5b" ở mục 8 của spec, cùng các mục 5b dùng:
- 2 (mục tiêu, phản mục tiêu), 4.1–4.4, 4.6, 4.7 (các quyết định), 4.9 (hai dòng đầu);
- 6.1 (user Redis `inventory`, `gateway`), 6.2 (`flashSaleId`, `buyerId`), 6.3 (hạn 5 phút);
- 7.2 ("Mua ngay"), 7.3, 7.4, 7.5 và 7.6 (phần 5b), 7.8, 7.9;
- 9.1 (6 dòng của 5b), 9.2 (`k2-flash-sale.sh`), 9.3 (bảng so sánh, mục tiêu "nhanh");
- 10 (ADR-006, journal, README, thiết kế tổng mục 6.3.1 và 9).

ADR-007 đã viết ở 5a. Mốc xuất phát: `main` tại `f41e50d`.

## Global Constraints

**Giữ nguyên từ các mốc trước**
- Mọi Global Constraints của plan 4a và 5a vẫn áp dụng:
  - topic 3 partition, key là `orderId`, header `message-id` và `message-type`;
  - ba loại lỗi của consumer, consumer group mang tên service;
  - không có module DTO dùng chung (ADR-002);
  - không đổi URL `/api/**`, chỉ thêm endpoint và field.
- Không chuyển dữ liệu cũ. Lên 5b cần `docker compose down -v`, vì file ACL của Redis có user mới. Ghi chú này vào README (Task 9).
- Không thêm hạ tầng mới, không thêm thư viện mới ngoài các starter đã dùng trong repo. Rate limit **tự viết** trên Redis (quyết định ở mục Rate limit bên dưới).

**Đợt sale** (spec 4.2–4.4, 7.3)
- Một đợt sale gồm một sản phẩm, giá sale, số suất (`quota` 1–1.000), `startsAt` (sau lúc tạo), `endsAt` (sau `startsAt`). Mỗi sản phẩm tối đa một đợt đang `SCHEDULED` hay `OPEN`.
- **Trạng thái hiệu lực**, dùng ở mọi chỗ đọc ra ngoài:
  - `ENDED` nếu cột `status = 'ENDED'` hoặc `now ≥ endsAt`;
  - `OPEN` nếu `now ≥ startsAt`;
  - còn lại `SCHEDULED`.
  
  Job (Task 1) chỉ cập nhật cột `status` và chuyển hàng. Giành suất xét giờ trực tiếp, không chờ job.
- **Kế toán kho:**
  - tạo đợt: `available -= quota`, `remaining = quota`;
  - giữ hàng cho đơn sale: `remaining -= 1`, `reserved += 1`;
  - `CommitStock`: `reserved -= 1` (như đơn thường);
  - trả hàng khi đợt còn `OPEN`: `reserved -= 1`, `remaining += 1`, mở lại suất;
  - trả hàng khi đợt đã `ENDED`: `reserved -= 1`, `available += 1`;
  - hết đợt: `available += remaining`, `remaining = 0`.
  
  Bất biến K2 kiểm tra: `available + reserved + remaining + đã bán = tồn kho ban đầu`.
- **Thứ tự khoá dòng** *(quyết định của người lập kế hoạch: tránh deadlock)*: `reservations` → `flash_sales` → `stock_items`. Mọi đường đi (giữ hàng sale, trả hàng, job hết đợt) khoá theo thứ tự này, bằng `SELECT … FOR UPDATE`.

**Ngữ nghĩa giành suất, chung cho cả 4 chiến lược** (spec 7.3, 7.4)

| Lúc | Hành động | Bộ đếm |
|---|---|---|
| Giành, người mua chưa có lần giành nào, bộ đếm > 0 | tạo lần giành `CLAIMED` (kèm giờ giành) | −1 |
| Giành, bộ đếm = 0 | `SOLD_OUT` | không đổi |
| Giành, người mua đang `CLAIMED` hay `USED` | thành công lần nữa (idempotent) | không đổi |
| Giành, người mua đã `RETURNED` | `ALREADY_USED` | không đổi |
| `ReserveStock` của đơn sale tới (`markUsed`) | `CLAIMED` → `USED`; không có lần giành nào (Redis mất dữ liệu) thì ghi `USED`; `RETURNED` giữ nguyên | không đổi |
| Trả hàng khi đợt còn `OPEN` (`reopen`) | `USED` → `RETURNED` | +1, **chỉ khi** vừa chuyển `USED` → `RETURNED` |
| Quá thời hạn giữ suất (`returnExpired`) | `CLAIMED` có giờ giành < `now − FLASH_SALE_CLAIM_LEASE` → `RETURNED` | +1 mỗi lần giành |
| Hết đợt (`close`) | không đổi | xoá (`redis`) hoặc đặt 0 (PostgreSQL) |

- Giành suất trước `startsAt` hay từ `endsAt` trở đi: `SALE_NOT_OPEN`, kiểm tra **trước** khi gọi chiến lược.
- **Bộ đếm thiếu** (Redis mất khoá, hoặc đợt vừa mở mà job chưa nạp): dựng lại bằng `remaining − số lần giành đang CLAIMED` (không âm), chỉ đặt nếu chưa có, rồi thử lại **một** lần. Lúc inventory khởi động, mọi đợt `OPEN` cũng được dựng lại như vậy.
- **Mã lỗi ProblemDetail** (`409`, property `code`): `SOLD_OUT`, `SALE_NOT_OPEN`, `ALREADY_USED`. Đợt không tồn tại: `404`. Redis không trả lời (chiến lược `redis`): `503`. Khoá lạc quan thua quá số lần thử: `503`.

**Redis** (spec 6.1)
- Thêm hai user vào `redis/users.acl`, cùng mẫu với `cart`:

  ```
  user inventory on >inventory-dev-secret ~inventory:* +@all -@dangerous +info
  user gateway on >gateway-dev-secret ~gateway:* +@all -@dangerous +info
  ```
- Khoá của `redis` (chiến lược giành suất):
  - `inventory:flash-sale:{saleId}:counter`: số nguyên;
  - `inventory:flash-sale:{saleId}:claims`: hash, field `buyerId`, giá trị `C:<epochMillis>`, `U` hoặc `R` (`CLAIMED`, `USED`, `RETURNED`).
- Khoá của rate limit: `gateway:rate:{sub}`, hash `{tokens, at}`, có `PEXPIRE`.
- Mọi script chỉ chạm các khoá truyền qua `KEYS`, nhận giờ qua `ARGV` (không gọi `TIME`), để ACL `~inventory:*` và `~gateway:*` áp dụng được.

**Rate limit** (spec 7.5) *(quyết định của người lập kế hoạch)*
- **Tự viết, không dùng `Bucket4jFilterFunctions.rateLimit`** của Gateway Server MVC (đã xác minh bằng Context7). Bộ lọc có sẵn cần thêm `bucket4j` và một `AsyncProxyManager`, và khi chặn chỉ trả status trơn. Spec cần ProblemDetail kèm `Retry-After`.
- Token bucket: nạp 5 token mỗi giây, chứa tối đa 10. **Một bucket cho mỗi `sub`**, dùng chung cho cả ba thao tác: `POST /api/checkout`, `POST /api/flash-sales/*/orders`, `POST /api/orders/*/pay`. Các request khác không bị giới hạn.
- `sub` được đọc từ phần payload của JWT trong `Authorization: Bearer`, **không kiểm tra chữ ký**: gateway không xác thực token, service phía sau làm việc đó. Không có token hay token không đọc được thì request đi qua không bị giới hạn; service sẽ trả `401`.
- Vượt giới hạn thì trả `429`, `application/problem+json`, `detail` = `"Too many requests, try again in a few seconds"`, header `Retry-After` là số giây làm tròn lên (tối thiểu 1).
- **Redis không trả lời thì cho qua** (fail open), ghi `WARN`. Rate limit chỉ là lớp bảo vệ; nếu chặn mọi checkout khi Redis chết thì Redis thành điểm chết của cả luồng mua.

**Cấu hình mới**

| Thuộc tính | Biến môi trường | Mặc định |
|---|---|---|
| `marketplace.inventory.flash-sale.claim-strategy` | `FLASH_SALE_CLAIM_STRATEGY` | `redis` (`pg-pessimistic`, `pg-optimistic`, `pg-atomic`) |
| `marketplace.inventory.flash-sale.claim-lease` | `FLASH_SALE_CLAIM_LEASE` | `2m` |
| `marketplace.inventory.flash-sale.lease-check-interval` | | `30s` |
| `marketplace.inventory.flash-sale.clock-interval` | | `1s` |
| `marketplace.inventory.flash-sale.optimistic-attempts` | | `10` |
| `spring.data.redis.*` (inventory) | `REDIS_HOST`, `REDIS_PORT`, `REDIS_USERNAME`, `REDIS_PASSWORD` | `localhost`, `6379`, `inventory`, `inventory-dev-secret`; timeout `1s` |
| `marketplace.order.flash-sale-payment-deadline` | `ORDER_FLASH_SALE_PAYMENT_DEADLINE` | `5m` |
| `spring.http.serviceclient.inventory.base-url` (order) | `INVENTORY_URL` | `http://localhost:8082`; connect `1s`, read `2s` |
| `marketplace.gateway.rate-limit.enabled` / `.per-second` / `.burst` | `GATEWAY_RATE_LIMIT_ENABLED` / `_PER_SECOND` / `_BURST` | `true` / `5` / `10` |
| `spring.data.redis.*` (gateway) | như trên | `gateway`, `gateway-dev-secret`; timeout `500ms` |
| `spring.threads.virtual.enabled` (order, inventory, gateway) | `VIRTUAL_THREADS` (Compose) | `false` |

**Resilience4j của order-service tới `inventory`**: retry `max-attempts: 3` (một lần gọi, thử lại tối đa 2 lần, spec 7.2); circuit breaker `default`; bulkhead `max-concurrent-calls: 200` *(quyết định của người lập kế hoạch: bằng số thread mặc định của Tomcat, để bulkhead không chặn trước thread pool khi 1.000 người cùng bấm)*.

**Hợp đồng** (spec 6.2, 7.2, 7.3)
- `ReserveStock` thêm `flashSaleId` (UUID, null với đơn thường) và `buyerId`. Đơn sale luôn có đúng một dòng, số lượng 1.
- Event của Order (cả 9 loại) thêm `flashSaleId` (nullable). Đơn sale có `cartVersion = null`.
- `POST /internal/flash-sales/{id}/claims`, body `{buyerId}`: trả `200 {flashSaleId, productId, price}`.
- `FlashSaleResponse`: `{id, productId, shopId, price, quota, remaining, startsAt, endsAt, status}`. `remaining` là **ước lượng**: bộ đếm nếu đọc được, không thì cột `remaining`; `0` khi `ENDED`.
- `POST /api/flash-sales/{saleId}/orders` trả `200` với `OrderResponse`, cả lần đầu lẫn khi người mua đã có đơn của đợt đó. `OrderResponse` và `OrderSummary` thêm `flashSaleId`.

## Review Focus

Những trường hợp spec ngầm đòi hỏi nhưng dễ bị bỏ sót, xếp theo khả năng gặp phải. Mỗi dòng ghi test sẽ chứng minh nó.

- **Event của đơn sale tới cart-service.** Đơn sale có `cartVersion = null`. Listener hiện tại ném `InvalidMessageException` với event như vậy, nên mọi `OrderPlaced` của đơn sale sẽ vào dead-letter. Kỳ vọng: event được bỏ qua, giỏ không đổi. Test `orderPlaced_flashSaleOrder_isIgnored` (Task 4).
- **Người mua bấm "Mua ngay" hai lần liền, hoặc hai tab cùng lúc.** Kỳ vọng: một đơn, cả hai lần nhận `200` với cùng đơn đó. Test `buyNow_twiceAtOnce_createsOneOrder` (Task 4).
- **`ReleaseStock` của một đơn sale tới hai lần** (hai message id khác nhau: job hạn chót và người mua huỷ chạy đua nhau). Kỳ vọng: suất chỉ mở lại một lần, bộ đếm +1 một lần. Test `releaseTwice_reopensOnce` (Task 3).
- **Inventory khởi động lại, hoặc Redis mất bộ đếm, giữa lúc đợt đang mở.** Kỳ vọng: bộ đếm được dựng lại từ `remaining − CLAIMED`, không bán vượt. Test `counterLost_isRebuiltWithoutOverselling` (Task 2).
- **Người bán nhập giờ theo giờ Việt Nam trên form.** Kỳ vọng: `startsAt` gửi lên API đúng instant (`+07:00`). Test `createSale_convertsLocalTimeToInstant` (Task 5).

## Cấu trúc file

```
common/src/main/java/com/marketplace/common/
  error/ConflictException.java      (sửa) thêm code tuỳ chọn
  web/ApiExceptionHandler.java      (sửa) ghi property "code"
inventory-service/
  pom.xml                           (sửa) spring-boot-starter-data-redis; test: Testcontainers Redis
  src/main/resources/db/migration/V5__flash_sales.sql, V6__flash_sale_claims.sql   (mới)
  src/main/resources/redis/{claim,mark-used,reopen,return-expired}.lua             (mới)
  src/main/java/com/marketplace/inventory/
    FlashSale.java, FlashSaleRepository.java, FlashSaleDtos.java, FlashSaleController.java,
    FlashSaleService.java       tạo, đọc đợt sale
    FlashSaleClock.java         job mở và đóng đợt; dựng bộ đếm lúc khởi động
    FlashSaleTerms.java         cache giá, sản phẩm, giờ của đợt (không đổi sau khi tạo)
    FlashSaleClaims.java        giành suất: kiểm tra giờ rồi gọi chiến lược
    ClaimStrategy.java, ClaimOutcome.java
    RedisClaimStrategy.java
    PgClaims.java (lớp chung), PgPessimisticClaims.java, PgOptimisticClaims.java, PgAtomicClaims.java
    ClaimLeaseJob.java          trả suất bị rơi
    InternalFlashSaleController.java
    sửa: InventoryService (requireOwner), InventoryCommandListener, ReservationService, Reservation,
         StockItem, SecurityConfig, application.yml
  src/test/java/com/marketplace/inventory/
    FlashSales.java (helper), FlashSaleApiTests, FlashSaleClockTests, ClaimStrategyContract (abstract),
    RedisClaimTests, PgPessimisticClaimTests, PgOptimisticClaimTests, PgAtomicClaimTests,
    FlashSaleClaimApiTests, FlashSaleSagaTests; sửa TestcontainersConfiguration
order-service/
  src/main/resources/db/migration/V6__flash_sale_orders.sql   (mới)
  src/main/java/com/marketplace/order/FlashSaleOrderController.java, FlashSaleOrders.java   (mới)
  src/main/java/com/marketplace/order/remote/{InventoryClient,Inventory,InventoryDtos}.java (mới)
  sửa: Order, OrderSnapshot, OrderDtos, OrderRepository, OrderService, InventoryReplyListener, SagaCommands,
       SecurityConfig, remote/RemoteClientsConfig, application.yml
  test: FlashSaleOrderTests (mới), InventoryStubs (mới), ReservationSagaTests (sửa)
cart-service/  OrderPlacedListener (bỏ qua đơn sale), OrderPlacedListenerTests
gateway/
  pom.xml (data-redis; test: Testcontainers Redis)
  src/main/java/com/marketplace/gateway/{RateLimitFilter,RateLimiter,BearerSubject}.java   (mới)
  src/main/resources/redis/token-bucket.lua                                             (mới)
  sửa: Routes, application.yml; test: RateLimitTests, RateLimitDisabledTests (mới), GatewayRoutingTests
web/
  api/{ApiDtos,MarketplaceApi,ApiClientConfig,ApiException,ApiErrorAdvice}.java (sửa)
  buyer/ProductPageController (sửa), buyer/FlashSalePageController (mới)
  seller/SellerFlashSaleController (mới)
  templates: layout.html, buyer/product.html, buyer/order.html, seller/products.html, seller/flash-sale.html (mới)
  test: ProductPageTests, OrderPageTests (sửa), FlashSalePageTests, SellerFlashSalePageTests (mới)
redis/users.acl, compose.yaml, http/flash-sale.http (mới)
scripts/  smoke.sh, k6/k3-duplicate-checkout.js, k2-flash-sale.sh (mới), k6/k2-flash-sale.js (mới)
docs/     adr/0006-redis-as-the-flash-sale-gate.md (mới), journal/phase-5-concurrency-and-load.md, README.md,
          thiết kế tổng mục 6.3.1 và 9
```

---

### Task 1: Inventory: đợt sale, ngăn tồn kho và vòng đời

**Files:**
- Create: `V5__flash_sales.sql`, `FlashSale.java`, `FlashSaleRepository.java`, `FlashSaleDtos.java`, `FlashSaleController.java`, `FlashSaleService.java`, `FlashSaleClock.java`; test `FlashSales.java`, `FlashSaleApiTests.java`, `FlashSaleClockTests.java`
- Modify: `InventoryService.java`, `StockItem.java`, `SecurityConfig.java`, `application.yml` (`clock-interval`)

**Interfaces:**
- Produces:
  - `FlashSale` (entity): `getId()`, `getProductId()`, `getShopId()`, `getPrice()`, `getQuota()`, `getRemaining()`, `getStartsAt()`, `getEndsAt()`, `Status getStatus()`; `Status effectiveStatus(Instant now)`; `void takeOne()`, `void putBackOne()`, `int end()` (trả số đơn vị còn lại và đặt `remaining = 0`, `status = ENDED`); `void open()`. `enum Status { SCHEDULED, OPEN, ENDED }`.
  - `FlashSaleRepository`: `Optional<FlashSale> findForUpdate(UUID id)` (`PESSIMISTIC_WRITE`), `List<FlashSale> findByStatusAndStartsAtLessThanEqual(Status, Instant)`, `List<FlashSale> findByStatusInAndEndsAtLessThanEqual(Collection<Status>, Instant)`, `List<FlashSale> findByProductIdAndStatusInOrderByStartsAtAsc(UUID, Collection<Status>)`, `List<FlashSale> findByStatus(Status)`.
  - `StockItem`: `void moveToSale(int quantity)` (`available -= quantity`), `void returnFromSale(int quantity)` (`available += quantity`), `void reserveFromSale()` (`reserved += 1`), `void releaseToSale()` (`reserved -= 1`).
  - `InventoryService.requireOwner(UUID productId, String userId): ProductOwner`: tách từ `setAvailable`, cùng các lỗi `404`/`403`/`503`.
  - `FlashSaleClock` gọi `ClaimStrategy.open(FlashSale)` và `close(UUID)` từ Task 2. Ở task này, khai báo `ClaimStrategy` với ba method `open`, `close` và `OptionalInt counter(UUID)`, cộng một bean rỗng `NoClaimStrategy` (`@ConditionalOnMissingBean`, `counter` trả rỗng); Task 2 xoá bean rỗng này.

- [ ] **Step 1: Migration `V5__flash_sales.sql`.**

  ```sql
  CREATE TABLE flash_sales (
      id         UUID          PRIMARY KEY,
      product_id UUID          NOT NULL,
      shop_id    UUID          NOT NULL,
      price      NUMERIC(14,2) NOT NULL CONSTRAINT ck_flash_sales_price CHECK (price > 0),
      quota      INT           NOT NULL CONSTRAINT ck_flash_sales_quota CHECK (quota BETWEEN 1 AND 1000),
      remaining  INT           NOT NULL CONSTRAINT ck_flash_sales_remaining CHECK (remaining >= 0),
      starts_at  TIMESTAMPTZ   NOT NULL,
      ends_at    TIMESTAMPTZ   NOT NULL,
      status     VARCHAR(16)   NOT NULL,
      version    BIGINT        NOT NULL,
      created_at TIMESTAMPTZ   NOT NULL,
      CONSTRAINT ck_flash_sales_window CHECK (ends_at > starts_at)
  );
  -- At most one sale per product that is still to come or running (phase 5 design, 7.3).
  CREATE UNIQUE INDEX uq_flash_sales_active_product ON flash_sales (product_id) WHERE status IN ('SCHEDULED', 'OPEN');
  ALTER TABLE reservations ADD COLUMN flash_sale_id UUID, ADD COLUMN buyer_id VARCHAR(64);
  ```

- [ ] **Step 2: Viết test (failing).** `FlashSales` (helper cho test, dùng lại ở các task sau):
  - `UUID stockedProduct(int available)`: chèn một dòng `stock_items`;
  - `FlashSale openSale(UUID productId, int quota)`: chèn thẳng vào repository với `startsAt = now − 1m`, `endsAt = now + 10m`, `status = OPEN`, và trừ `available` của sản phẩm.

  `FlashSaleApiTests` (Catalog do WireMock giả như `StockApiTests`; người bán `seller1` sở hữu sản phẩm):

  ```java
  @Test void create_movesQuotaFromAvailable() {
      // stock 50; POST {productId, price 29.00, quota 10, startsAt now+1h, endsAt now+2h}
      // → 201, $.status == "SCHEDULED", $.remaining == 10, $.quota == 10; GET /api/inventory/{productId} → available 40
  }
  @Test void create_notEnoughStock_is422_andStockUnchanged() { /* stock 5, quota 10 → 422; available 5 */ }
  @Test void create_noStockRow_is422() { }
  @Test void create_secondActiveSaleForProduct_is409() { }
  @Test void create_otherSellersProduct_is403() { }
  @Test void create_startsInThePast_is422() { }
  @Test void create_endsBeforeItStarts_is422() { }
  @Test void create_quotaOutOfRange_is400() { /* 0 và 1001 */ }
  @Test void create_asBuyer_is403_andAnonymous_is401() { }
  @Test void list_byProduct_showsScheduledAndOpenOnly() { /* một đợt ENDED, một SCHEDULED → chỉ đợt sau */ }
  @Test void get_unknown_is404() { }
  ```

  `FlashSaleClockTests` (`clock-interval` 200ms trong test):

  ```java
  @Test void sale_opensAtItsStart_andEndsAtItsEnd_returningWhatIsLeft() {
      // stock 50, quota 10 qua API với startsAt now+1s, endsAt now+3s
      // await ≤ 5s: status OPEN; await ≤ 8s: status ENDED, remaining 0, available 50
  }
  @Test void get_afterEndsAt_isEndedEvenBeforeTheJobRuns() { /* effectiveStatus từ giờ, không từ cột */ }
  ```

- [ ] **Step 3: Chạy test, xác nhận fail.**
  Run: `./mvnw -B -pl inventory-service -am verify -Dtest='FlashSaleApiTests,FlashSaleClockTests' -Dsurefire.failIfNoSpecifiedTests=false`
  Expected: FAIL (biên dịch lỗi).

- [ ] **Step 4: Cài đặt.**
  - `FlashSaleDtos.CreateFlashSaleRequest(@NotNull UUID productId, @NotNull @DecimalMin("0.01") @Digits(integer = 12, fraction = 2) BigDecimal price, @NotNull @Min(1) @Max(1000) Integer quota, @NotNull Instant startsAt, @NotNull Instant endsAt)`. `FlashSaleResponse` theo Global Constraints (`status` là trạng thái hiệu lực).
  - `FlashSaleService`:
    - `create(CreateFlashSaleRequest, String userId): FlashSaleResponse`. `requireOwner` chạy **ngoài** transaction. Giờ sai trả `422` (`UnprocessableException`). Trong một transaction:
      - khoá dòng `stock_items` (`findForUpdate`); không có dòng hay `available < quota` thì `422` `"Not enough stock: <available> available"`;
      - `moveToSale(quota)`, lưu đợt sale `SCHEDULED`;
      - `DataIntegrityViolationException` trên `uq_flash_sales_active_product` thành `409` `"Product <id> already has a flash sale"`.
    - `list(UUID productId)`, `get(UUID id)`. `remaining` ước lượng lấy qua `ClaimStrategy.counter(id)` (`OptionalInt`; Task 1 trả rỗng).
  - `FlashSaleController`: `POST /api/inventory/flash-sales` trả `201`, `GET /api/inventory/flash-sales?productId=`, `GET /api/inventory/flash-sales/{id}`.
  - `SecurityConfig`: thêm `POST /api/inventory/flash-sales` `hasRole("SELLER")` (trước `denyAll`). `GET /api/inventory/**` đã `permitAll`.
  - `FlashSaleClock.tick()` (`@Scheduled(fixedDelayString = "${marketplace.inventory.flash-sale.clock-interval:1s}")`). Mỗi đợt một transaction riêng, như `ReservationExpiry`:
    - đợt `SCHEDULED` tới giờ: `open()`, rồi `ClaimStrategy.open(sale)`;
    - đợt `SCHEDULED`/`OPEN` tới `endsAt`: khoá đợt, rồi khoá `stock_items`, `returnFromSale(sale.end())`, rồi `ClaimStrategy.close(id)`.
    - `@EventListener(ApplicationReadyEvent.class)`: gọi `ClaimStrategy.open` cho mọi đợt `OPEN`.

- [ ] **Step 5: Chạy toàn bộ test của inventory-service.**
  Run: `./mvnw -B -pl inventory-service -am verify`
  Expected: BUILD SUCCESS.

- [ ] **Step 6: Commit.**

  ```bash
  git add inventory-service
  git commit -m "feat(inventory): flash sales move their quota out of available stock and open and end on time"
  ```

### Task 2: Inventory: giành suất bằng Redis

**Files:**
- Create: `ClaimOutcome.java`, `FlashSaleTerms.java`, `FlashSaleClaims.java`, `RedisClaimStrategy.java`, `ClaimLeaseJob.java`, `InternalFlashSaleController.java`, `redis/{claim,mark-used,reopen,return-expired}.lua`; test `ClaimStrategyContract.java`, `RedisClaimTests.java`, `FlashSaleClaimApiTests.java`
- Modify: `ClaimStrategy.java` (đủ method), xoá `NoClaimStrategy`, `SecurityConfig.java` (`/internal/**` `hasRole("SERVICE")`), `application.yml` (Redis, `claim-strategy`, `claim-lease`, `lease-check-interval`), `pom.xml`, `TestcontainersConfiguration.java` (Redis như cart-service: `REDIS_IMAGE`, `NO_REDIS_USER`, `NO_REDIS_PASSWORD`); `common/.../ConflictException.java`, `common/.../ApiExceptionHandler.java`

**Interfaces:**
- Consumes: `FlashSale`, `FlashSaleRepository` (Task 1).
- Produces:
  - `enum ClaimOutcome { CLAIMED, SOLD_OUT, ALREADY_USED }`.
  - `interface ClaimStrategy`:
    - `ClaimOutcome claim(UUID saleId, String buyerId, Instant now)`;
    - `void open(FlashSale sale)`: dựng bộ đếm nếu chưa có;
    - `void markUsed(UUID saleId, String buyerId)`, `void reopen(UUID saleId, String buyerId)`: gọi **trong** transaction của Saga (Task 3). Cả hai an toàn khi chạy lại;
    - `int returnExpired(UUID saleId, Instant claimedBefore)`, `void close(UUID saleId)`, `OptionalInt counter(UUID saleId)`.
  - `FlashSaleClaims.claim(UUID saleId, String buyerId): FlashSaleTerms.Terms`: ném `ConflictException(detail, code)` hoặc `NotFoundException`.
  - `record Terms(UUID saleId, UUID productId, BigDecimal price, Instant startsAt, Instant endsAt)`.
  - `ConflictException(String detail, @Nullable String code)` và `@Nullable String code()`. `ApiExceptionHandler` đặt `problem.setProperty("code", code)` khi `code != null`.
  - `POST /internal/flash-sales/{id}/claims` theo Hợp đồng.

- [ ] **Step 1: Viết `ClaimStrategyContract` (abstract, failing).** Mỗi lớp con là một `@SpringBootTest` với `properties = "marketplace.inventory.flash-sale.claim-strategy=<giá trị>"`. Mỗi test tạo đợt mới bằng `FlashSales.openSale`. Hàm trợ giúp: `claim(sale, buyer)` gọi `FlashSaleClaims.claim` và trả `ClaimOutcome` (bắt `ConflictException`, đọc `code`).

  ```java
  @Test void concurrentClaims_exactlyQuotaSucceed() {
      // quota 10; 300 người mua khác nhau, 50 luồng cùng lúc
      // → đúng 10 CLAIMED, 290 SOLD_OUT; counter == 0
  }
  @Test void sameBuyerAtOnce_claimsOneSlot() { /* quota 10; 1 người × 20 luồng → tất cả CLAIMED; counter == 9 */ }
  @Test void claimAgain_whileClaimedOrUsed_succeedsWithoutTakingASlot() { /* claim, claim lại; markUsed, claim lại → CLAIMED; counter == quota − 1 */ }
  @Test void claimAgain_afterReturned_isAlreadyUsed() { /* claim; returnExpired(now + 1s) → 1; claim → ALREADY_USED; counter == quota */ }
  @Test void claimAgain_afterReopen_isAlreadyUsed() { /* claim, markUsed, reopen → counter == quota; claim → ALREADY_USED */ }
  @Test void reopen_twice_addsOneSlot() { /* claim, markUsed, reopen, reopen → counter == quota */ }
  @Test void returnExpired_returnsOnlyClaimedOnes_once() {
      // a claim, b claim + markUsed; returnExpired(now + 1s) == 1; lại == 0; counter == quota − 1
  }
  @Test void soldOut_whenCounterIsZero() { /* quota 1: a CLAIMED, b SOLD_OUT */ }
  @Test void beforeStartOrAfterEnd_isSaleNotOpen() { /* đợt startsAt now+1h; đợt endsAt đã qua */ }
  @Test void unknownSale_is404() { }
  ```

  `RedisClaimTests extends ClaimStrategyContract` (`redis`) thêm:

  ```java
  @Test void counterLost_isRebuiltWithoutOverselling() {
      // quota 10; 3 người CLAIMED; xoá khoá counter; claim người thứ 4 → CLAIMED; counter == 6 (10 − 3 − 1)
  }
  @Test void claim_redisDown_is503() { /* pause container Redis như cart-service redisDown_is503; unpause trong finally */ }
  ```

  `FlashSaleClaimApiTests`:
  - token service, `POST /internal/flash-sales/{id}/claims {buyerId}` → `200 {flashSaleId, productId, price}`;
  - hết suất → `409`, `application/problem+json`, `$.code == "SOLD_OUT"`;
  - token người dùng → `403`;
  - `buyerId` rỗng → `400`.

- [ ] **Step 2: Chạy test, xác nhận fail.**
  Run: `./mvnw -B -pl inventory-service -am verify -Dtest='RedisClaimTests,FlashSaleClaimApiTests' -Dsurefire.failIfNoSpecifiedTests=false`
  Expected: FAIL.

- [ ] **Step 3: Cài đặt.**
  - `ConflictException` và `ApiExceptionHandler` theo Interfaces. Constructor một tham số cũ giữ nguyên.
  - `FlashSaleTerms.of(UUID saleId): Terms`: `ConcurrentHashMap`, nạp từ PostgreSQL khi thiếu. Đợt không có thì `NotFoundException("Flash sale", id)`. Giá, sản phẩm và giờ không đổi sau khi tạo, nên không cần xoá cache.
  - `FlashSaleClaims.claim`:
    - ngoài cửa sổ giờ thì `SALE_NOT_OPEN`;
    - gọi chiến lược; kết quả khác `CLAIMED` thành `ConflictException`. `detail`:
      - `SOLD_OUT`: `"The flash sale is sold out"`;
      - `SALE_NOT_OPEN`: `"The flash sale is not open"`;
      - `ALREADY_USED`: `"You already used your claim on this flash sale"`.
  - `RedisClaimStrategy` (`@ConditionalOnProperty(name = "marketplace.inventory.flash-sale.claim-strategy", havingValue = "redis", matchIfMissing = true)`): bốn `DefaultRedisScript` theo bảng ngữ nghĩa và khoá ở Global Constraints. `claim.lua` trả `CLAIMED`, `SOLD_OUT`, `ALREADY_USED` hoặc `MISSING`; `MISSING` thì `open(sale)` rồi gọi lại một lần.
    - `open`: số `CLAIMED` đếm bằng `HVALS` (các giá trị bắt đầu `C:`), đặt bằng `SET … NX`.
    - `close`: `DEL` cả hai khoá.
    - Lỗi Redis (`DataAccessResourceFailureException`, `QueryTimeoutException`) trả `503` ProblemDetail `"The flash sale is unavailable, try again"`. Thêm một `@RestControllerAdvice` nhỏ như `RedisErrorAdvice` của cart-service.
  - `ClaimLeaseJob` (`@Scheduled(fixedDelayString = "${marketplace.inventory.flash-sale.lease-check-interval:30s}")`): với mỗi đợt `OPEN`, gọi `returnExpired(id, now − claimLease)`; số trả về > 0 thì log `INFO`.
  - `InternalFlashSaleController`: body `ClaimRequest(@NotBlank @Size(max = 64) String buyerId)`.

- [ ] **Step 4: Chạy toàn bộ test của inventory-service.**
  Run: `./mvnw -B -pl common,inventory-service -am verify`
  Expected: BUILD SUCCESS.

- [ ] **Step 5: Commit.**

  ```bash
  git add common inventory-service
  git commit -m "feat(inventory): claim flash sale slots through a Redis gate, one per buyer, with leases"
  ```

### Task 3: Inventory: Saga với đơn sale

**Files:**
- Modify: `InventoryCommandListener.java`, `ReservationService.java`, `Reservation.java`
- Test: `FlashSaleSagaTests.java` (mới, gửi lệnh qua Kafka như `InventoryCommandTests`)

**Interfaces:**
- Consumes: `ClaimStrategy.markUsed`, `reopen` (Task 2); `FlashSaleRepository.findForUpdate`, `FlashSale.takeOne/putBackOne`, `StockItem.reserveFromSale/releaseToSale/returnFromSale` (Task 1).
- Produces: `ReserveStock(UUID orderId, List<Line> lines, @Nullable UUID flashSaleId, @Nullable String buyerId)`. `Reservation(UUID orderId, UUID productId, int quantity, @Nullable UUID flashSaleId, @Nullable String buyerId)`.

- [ ] **Step 1: Viết test (failing).** Mỗi test giành suất qua `FlashSaleClaims`, rồi gửi `ReserveStock` có `flashSaleId` và `buyerId`, và đọc reply trên `inventory-events`.

  ```java
  @Test void reserveFlashOrder_takesFromTheSale_notFromAvailable() {
      // available 40 sau khi tạo đợt quota 10 → StockReserved; remaining 9, reserved 1, available 40; lần giành ở trạng thái USED
  }
  @Test void reserveFlashOrder_saleEmpty_isOutOfStock_andTheClaimIsUsed() { /* remaining 0 → StockReservationFailed(OUT_OF_STOCK); claim lại → CLAIMED (USED) */ }
  @Test void commitFlashOrder_sellsTheUnit() { /* reserve, commit → reserved 0, remaining 9, available 40 */ }
  @Test void releaseWhileOpen_reopensTheSlot() { /* reserve, release → remaining 10, reserved 0, counter +1; người đó claim lại → ALREADY_USED; người khác → CLAIMED */ }
  @Test void releaseAfterEnd_returnsToAvailable() { /* reserve; đợt ENDED (job); release → available tăng 1, remaining 0 */ }
  @Test void releaseTwice_reopensOnce() { /* hai ReleaseStock khác message id → remaining 10, counter tăng đúng 1 */ }
  @Test void reserveForAReturnedClaim_isStillBoundByRemaining() { /* claim; returnExpired; reserve → StockReserved nếu remaining > 0 (spec 7.3) */ }
  @Test void reserveFlashOrder_withTwoLines_isInvalid() { /* InvalidMessageException → dead-letter, không đổi kho */ }
  ```

- [ ] **Step 2: Chạy test, xác nhận fail.**
  Run: `./mvnw -B -pl inventory-service -am verify -Dtest=FlashSaleSagaTests -Dsurefire.failIfNoSpecifiedTests=false`
  Expected: FAIL.

- [ ] **Step 3: Cài đặt.**
  - `InventoryCommandListener`: `ReserveStock` có `flashSaleId` thì phải có `buyerId`, đúng một dòng, số lượng 1. Sai thì `InvalidMessageException`.
  - `ReservationService.reserve(orderId, lines, flashSaleId, buyerId)`. Hai kiểm tra đầu (đã giữ, đã trả) giữ nguyên. Nếu là đơn sale:
    - khoá đợt sale, rồi khoá `stock_items` (`findForUpdate`; không dùng khoá lạc quan, nên không phải thử lại);
    - sản phẩm của dòng khác sản phẩm của đợt thì `InvalidMessageException`;
    - `remaining == 0` thì `Insufficient([productId])`; còn hàng thì `takeOne()`, `reserveFromSale()`, lưu `Reservation` có `flashSaleId`, `buyerId`;
    - **cả hai nhánh** gọi `markUsed`.
  - `release`, với mỗi reservation có `flashSaleId`:
    - khoá đợt, rồi khoá `stock_items`, rồi `releaseToSale()`;
    - đợt `OPEN`: `putBackOne()` và `reopen(saleId, buyerId)`;
    - không còn `OPEN`: `returnFromSale(1)`.
    
    Thứ tự khoá theo Global Constraints.
  - `commit`: như cũ (`commit(1)` trừ `reserved`).
  - Lỗi Redis trong `markUsed` hay `reopen` làm cả transaction rollback, và Kafka giao lại message. Vì hai thao tác này an toàn khi chạy lại (bảng ngữ nghĩa), không cần thêm gì.

- [ ] **Step 4: Chạy toàn bộ test của inventory-service.**
  Run: `./mvnw -B -pl inventory-service -am verify`
  Expected: BUILD SUCCESS (gồm `InventoryCommandTests`, `ConcurrentReserveTests` cũ).

- [ ] **Step 5: Commit.**

  ```bash
  git add inventory-service
  git commit -m "feat(inventory): flash sale orders reserve from the sale; a release while it runs reopens the slot"
  ```

### Task 4: Order: "Mua ngay" và cart bỏ qua đơn sale

**Files:**
- Create: `V6__flash_sale_orders.sql`, `FlashSaleOrderController.java`, `FlashSaleOrders.java`, `remote/{InventoryClient,Inventory,InventoryDtos}.java`; test `FlashSaleOrderTests.java`, `InventoryStubs.java`
- Modify: `Order.java`, `OrderSnapshot.java`, `OrderDtos.java`, `OrderRepository.java`, `OrderService.java`, `InventoryReplyListener.java`, `SagaCommands.java`, `SecurityConfig.java`, `remote/RemoteClientsConfig.java`, `application.yml`, test `ReservationSagaTests.java`; `cart-service/.../OrderPlacedListener.java`, `OrderPlacedListenerTests.java`

**Interfaces:**
- Consumes: `POST /internal/flash-sales/{id}/claims` (Task 2); `ReserveStock` có `flashSaleId`, `buyerId` (Task 3).
- Produces:
  - `POST /api/flash-sales/{saleId}/orders` (buyer) theo Hợp đồng; `409` mang lại đúng `code` của Inventory.
  - `OrderResponse`, `OrderSummary` thêm `@Nullable UUID flashSaleId`.
  - `Order.forFlashSale(UUID flashSaleId, String buyerId, UUID shopId, String shopName, String sellerId, OrderLine line): Order` (`checkoutId` ngẫu nhiên, `cartVersion` null), `boolean isFlashSale()`.
  - `OrderService.stockReserved(UUID orderId, Instant now)`: thay cho `(UUID, Instant paymentDeadline)`.

- [ ] **Step 1: Migration `V6__flash_sale_orders.sql`.**

  ```sql
  ALTER TABLE orders ADD COLUMN flash_sale_id UUID;
  -- One order per buyer per flash sale (phase 5 design, 7.2): a second "Buy now" returns the first order.
  CREATE UNIQUE INDEX uq_orders_flash_sale_buyer ON orders (flash_sale_id, buyer_id) WHERE flash_sale_id IS NOT NULL;
  ```

- [ ] **Step 2: Viết test (failing).**
  - `InventoryStubs`: stub `POST /internal/flash-sales/{id}/claims` trả `200`, `409` kèm `code`, `404`, `500`, lỗi kết nối. Inventory giả bằng WireMock như `MonolithStubs`, với `spring.http.serviceclient.inventory.base-url` trỏ vào WireMock.
  - `FlashSaleOrderTests`:

  ```java
  @Test void buyNow_claimed_createsAPendingOrderAtTheSalePrice() {
      // claim → 200 {flashSaleId, productId, price 29.00}; monolith trả sản phẩm giá 59.00
      // → 200, $.status PENDING, $.flashSaleId == saleId, một dòng số lượng 1, unitPrice 29.00, total 29.00
      // outbox: ReserveStock {orderId, lines[{productId, 1}], flashSaleId, buyerId}; OrderPlaced {flashSaleId, cartVersion null}
  }
  @ParameterizedTest @ValueSource(strings = {"SOLD_OUT", "SALE_NOT_OPEN", "ALREADY_USED"})
  void buyNow_refused_is409WithTheSameCode_andNoOrder(String code) { /* $.code == code; không có đơn, không có dòng outbox */ }
  @Test void buyNow_again_returnsTheSameOrder() { /* hai lần → cùng $.id; 1 đơn trong DB */ }
  @Test void buyNow_twiceAtOnce_createsOneOrder() { /* 5 luồng cùng người mua → 5 × 200, cùng id, 1 đơn */ }
  @Test void buyNow_inventoryFailsOnce_isRetried() { /* 500 rồi 200 → 200, 2 request tới stub */ }
  @Test void buyNow_inventoryDown_is503_andNoOrder() { }
  @Test void buyNow_catalogDown_is503_andNoOrder() { }
  @Test void buyNow_unknownSale_is404() { }
  @Test void buyNow_asSeller_is403() { }
  ```

  - `ReservationSagaTests` thêm:

  ```java
  @Test void stockReserved_flashSaleOrder_hasFiveMinutesToPay() { /* paymentDeadline trong [now+5m−5s, now+5m+5s] */ }
  ```

    Test hạn 15 phút hiện có của đơn thường giữ nguyên.
  - `cart-service` `OrderPlacedListenerTests` thêm:

  ```java
  @Test void orderPlaced_flashSaleOrder_isIgnored() { /* flashSaleId có, cartVersion null → giỏ không đổi, không có gì vào order-events-dlt */ }
  ```

- [ ] **Step 3: Chạy test, xác nhận fail.**
  Run: `./mvnw -B -pl order-service,cart-service -am verify -Dtest='FlashSaleOrderTests,ReservationSagaTests,OrderPlacedListenerTests' -Dsurefire.failIfNoSpecifiedTests=false`
  Expected: FAIL.

- [ ] **Step 4: Cài đặt.**
  - `RemoteClientsConfig`: thêm `@ImportHttpServices(group = "inventory", types = InventoryClient.class)`. `application.yml`: service client `inventory`, `marketplace.order.flash-sale-payment-deadline`, Resilience4j `inventory` theo Global Constraints.
  - `Inventory.claim(UUID saleId, String buyerId): Claim`, gọi qua `ResilientCalls.retryable("inventory", …)`. Giành suất idempotent theo người mua nên thử lại được.
    - `409`: đọc `ProblemDetail` của body và ném `ConflictException(detail, code)`.
    - `404`: `NotFoundException("Flash sale", saleId)`.
    - Mọi lỗi khác (như `Carts`): `503` `"The flash sale could not be reached, try again"`.
  - `FlashSaleOrders.buyNow(UUID saleId, String buyerId): OrderResponse`, theo thứ tự của spec 7.2:
    1. gọi `Inventory.claim`;
    2. tra `Monolith.products(List.of(productId))`; sản phẩm không còn thì `422`;
    3. trong một transaction: `Order.forFlashSale` với giá sale, `commands.reserveStock(order)`, `events.publish(order, "OrderPlaced")`.
    
    `DataIntegrityViolationException` trên `uq_orders_flash_sale_buyer` thì đọc lại đơn đó (`OrderRepository.findByFlashSaleIdAndBuyerId`) và trả nó.
  - `SagaCommands.reserveStock` thêm `flashSaleId` và `buyerId` vào `ReserveStock`. `OrderSnapshot` và hai DTO thêm `flashSaleId`.
  - `OrderService.stockReserved(orderId, now)` chọn hạn theo `order.isFlashSale()`. `InventoryReplyListener` truyền `Instant.now()` và bỏ `@Value` hạn chót.
  - `SecurityConfig`: `POST /api/flash-sales/*/orders` `hasRole("BUYER")`.
  - `cart-service` `OrderPlaced` thêm `UUID flashSaleId`. Khác null thì `return` trước khi kiểm tra `cartVersion`.

- [ ] **Step 5: Chạy toàn bộ test hai module.**
  Run: `./mvnw -B -pl order-service,cart-service -am verify`
  Expected: BUILD SUCCESS.

- [ ] **Step 6: Commit.**

  ```bash
  git add order-service cart-service
  git commit -m "feat(order): Buy now claims a flash sale slot from inventory, then places one order at the sale price"
  ```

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

### Task 6: Gateway: route "Mua ngay" và rate limit

**Files:**
- Create: `RateLimitFilter.java`, `RateLimiter.java`, `BearerSubject.java`, `redis/token-bucket.lua`; test `RateLimitTests.java`, `RateLimitDisabledTests.java`, `TestJwts.java`
- Modify: `Routes.java`, `application.yml`, `pom.xml` (`spring-boot-starter-data-redis`; test: `spring-boot-testcontainers`, `testcontainers-junit-jupiter`), `GatewayRoutingTests.java`

**Interfaces:**
- Produces:
  - `BearerSubject.of(ServerRequest): Optional<String>`;
  - `RateLimiter.tryAcquire(String key): Decision`, với `record Decision(boolean allowed, Duration retryAfter)`;
  - `RateLimitFilter implements HandlerFilterFunction<ServerResponse, ServerResponse>`, gắn vào `orderRoute` khi `enabled`.

- [ ] **Step 1: Viết test (failing).** Order giả bằng WireMock, trả `200` cho mọi `POST`. `TestJwts.forSub(String sub)` dựng chuỗi `base64url(header).base64url({"sub": sub}).x` (không ký). Redis chạy trong Testcontainers, không ACL.

  ```java
  // RateLimitTests
  @Test void overTheLimit_is429WithRetryAfter() {
      // cùng sub: 10 POST /api/checkout liên tiếp → 200; cái thứ 11 → 429, application/problem+json, Retry-After ≥ 1
  }
  @Test void anotherBuyer_isNotAffected() { /* sub a hết token; sub b → 200 */ }
  @Test void checkoutBuyNowAndPay_shareOneBucket() { /* 4 checkout + 3 buy-now + 3 pay → 200; cái thứ 11 (pay) → 429 */ }
  @Test void reads_areNotLimited() { /* 30 GET /api/orders → 200 */ }
  @Test void tokensComeBack_overTime() { /* hết token; chờ 1,1 s → 5 request 200 */ }
  @Test void noToken_isPassedThrough() { /* 20 POST không Authorization → tất cả tới upstream */ }
  @Test void redisDown_letsRequestsThrough() { /* pause Redis; 20 POST cùng sub → tất cả 200 */ }
  @Test void buyNow_isRoutedToOrder() { /* POST /api/flash-sales/{id}/orders tới stub order */ }
  // RateLimitDisabledTests (marketplace.gateway.rate-limit.enabled=false)
  @Test void disabled_neverLimits() { /* 30 POST cùng sub → 200 */ }
  ```

- [ ] **Step 2: Chạy test, xác nhận fail.**
  Run: `./mvnw -B -pl gateway verify -Dtest='RateLimitTests,RateLimitDisabledTests' -Dsurefire.failIfNoSpecifiedTests=false`
  Expected: FAIL.

- [ ] **Step 3: Cài đặt.**
  - `token-bucket.lua`, với `KEYS[1]`, `ARGV` = `perSecond`, `burst`, `nowMillis`. Nó đọc `tokens`, `at`, cộng `(now − at) × perSecond / 1000` (tối đa `burst`), trừ 1 nếu `≥ 1`, rồi `PEXPIRE` khoảng `ceil(burst / perSecond × 1000) + 1000`. Trả `{allowed, retryAfterMillis}`, trong đó `retryAfterMillis = ceil((1 − tokens) × 1000 / perSecond)`.
  - `RateLimiter`: khoá `gateway:rate:` + `sub`; lỗi Redis thì `Decision(true, Duration.ZERO)` và `WARN`.
  - `RateLimitFilter` chỉ áp cho `POST` khớp `/api/checkout`, `/api/flash-sales/*/orders`, `/api/orders/*/pay` (dùng `PathPattern`). Khi chặn, trả ProblemDetail như Global Constraints.
  - `Routes.orderRoute`: thêm `"/api/flash-sales/*/orders"` vào `path(...)`; gắn `filter(rateLimitFilter)` **trước** circuit breaker, để request bị chặn không tính vào breaker.
  - `application.yml`: Redis và `marketplace.gateway.rate-limit.*` theo Global Constraints.

- [ ] **Step 4: Chạy toàn bộ test của gateway.**
  Run: `./mvnw -B -pl gateway verify`
  Expected: BUILD SUCCESS (gồm `GatewayRoutingTests`, `GatewayWithoutBreakerTests`).

- [ ] **Step 5: Commit.**

  ```bash
  git add gateway
  git commit -m "feat(gateway): route Buy now to the order service; rate limit checkout, Buy now and pay per user in Redis"
  ```

### Task 7: Inventory: ba chiến lược giành suất bằng PostgreSQL

**Files:**
- Create: `V6__flash_sale_claims.sql`, `PgClaims.java`, `PgPessimisticClaims.java`, `PgOptimisticClaims.java`, `PgAtomicClaims.java`; test `PgPessimisticClaimTests.java`, `PgOptimisticClaimTests.java`, `PgAtomicClaimTests.java`
- Modify: `application.yml` (`optimistic-attempts`)

**Interfaces:**
- Consumes: `ClaimStrategy`, `ClaimStrategyContract` (Task 2).
- Produces: ba bean `ClaimStrategy`, mỗi bean có `@ConditionalOnProperty(…havingValue = "pg-pessimistic" | "pg-optimistic" | "pg-atomic")`.

- [ ] **Step 1: Migration `V6__flash_sale_claims.sql`.** Bộ đếm nằm ở bảng riêng, không phải cột của `flash_sales`, để Saga cập nhật `remaining` không xung đột với khoá lạc quan của bộ đếm (spec 7.4: "tách khỏi `remaining`").

  ```sql
  CREATE TABLE flash_sale_counters (
      flash_sale_id UUID    PRIMARY KEY REFERENCES flash_sales (id),
      claimable     INT     NOT NULL CONSTRAINT ck_flash_sale_counters_claimable CHECK (claimable >= 0),
      version       BIGINT  NOT NULL
  );
  CREATE TABLE flash_sale_claims (
      flash_sale_id UUID         NOT NULL REFERENCES flash_sales (id),
      buyer_id      VARCHAR(64)  NOT NULL,
      status        VARCHAR(16)  NOT NULL,
      claimed_at    TIMESTAMPTZ  NOT NULL,
      PRIMARY KEY (flash_sale_id, buyer_id)
  );
  ```

- [ ] **Step 2: Viết ba lớp test con của `ClaimStrategyContract` (failing)**, mỗi lớp với giá trị `claim-strategy` của nó. `PgOptimisticClaimTests` thêm:

  ```java
  @Test void manyBuyersAtOnce_neverOversell_evenWhenSomeGiveUp() {
      // quota 10, 300 người, 50 luồng: số CLAIMED + số 503 (thua quá optimistic-attempts) đếm được;
      // CLAIMED ≤ 10, và CLAIMED + claimable == 10
  }
  ```

- [ ] **Step 3: Chạy test, xác nhận fail.**
  Run: `./mvnw -B -pl inventory-service -am verify -Dtest='Pg*ClaimTests' -Dsurefire.failIfNoSpecifiedTests=false`
  Expected: FAIL.

- [ ] **Step 4: Cài đặt bằng `JdbcClient`.** Các lệnh SQL nằm ngay trong code là chủ đích, để bảng so sánh thấy rõ mỗi cách khác nhau ở đâu.
  - `PgClaims` (abstract) chứa mọi thứ chung theo bảng ngữ nghĩa:
    - `open`: `INSERT … ON CONFLICT DO NOTHING` với `claimable = remaining − count(CLAIMED)`;
    - `markUsed`, `reopen`: `UPDATE … WHERE status = 'USED'`; `claimable + 1` chỉ khi số dòng cập nhật là 1;
    - `returnExpired`: một `UPDATE … RETURNING`, rồi `claimable + n`;
    - `close`: `claimable = 0`;
    - `counter`.
    
    Mỗi thao tác một transaction (`TransactionTemplate`), hoặc chạy trong transaction của Saga nếu đang có (`Propagation.REQUIRED`). Đọc lần giành hiện có của người mua trước; `CLAIMED`/`USED` thì `CLAIMED`, `RETURNED` thì `ALREADY_USED`.
  - Chỉ `claim` khác nhau, mỗi cách một transaction:
    - `pg-pessimistic`: `SELECT claimable FROM flash_sale_counters WHERE flash_sale_id = ? FOR UPDATE`, rồi trừ, rồi chèn lần giành.
    - `pg-optimistic`: đọc `claimable, version` (không khoá), rồi `UPDATE … SET claimable = claimable − 1, version = version + 1 WHERE flash_sale_id = ? AND version = ?`. Không cập nhật được dòng nào thì làm lại trong transaction mới, tối đa `optimistic-attempts` lần; quá số lần thì `503` `"The flash sale is busy, try again"`.
    - `pg-atomic`: `UPDATE … SET claimable = claimable − 1 WHERE flash_sale_id = ? AND claimable > 0`. Không có dòng nào thì `SOLD_OUT`.
    
    Chèn lần giành đụng khoá chính (cùng người mua, hai luồng) thì cả transaction rollback, rồi đọc lại trạng thái lần giành của người đó.
    
    Không có dòng bộ đếm thì `open(sale)` rồi thử lại một lần, như `redis`.

- [ ] **Step 5: Chạy toàn bộ test của inventory-service.**
  Run: `./mvnw -B -pl inventory-service -am verify`
  Expected: BUILD SUCCESS (4 lớp contract đều xanh).

- [ ] **Step 6: Commit.**

  ```bash
  git add inventory-service
  git commit -m "feat(inventory): pessimistic, optimistic and atomic PostgreSQL claim strategies with the same semantics as Redis"
  ```

### Task 8: Compose, smoke và các script hiện có trên stack thật

**Files:**
- Modify: `redis/users.acl`, `compose.yaml`, `scripts/smoke.sh`, `scripts/k6/k3-duplicate-checkout.js`
- Create: `http/flash-sale.http`

- [ ] **Step 1: Compose và ACL.**
  - `redis/users.acl`: thêm hai user theo Global Constraints; bỏ dòng comment "5b will add…".
  - `inventory`: `depends_on` thêm `redis: service_healthy`; env `REDIS_HOST: redis`, `FLASH_SALE_CLAIM_STRATEGY: ${FLASH_SALE_CLAIM_STRATEGY:-redis}`, `FLASH_SALE_CLAIM_LEASE: ${FLASH_SALE_CLAIM_LEASE:-2m}`, `SPRING_THREADS_VIRTUAL_ENABLED: ${VIRTUAL_THREADS:-false}`.
  - `order`: env `INVENTORY_URL: http://inventory:8082`, `ORDER_FLASH_SALE_PAYMENT_DEADLINE: ${ORDER_FLASH_SALE_PAYMENT_DEADLINE:-5m}`, `SPRING_THREADS_VIRTUAL_ENABLED: ${VIRTUAL_THREADS:-false}`.
  - `gateway`: `depends_on` thêm `redis: service_healthy`; env `REDIS_HOST: redis`, `GATEWAY_RATE_LIMIT_ENABLED: ${GATEWAY_RATE_LIMIT_ENABLED:-true}`, `GATEWAY_RATE_LIMIT_PER_SECOND: ${GATEWAY_RATE_LIMIT_PER_SECOND:-5}`, `GATEWAY_RATE_LIMIT_BURST: ${GATEWAY_RATE_LIMIT_BURST:-10}`.

- [ ] **Step 2: Thêm đoạn vào `smoke.sh`** (sau đoạn checkout lặp lại), in ra tiêu đề từng bước:
  1. `"Rate limit: the 11th checkout in a burst is refused with 429"`: `buyer17` bắn 11 `POST /api/checkout` liên tiếp với giỏ rỗng. 10 cái đầu không phải `429` (giỏ rỗng nên là `422`); cái thứ 11 là `429`, có `Retry-After`.
  2. `"Flash sale: one slot, two buyers"`:
     - `seller1` tạo sản phẩm, tồn kho 5, đợt sale giá 9.90, `quota 1`, `startsAt = now + 6s`, `endsAt = now + 10m`;
     - `buyer19` bấm trước giờ thì `409` `SALE_NOT_OPEN`; chờ tới giờ mở;
     - `buyer19` thì `200 PENDING`, `buyer20` thì `409` `SOLD_OUT`, `buyer19` bấm lại thì `200` cùng `id`;
     - chờ `RESERVED`, kiểm tra `paymentDeadline − now ≤ 5m`; nạp tiền nếu thiếu, thanh toán, chờ `PAID`;
     - `GET /api/inventory/{productId}` có `available == 4`.

- [ ] **Step 3: Giãn nhịp K3 cho vừa rate limit** (spec 9.2: "số request mỗi người nằm trong giới hạn rate limit"). Trong `k3-duplicate-checkout.js`, mỗi vòng kéo dài ít nhất 1,2 s (`sleep` phần còn thiếu ở cuối vòng): 5 checkout mỗi 1,2 s là dưới 5 request mỗi giây, và một loạt 5 cái nằm trong mức dồn 10. Thêm threshold `'http_reqs{status:429}': ['count==0']`.

- [ ] **Step 4: `http/flash-sale.http`**: tạo đợt sale, xem đợt sale, "Mua ngay", cùng mẫu với `checkout.http`.

- [ ] **Step 5: Chạy trên stack thật.**
  Run:

  ```bash
  docker compose down -v && docker compose up -d --build && bash scripts/seed-demo.sh \
    && bash scripts/smoke.sh && bash scripts/k6-duplicate-replay.sh && bash scripts/demo-outage-recovery.sh \
    && RESULT=k3-duplicate-checkout-phase-5b bash scripts/k3-duplicate-checkout.sh \
    && RESULT=checkout-baseline-phase-5b bash scripts/k6/run-baseline.sh
  ```

  Expected: `SEED OK`, `SMOKE OK`, `K6 OK`, `DEMO OK`, `K3 OK`; baseline không vi phạm threshold nào. Nếu baseline vi phạm ngay sau K3, chạy lại một lần khi load của máy dưới 3, rồi ghi cả hai lần vào journal (như 5a).

- [ ] **Step 6: Commit.**

  ```bash
  git add redis/users.acl compose.yaml scripts/smoke.sh scripts/k6/k3-duplicate-checkout.js http/flash-sale.http \
          scripts/k6/results/k3-duplicate-checkout-phase-5b.json scripts/k6/results/checkout-baseline-phase-5b.json
  git commit -m "build: Redis users for inventory and the gateway; smoke covers a flash sale and the rate limit; K3 paced under it"
  ```

### Task 9: Load test K2, bảng so sánh và tài liệu

**Files:**
- Create: `scripts/k2-flash-sale.sh`, `scripts/k6/k2-flash-sale.js`, `docs/adr/0006-redis-as-the-flash-sale-gate.md`, `scripts/k6/results/k2-flash-sale-*.json`
- Modify: `docs/journal/phase-5-concurrency-and-load.md`, `README.md`, `docs/superpowers/specs/2026-12-08-marketplace-microservices-design.md` (mục 6.3.1, 9 và bảng K1–K6)

- [ ] **Step 1: `scripts/k2-flash-sale.sh [strategy]`** (mặc định `redis`; biến `VIRTUAL_THREADS`, `RESULT`). Script làm theo thứ tự sau, và in `K2 OK …` hoặc `K2 FAILED: …` (exit 1):
  1. **Dựng lại container:** `FLASH_SALE_CLAIM_STRATEGY=$strategy ORDER_FLASH_SALE_PAYMENT_DEADLINE=20s VIRTUAL_THREADS=${VIRTUAL_THREADS:-false} docker compose up -d inventory order gateway`, rồi `wait_healthy` cả ba và `wait_order_routed`.
  2. **Người mua thử:** đảm bảo có 1.000 người `k2-buyer-0001` … `k2-buyer-1000` (mật khẩu bằng tên, role realm `buyer`) qua Admin API của Keycloak (token của `admin` ở realm `master`). Người đã có thì bỏ qua. Chạy song song bằng `xargs -P 16`.
  3. **Nạp tiền:** ví của mỗi người có ít nhất 100.00 (`top_up`, `sub` = id người dùng ở Keycloak). Không thêm ai vào file realm.
  4. **Sản phẩm:** `seller1` tạo một sản phẩm giá 59.00, tồn kho 100.
  5. **Chạy k6** với `PRODUCT_ID`, `SELLER_TOKEN`, `STRATEGY`. Kết quả ghi vào `scripts/k6/results/${RESULT:-k2-flash-sale-$strategy}.json`.
  6. **Chờ ổn định:** đợt sale `ENDED`, và không đơn nào của đợt còn `PENDING`, `RESERVED` hay `PAYING` (tối đa 60 s).
  7. **Đếm lại trong database:**
     - đúng 10 đơn `PAID` cho đợt;
     - mỗi người mua tối đa 1 đơn của đợt;
     - `remaining == 0`;
     - `available + reserved + đã bán == 100`, với đã bán là tổng `quantity` của reservation `COMMITTED`;
     - bộ đếm (`counter` trong Redis hay `claimable`) bằng 0 ngay trước khi đợt kết thúc. k6 ghi giá trị này ở cuối kịch bản qua `GET /api/inventory/flash-sales/{id}` (`remaining`).
     
     In ra số đơn sale bị huỷ theo từng lý do (`OUT_OF_STOCK`, `PAYMENT_EXPIRED`).

  `k2-flash-sale.js`:
  - **`setup()`**, với `setupTimeout: '5m'`:
    - lấy token cho 1.000 người bằng `http.batch`, mỗi lô 50;
    - `seller1` tạo đợt sale: giá 29.00, `quota 10`, `startsAt = now + 15s`, `endsAt = startsAt + 90s`;
    - trả về `{tokens, saleId, startsAt, endsAt}`.
  - **Kịch bản `per-vu-iterations`**, 1.000 VU, mỗi VU 1 vòng:
    - ngủ tới `startsAt` cộng một độ lệch ngẫu nhiên 0–1.000 ms;
    - gọi `POST /api/flash-sales/{saleId}/orders`.
  - **Vai của người mua** (chỉ số `i` từ 0):
    - `i % 10 ∈ {0, 1, 2}`: thắng thì **không** thanh toán;
    - `i % 10 == 5`: thua thì bấm lại mỗi 2 s cho tới `endsAt − 5s`;
    - còn lại: thắng thì thanh toán.
    
    Thanh toán gồm: chờ `RESERVED` (tối đa 10 s), `POST /api/orders/{id}/pay`, chờ `PAID`.
  - **Metric:**
    - Trend `buy_now_winner` (các câu trả lời `200`) và `buy_now_loser` (các câu trả lời `409`);
    - Counter `buy_now_5xx`, `buy_now_429`;
    - Rate của "Mua ngay" (request/giây) trong 2 s đầu sau `startsAt`;
    - cuối kịch bản, đọc `remaining` của đợt.
  - **Threshold:** `buy_now_429: count==0`. Với `redis`: `buy_now_loser p(95)<50`, `buy_now_winner p(95)<100` (spec 9.3). Ba chiến lược PostgreSQL không có threshold độ trễ: chúng chỉ để so sánh.

- [ ] **Step 2: Chạy đủ 5 dòng của bảng so sánh**, mỗi lần một lệnh, máy rảnh giữa hai lần (load dưới 3):

  ```bash
  bash scripts/k2-flash-sale.sh redis
  bash scripts/k2-flash-sale.sh pg-pessimistic
  bash scripts/k2-flash-sale.sh pg-optimistic
  bash scripts/k2-flash-sale.sh pg-atomic
  VIRTUAL_THREADS=true RESULT=k2-flash-sale-redis-virtual bash scripts/k2-flash-sale.sh redis
  ```

  Expected: cả năm lần đều có đúng 10 đơn `PAID` và không bán vượt (phản mục tiêu ở spec 2). Lần `redis` đạt threshold độ trễ. Một chiến lược PostgreSQL chậm hay có `5xx` là kết quả cần ghi lại, không phải lỗi cần sửa.

  Sau đó dựng lại stack mặc định: `docker compose up -d inventory order gateway`.

- [ ] **Step 3: Tài liệu.**
  - **ADR-006**, theo mẫu ADR-007:
    - Context: K2 của giai đoạn 4 tạo 1.000 đơn rồi huỷ 990;
    - Decision: Redis là cổng từ chối nhanh, PostgreSQL là nguồn sự thật; ngăn riêng; trạng thái `CLAIMED`/`USED`/`RETURNED`;
    - bảng so sánh 5 dòng (cột theo spec 9.3);
    - Consequences, gồm các giới hạn ở spec 7.3: suất bị rơi, mất Redis, bộ đếm nhận dư một suất, người thắng bị huỷ oan khi đợt kết thúc lúc lần giành còn `CLAIMED`.
  - **Journal**, phần "5b": đã xây, quyết định trong lúc làm, số liệu (K2 cả 5 dòng, K3 và baseline có rate limit), nợ đã trả (K2 của giai đoạn 4), giới hạn đã biết. Giới hạn phải có ít nhất:
    - rate limit đọc `sub` mà không kiểm tra chữ ký;
    - Redis chết thì rate limit cho qua;
    - bulkhead 200 tới inventory chỉ có K2 làm căn cứ.
  - **README:**
    - cách chạy K2 và cách đổi chiến lược (`FLASH_SALE_CLAIM_STRATEGY`);
    - biến rate limit;
    - ghi chú `down -v` khi lên 5b;
    - dòng K2 trong bảng kịch bản.
  - **Thiết kế tổng:**
    - mục 6.3.1, đoạn "Flash sale": hạn 5 phút, mở lại suất trong giờ sale, ngăn riêng;
    - mục 9: 5b xong;
    - bảng K1–K6: K2 **Đạt**.

- [ ] **Step 4: Kiểm tra toàn repo.**
  Run: `./mvnw -B verify`
  Expected: BUILD SUCCESS.

- [ ] **Step 5: Commit.**

  ```bash
  git add scripts/k2-flash-sale.sh scripts/k6/k2-flash-sale.js scripts/k6/results docs README.md
  git commit -m "docs: K2 passes with every claim strategy; ADR-006, the strategy comparison and phase 5b in the journal"
  ```
