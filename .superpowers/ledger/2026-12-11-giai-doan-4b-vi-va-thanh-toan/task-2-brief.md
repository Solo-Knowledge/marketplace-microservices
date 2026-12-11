### Task 2: Payment gọi wallet-provider, gửi lại cùng mã, giãn cách

**Files:**
- Create: `payment-service/src/main/java/com/marketplace/payment/{WalletClient,HttpWallet,WalletClientConfig}.java`, `payment-service/src/test/java/com/marketplace/payment/WalletCallTests.java`
- Modify: `AttemptRunner.java`, `PaymentAttemptRepository.java`, `PaymentAttempt.java`, `WalletAnswer.java`, `application.yml`, `payment-service/pom.xml`, `PaymentAttemptTests.java`
- Delete: `FakeWallet.java`

**Interfaces:**
- Consumes: HTTP API của Task 1.
- Produces:
  - `interface WalletClient { @PostExchange("/wallets/{buyerId}/debits") DebitAnswer debit(@PathVariable String buyerId, @RequestBody DebitRequest body); }`, với `record DebitRequest(String merchantTxnId, BigDecimal amount)` và `record DebitAnswer(String merchantTxnId, String status)`
  - `sealed interface WalletAnswer`: `Succeeded()`, `InsufficientFunds()`, **`Rejected(String detail)`**
  - `HttpWallet implements Wallet`:
    - `SUCCEEDED` → `Succeeded`, `INSUFFICIENT_FUNDS` → `InsufficientFunds`;
    - `status` khác hoặc null → `Rejected`;
    - `HttpClientErrorException` có mã khác `401` → `Rejected`;
    - các lỗi còn lại (`401`, 5xx, `ResourceAccessException`, body không đọc được) ném ra ngoài để runner thử lại.
  - `PaymentAttemptRepository`:
    - `int settle(UUID id, String status, String failureReason)`: `UPDATE … SET status, failure_reason, updated_at = now() WHERE id = ? AND status = 'PENDING'`, có `@Modifying`;
    - `int retryAfter(UUID id, double seconds)`: `UPDATE … SET next_try_at = now() + make_interval(secs => ?) WHERE id = ? AND status = 'PENDING'`.
  - Trong `AttemptRunner`:
    - `static Duration backoff(int tries, Duration max)`;
    - `boolean settle(UUID attemptId, WalletAnswer answer)`: package-private, tự mở transaction; trả `true` khi lần này ghi được kết quả, chỉ khi đó mới append outbox.
  - `PaymentAttempt.NEEDS_REVIEW = "NEEDS_REVIEW"`.

- [ ] **Step 1: Thêm dependency và cấu hình.**
  - `pom.xml`: thêm `spring-boot-starter-restclient`; thêm `wiremock-spring-boot` scope test.
  - `application.yml`: thêm `spring.http.serviceclient.wallet` (base-url, connect-timeout, read-timeout, `default-header.X-Api-Key`) và `marketplace.payment.max-backoff: 30s`, giá trị như ở Global Constraints.
  - `WalletClientConfig` mang `@ImportHttpServices(group = "wallet", types = WalletClient.class)`.
  - Nếu property `default-header` không gắn được header (test `apiKeyIsSent` hỏng), thay bằng một bean `RestClientHttpServiceGroupConfigurer` gọi `builder.defaultHeader("X-Api-Key", key)` cho group `wallet`.

- [ ] **Step 2: Viết test hỏng `WalletCallTests`.**
  - Cấu hình:
    - `@SpringBootTest(properties = {"marketplace.payment.poll-interval=1h", "spring.http.serviceclient.wallet.read-timeout=500ms"})`;
    - `@EnableWireMock(@ConfigureWireMock(name = "wallet", baseUrlProperties = "spring.http.serviceclient.wallet.base-url"))`.
  - Lần thử được chèn thẳng bằng SQL (`PENDING`, `tries = 0`, `next_try_at = now()`) rồi gọi `runner.runDue()`. Helper đọc `payment-events` chép từ `PaymentAttemptTests`.
  - Test:
    - `walletSucceeds_attemptSucceeds_andPublishesPaymentSucceeded`.
    - `walletSaysInsufficientFunds_attemptFails_andPublishesPaymentFailed`: `failure_reason = INSUFFICIENT_FUNDS`, `reason` trong event là `INSUFFICIENT_FUNDS`.
    - `apiKeyAndBodyAreSent`: request đi tới `POST /wallets/buyer-1/debits` với header `X-Api-Key: wallet-dev-key` và body `{"merchantTxnId":"<attemptId>","amount":25.00}`.
    - **`walletAnswersAfterTimeout_sameMerchantTxnIdResent_chargedOnce`** (M1):
      1. WireMock scenario: lần gọi đầu trả `SUCCEEDED` sau `withFixedDelay(1500)`, các lần sau trả `SUCCEEDED` ngay.
      2. `runDue()` lần 1: lần thử còn `PENDING`, `tries = 1`, `next_try_at` trong khoảng `now()+0.5s` tới `now()+1.5s`.
      3. Đặt `next_try_at = now()` rồi `runDue()` lần 2: `SUCCEEDED`, `tries = 2`.
      4. WireMock nhận đúng 2 request, cả hai có `merchantTxnId == attemptId`. `payment-events` có **đúng một** `PaymentSucceeded`.
    - `walletDown_isRetriedWithGrowingBackoff`: WireMock trả `Fault.CONNECTION_RESET_BY_PEER`. Gọi `runDue()` ba lần, trước mỗi lần đặt `next_try_at = now()`. Sau từng lần, `next_try_at − now()` lần lượt xấp xỉ 1 s, 2 s, 4 s (sai số ±0,5 s). Trạng thái vẫn `PENDING`, không có event.
    - `wallet500Or401_isRetried`: dùng `@ParameterizedTest` với 500, 503, 401. Kết quả: `PENDING`, `tries = 1`, không có event.
    - `wallet409_needsReview_andPublishesNothing`: `NEEDS_REVIEW`, không có event. Gọi `runDue()` lần nữa thì không còn request nào tới WireMock.
    - `walletAnswersUnknownStatus_needsReview`: dùng `@ParameterizedTest` với body `{"merchantTxnId":"x","status":"MAYBE"}` và với `200` có body `not json`. `{"status":"MAYBE"}` thì `NEEDS_REVIEW`. `not json` thì **giữ `PENDING`** (lỗi đọc body là lỗi tạm thời).
    - `backoff_isCappedAt30s_evenAfterManyTries`: test đơn vị, không cần context. `backoff(1)` = 1 s, `backoff(5)` = 16 s, `backoff(6)` = 30 s, `backoff(1000)` = 30 s, `backoff(Integer.MAX_VALUE)` = 30 s, với `max` = 30 s.
    - `settle_twice_publishesOnce`: chèn một lần thử, gọi `runner.settle(id, new Succeeded())` hai lần. Kết quả `true` rồi `false`; `payment-events` có đúng một `PaymentSucceeded`. Đây là sửa lỗi "đọc rồi mới ghi" đã ghi trong journal 4a.
    - Chuyển từ `PaymentAttemptTests` sang, viết lại bằng WireMock:
      - `sameAttemptIdUnderNewMessageId_afterItWasCharged_chargesOnce`: ví nhận đúng 1 request;
      - `attemptWhoseLeaseExpired_isCalledAgainWithTheSameAttemptId`.

- [ ] **Step 3: Chạy test, phải hỏng.**
  Run: `./mvnw -B -pl payment-service -am test -Dtest='WalletCallTests' -Dsurefire.failIfNoSpecifiedTests=false`
  Expected: FAIL (biên dịch hỏng vì chưa có `WalletClient`, `settle`, `backoff`).

- [ ] **Step 4: Cài đặt.**
  - Xoá `FakeWallet`, thêm `HttpWallet`.
  - Trong `AttemptRunner.runDue()`, với mỗi lần thử đã claim:
    - gọi `wallet.debit` **ngoài transaction**;
    - có câu trả lời thì `settle`;
    - bắt `RuntimeException` thì gọi `retryAfter(id, backoff(attempt.tries, maxBackoff))` trong một transaction ngắn và log WARN; riêng `401` log ERROR ("wrong wallet API key").
  - `settle`:
    - `Succeeded` → `settle(id, SUCCEEDED, null)`, ghi được 1 dòng thì append `PaymentSucceeded`;
    - `InsufficientFunds` → `settle(id, FAILED, "INSUFFICIENT_FUNDS")`, ghi được thì append `PaymentFailed`;
    - `Rejected` → `settle(id, NEEDS_REVIEW, detail)` cắt còn 64 ký tự, log ERROR kèm `attemptId` và `orderId`, không append gì.
  - Cột `tries` cần được đọc ra: thêm `int getTries()` vào `PaymentAttempt`, xoá `succeed()` và `fail()`. Không cần migration, vì `status` là `VARCHAR(16)` không có CHECK và `NEEDS_REVIEW` vừa đủ 12 ký tự.
  - `PaymentAttemptTests`:
    - xoá các test chạy runner (`dueAttempt_*`, `exactly10000_succeeds`, `attemptWhose*`, `sameAttemptIdUnderNewMessageId_*`);
    - bỏ `@MockitoSpyBean FakeWallet`;
    - đặt property `spring.http.serviceclient.wallet.base-url=http://localhost:1` để context dựng được.

    Các test còn lại là của consumer: ghi lần thử, message trùng, dead-letter topic, health.

- [ ] **Step 5: Chạy toàn bộ test của payment, phải qua.**
  Run: `./mvnw -B -pl payment-service -am verify`
  Expected: PASS. Không còn chuỗi `10000` hay `FakeWallet` trong `payment-service/src`; kiểm tra bằng `grep -rn "10000\|FakeWallet" payment-service/src`, kết quả phải rỗng.

- [ ] **Step 6: Commit.**

  ```bash
  git add payment-service
  git commit -m "feat(payment): charge through the wallet provider and resend the same merchantTxnId until it answers"
  ```

---

