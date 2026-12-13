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

