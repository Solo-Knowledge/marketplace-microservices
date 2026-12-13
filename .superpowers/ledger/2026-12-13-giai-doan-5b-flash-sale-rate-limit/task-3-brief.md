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

