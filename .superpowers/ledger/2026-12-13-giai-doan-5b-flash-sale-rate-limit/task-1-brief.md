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

