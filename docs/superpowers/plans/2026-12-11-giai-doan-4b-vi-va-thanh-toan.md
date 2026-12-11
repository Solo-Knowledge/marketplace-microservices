# Giai đoạn 4b — Ví và thanh toán đúng một lần Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Thay ví giả trong process của payment-service bằng `wallet-provider`, một service giả lập nhà cung cấp ví bên ngoài sàn. Payment gọi ví qua HTTP và gửi lại đúng `merchantTxnId` khi không có câu trả lời, nên mỗi lần thử chỉ trừ tiền nhiều nhất một lần (M1). K1 và K4 chạy được bằng script.

**Architecture:** `wallet-provider` là một app Spring Boot nhỏ, có database `wallet` riêng, xác thực bằng API key tĩnh. Nó không dùng Kafka, outbox, Keycloak hay module `common`, vì nó đóng vai một hệ thống ngoài sàn. Job `AttemptRunner` của Payment giữ nguyên cách nhận việc của 4a (claim kèm lease). Thay đổi ở ba chỗ: gọi `wallet-provider` qua một HTTP service client; khi lỗi thì giãn cách 1 s, 2 s, 4 s… tối đa 30 s; ghi kết quả bằng `UPDATE … WHERE status = 'PENDING'`, nên hai runner không thể cùng phát kết quả. Order không đổi gì.

**Tech Stack:** Java 25, Spring Boot 4.1.3 (`spring-boot-starter-webmvc`, `spring-boot-starter-jdbc`, `spring-boot-starter-restclient`, HTTP service groups `spring.http.serviceclient.<group>.*`), PostgreSQL 18, Flyway, Testcontainers 2.x, WireMock (`wiremock-spring-boot` 4.4.3), Toxiproxy 2.12.0, bash + curl + jq.

**Spec:** `docs/superpowers/specs/2026-12-09-giai-doan-4-event-driven-saga-design.md`. Plan này phủ phần "4b" ở mục 8 của spec, cùng các mục 4b dùng: 7.4 (phần 4b), 7.5, 7.11 (proxy `wallet`), 9.1 (dòng M1 và dòng Ví), 9.2 (`k1-payment-retry.sh`, `k4-payment-outage.sh`, `demo-payment-timeout.sh`), 9.3 (thời gian phục hồi), 10 (journal, README, mục 9 thiết kế tổng). Bối cảnh: mục 6.3.3 của `docs/superpowers/specs/2026-12-08-marketplace-microservices-design.md`.

## Global Constraints

**Giữ nguyên từ 4a**
- Maven Wrapper; Postgres thật qua Testcontainers (`postgres:18-alpine`); lỗi API luôn là `application/problem+json`; `docker compose up --build` là chạy được.
- Không đổi URL `/api/**` nào. Order, Inventory, monolith, gateway và web **không sửa**.
- Mọi Global Constraints của plan 4a vẫn áp dụng (`docs/superpowers/plans/2026-12-09-giai-doan-4a-xuong-song-saga.md`).

**wallet-provider**

| Mục | Giá trị |
|---|---|
| Module Maven, package | `wallet-provider`, `com.marketplace.wallet` |
| Cổng | 8085 (mở ra máy host để script nạp tiền và đọc số dư) |
| Database | `wallet`, user `wallet`, mật khẩu `${WALLET_DB_PASSWORD:wallet}` |
| API key | header `X-Api-Key`, giá trị `${WALLET_API_KEY:wallet-dev-key}`, ghi chú "local development only" |
| Service Compose | `wallet-provider`, `mem_limit: 320m` |
| Phụ thuộc | **không** phụ thuộc `common`, Kafka, Keycloak hay Spring Security |

API (spec 7.5):

| Endpoint | Body | Trả |
|---|---|---|
| `POST /wallets/{buyerId}/debits` | `{merchantTxnId, amount}` | `200 {merchantTxnId, status}`, `status` ∈ `SUCCEEDED`, `INSUFFICIENT_FUNDS`; `409` khi cùng mã mà khác `buyerId` hoặc `amount` |
| `POST /wallets/{buyerId}/top-ups` | `{amount}` | `200 {balance}` |
| `GET /wallets/{buyerId}` | — | `200 {balance}`; ví chưa có thì `0.00` |

- `buyerId` và `merchantTxnId` là chuỗi 1–64 ký tự. `amount` > 0, tối đa 2 chữ số thập phân, tối đa 12 chữ số phần nguyên. Sai thì `400`.
- Thiếu hoặc sai key thì `401`. `/actuator/health` mở, không cần key.
- Mọi kết quả debit đều được lưu, kể cả `INSUFFICIENT_FUNDS`. Gửi lại cùng mã thì nhận đúng kết quả lần đầu, kể cả khi người mua đã nạp thêm tiền.

**payment-service**

| Thuộc tính | Biến môi trường | Mặc định |
|---|---|---|
| `spring.http.serviceclient.wallet.base-url` | `WALLET_URL` | `http://localhost:8085` |
| `spring.http.serviceclient.wallet.connect-timeout` | | 1s |
| `spring.http.serviceclient.wallet.read-timeout` | | 2s |
| `spring.http.serviceclient.wallet.default-header.X-Api-Key` | `WALLET_API_KEY` | `wallet-dev-key` |
| `marketplace.payment.max-backoff` | | 30s |
| `marketplace.payment.poll-interval`, `claim-lease` | | giữ như 4a: 500ms, 60s |

- `merchantTxnId` = `attemptId` (UUID dạng chuỗi).
- Bảng xử lý câu trả lời của ví (spec 7.4):

  | Câu trả lời | Trạng thái lần thử | Message |
  |---|---|---|
  | `200` + `SUCCEEDED` | `SUCCEEDED` | `PaymentSucceeded` |
  | `200` + `INSUFFICIENT_FUNDS` | `FAILED`, `failure_reason = INSUFFICIENT_FUNDS` | `PaymentFailed` |
  | Timeout, lỗi kết nối, 5xx, `401`, body không đọc được | giữ `PENDING`, `next_try_at = now + backoff(tries)` | — |
  | `409`, các 4xx khác, `200` với `status` lạ | `NEEDS_REVIEW`, log ERROR | — |

- `backoff(tries) = min(max-backoff, 1 s × 2^(tries − 1))`, với `tries` ≥ 1 là số lần đã gọi (cột `tries` tăng lúc claim). Như vậy tries 1 → 1 s, 2 → 2 s, 3 → 4 s, 4 → 8 s, 5 → 16 s, từ 6 trở đi → 30 s. Không giới hạn số lần thử. **Tính lũy thừa sau khi đã chặn số mũ**, để `tries` rất lớn không bị tràn số.
- Không dùng circuit breaker (spec 7.4).

**Script**
- `lib.sh` đọc `WALLET_URL` (mặc định `http://localhost:8085`) và `WALLET_API_KEY` (mặc định `wallet-dev-key`).
- Mỗi script dùng một người mua riêng, để các script không làm lệch số dư của nhau:

  | Người mua | Dùng cho |
  |---|---|
  | `buyer1`, `buyer2` | demo trên web; `seed-demo.sh` nạp cho mỗi người đủ 1000.00 |
  | `buyer1` | `demo-outage-recovery.sh`, `k6-duplicate-replay.sh` (nạp đúng số tiền trước khi trả) |
  | `buyer18` | `smoke.sh` |
  | `buyer19` | `k1-payment-retry.sh` |
  | `buyer20` | `k4-payment-outage.sh`, `demo-payment-timeout.sh` |

- So sánh số tiền trong bash bằng `jq -n` (so số), không so chuỗi: `"0.00"` và `0` là bằng nhau.

**Phối hợp với 4c (làm song song trên nhánh khác)**
- 4b merge vào `main` trước. 4c rebase lên sau.
- Ở `smoke.sh`, 4b chỉ sửa phần thanh toán và phần huỷ đơn. Đoạn sau bước "Seller confirms" để nguyên cho 4c nối thêm.
- 4b **không** viết ADR-005, không đánh dấu giai đoạn 4 hoàn thành, chỉ thêm phần "Mốc 4b" vào journal.
- File dùng chung mà 4b sửa: `pom.xml` (thêm một dòng module), `Dockerfile`, `compose.yaml`, `postgres/init/01-databases.sh`, `toxiproxy/toxiproxy.json`, `scripts/lib.sh`, `scripts/smoke.sh`, `scripts/k6-duplicate-replay.sh`, README, journal, mục 9 của thiết kế tổng.

## Review Focus

Các trường hợp spec ngầm đòi hỏi nhưng dễ bị bỏ sót, xếp theo khả năng gặp phải. Mỗi dòng ghi test sẽ chứng minh nó.

- **Ví chết lâu, `tries` lên tới hàng nghìn.** Giãn cách phải dừng ở 30 s, không tràn số hay ra số âm. Test `backoff_isCappedAt30s_evenAfterManyTries` (Task 2).
- **Người mua chưa từng nạp tiền.** Debit trả `200 INSUFFICIENT_FUNDS`, không trả `404` hay `500`. Đơn quay về `RESERVED` như mọi lần thiếu tiền. Test `debit_walletNeverToppedUp_isInsufficientFunds` (Task 1).
- **Nạp tiền rồi gửi lại cùng mã cũ.** Ví trả lại `INSUFFICIENT_FUNDS` của lần đầu. Người mua thanh toán lại thì Order sinh `attemptId` mới (có từ 4a), nên lần mới thành công. Test `debitAgain_afterTopUp_returnsTheFirstAnswer` (Task 1); `smoke.sh` đi đúng luồng này (Task 3).
- **Số tiền xấu:** 0, âm, 3 chữ số thập phân, quá 12 chữ số phần nguyên, hay JSON không đọc được. Phải trả `400` problem+json, không trả `500` và không đổi số dư. Test `topUpAndDebit_badAmount_is400_andChangesNothing` (Task 1).
- **Ví trả `200` mà `status` lạ, hoặc body không phải JSON.** Không được coi là `FAILED`, vì đơn sẽ quay về `RESERVED` trong khi tiền có thể đã bị trừ.
  - `status` lạ: chuyển `NEEDS_REVIEW`, không phát message.
  - Body không đọc được (ví dụ một trang lỗi của proxy): giữ `PENDING` và gửi lại cùng mã, vì gửi lại là an toàn.

  Test `walletAnswersUnknownStatus_needsReview` (Task 2).

---

## Cấu trúc file

```
pom.xml                                         # + <module>wallet-provider</module>
Dockerfile                                      # + COPY wallet-provider/pom.xml; EXPOSE 8085; comment MODULE
wallet-provider/pom.xml                         # Task 1
wallet-provider/src/main/java/com/marketplace/wallet/
  WalletProviderApplication.java
  WalletController.java      # 3 endpoint, DTO record lồng trong class
  Wallets.java               # debit / topUp / balance bằng JdbcTemplate, mỗi hàm một transaction
  DebitConflictException.java
  ApiKeyFilter.java          # OncePerRequestFilter cho /wallets/**
wallet-provider/src/main/resources/application.yml
wallet-provider/src/main/resources/db/migration/V1__create_wallets.sql
wallet-provider/src/test/java/com/marketplace/wallet/
  WalletApiTests.java  TestcontainersConfiguration.java

payment-service/pom.xml                          # + spring-boot-starter-restclient; test: wiremock-spring-boot
payment-service/src/main/java/com/marketplace/payment/
  WalletClient.java          # mới: HTTP service interface
  HttpWallet.java            # mới: Wallet bằng WalletClient
  WalletClientConfig.java    # mới: @ImportHttpServices(group = "wallet")
  WalletAnswer.java          # + Rejected
  AttemptRunner.java         # giãn cách, NEEDS_REVIEW, settle có điều kiện
  PaymentAttemptRepository.java  # + settle, retryAfter
  PaymentAttempt.java        # bỏ succeed/fail; + NEEDS_REVIEW
  FakeWallet.java            # XOÁ
payment-service/src/main/resources/application.yml
payment-service/src/test/java/com/marketplace/payment/
  PaymentAttemptTests.java   # chỉ còn test của consumer
  WalletCallTests.java       # mới: runner + WireMock

postgres/init/01-databases.sh  compose.yaml  toxiproxy/toxiproxy.json      # Task 3
scripts/lib.sh  scripts/top-up.sh (mới)  scripts/seed-demo.sh  scripts/smoke.sh
scripts/demo-outage-recovery.sh  scripts/k6-duplicate-replay.sh  scripts/k5-slow-inventory.sh
http/checkout.http  http/wallet.http (mới)
scripts/k1-payment-retry.sh (mới)  scripts/k4-payment-outage.sh (mới)  scripts/demo-payment-timeout.sh   # Task 4
README.md  docs/journal/phase-4-event-driven-saga.md
docs/superpowers/specs/2026-12-08-marketplace-microservices-design.md (mục 9)
docs/superpowers/specs/2026-12-09-giai-doan-4-event-driven-saga-design.md (mục 4.8)                     # Task 5
```

---

### Task 1: `wallet-provider`

**Files:**
- Create: toàn bộ `wallet-provider/` như ở Cấu trúc file
- Modify: `pom.xml` (module)
- Test: `wallet-provider/src/test/java/com/marketplace/wallet/WalletApiTests.java`

**Interfaces:**
- Produces (Task 2, 3 và các script dùng HTTP API ở Global Constraints):
  - `Wallets.DebitResult debit(String buyerId, String merchantTxnId, BigDecimal amount)`, ném `DebitConflictException`
  - `BigDecimal topUp(String buyerId, BigDecimal amount)`
  - `BigDecimal balance(String buyerId)`
  - `record DebitResult(String merchantTxnId, String status)`

- [ ] **Step 1: Tạo module.**
  - `pom.xml` của module: parent `marketplace-parent`. Dependency: `spring-boot-starter-webmvc`, `spring-boot-starter-jdbc`, `spring-boot-starter-validation`, `spring-boot-starter-flyway`, `flyway-database-postgresql`, `spring-boot-starter-actuator`, `postgresql` (runtime). Test: `spring-boot-starter-webmvc-test`, `spring-boot-testcontainers`, `testcontainers-junit-jupiter`, `testcontainers-postgresql`. Plugin `spring-boot-maven-plugin`.
  - `TestcontainersConfiguration` chỉ có Postgres, chép từ payment-service và bỏ bean Kafka.
  - `application.yml`:
    - `server.port: 8085`;
    - datasource `jdbc:postgresql://localhost:5432/wallet`, user `wallet`, mật khẩu `${WALLET_DB_PASSWORD:wallet}`;
    - `spring.mvc.problemdetails.enabled: true`;
    - `wallet.api-key: ${WALLET_API_KEY:wallet-dev-key}`, kèm comment "local development only".

  Migration `V1__create_wallets.sql`:

  ```sql
  CREATE TABLE wallets (
      buyer_id VARCHAR(64)   PRIMARY KEY,
      balance  NUMERIC(14,2) NOT NULL CONSTRAINT ck_wallet_balance CHECK (balance >= 0)
  );
  CREATE TABLE debits (
      merchant_txn_id VARCHAR(64)   PRIMARY KEY,           -- the UNIQUE that keeps one of two racing calls
      buyer_id        VARCHAR(64)   NOT NULL,
      amount          NUMERIC(14,2) NOT NULL CONSTRAINT ck_debit_amount CHECK (amount > 0),
      status          VARCHAR(32)   NOT NULL,              -- SUCCEEDED | INSUFFICIENT_FUNDS
      created_at      TIMESTAMPTZ   NOT NULL DEFAULT now()
  );
  ```

- [ ] **Step 2: Viết test hỏng `WalletApiTests`.** Dùng `@SpringBootTest` + `@AutoConfigureMockMvc` + `MockMvcTester` + `@Import(TestcontainersConfiguration.class)`. Mỗi test dùng `buyerId` ngẫu nhiên. Mọi request có `X-Api-Key: wallet-dev-key`, trừ test về key.
  - `topUp_createsTheWallet_andAddsUp`: nạp 100.00 rồi 50.50 thì nhận `{balance: 150.50}`; `GET` trả `150.50`.
  - `balance_ofUnknownWallet_isZero`: `GET` một ví chưa có trả `200 {balance: 0}`.
  - `debit_withEnoughMoney_succeeds`: nạp 100, debit 30 thì `{merchantTxnId, status: "SUCCEEDED"}`, số dư 70.
  - `debit_walletNeverToppedUp_isInsufficientFunds`: trả `200` + `INSUFFICIENT_FUNDS`; có một dòng `debits` với trạng thái đó; không có dòng `wallets` nào bị tạo hay đổi.
  - `debit_moreThanTheBalance_isInsufficientFunds_andBalanceUnchanged`.
  - `debitTwice_sameTxn_debitsOnce`: hai lần cùng mã, cùng số tiền thì cả hai trả `SUCCEEDED` và số dư chỉ giảm một lần.
  - `debitAgain_afterTopUp_returnsTheFirstAnswer`: số dư 0, debit `t1` 10 thì `INSUFFICIENT_FUNDS`; nạp 100; debit lại `t1` 10 vẫn `INSUFFICIENT_FUNDS`, số dư 100; debit `t2` 10 thì `SUCCEEDED`.
  - `sameTxn_otherAmountOrOtherBuyer_is409`: `409` problem+json cho cả hai trường hợp; số dư không đổi.
  - `sameTxnConcurrently_debitsOnce`: nạp 100; 8 thread cùng debit `t1` 30, chờ nhau bằng `CountDownLatch`. Cả 8 trả `200 SUCCEEDED`, số dư 70, `debits` có đúng 1 dòng.
  - `concurrentDebits_neverGoNegative`: nạp 100; 10 thread mỗi thread debit 30 với mã khác nhau. Đúng 3 `SUCCEEDED`, 7 `INSUFFICIENT_FUNDS`, số dư 10.
  - `topUpAndDebit_badAmount_is400_andChangesNothing`: dùng `@ParameterizedTest` với `0`, `-1`, `1.001`, `1000000000000.00` và body `{"amount":"abc"}`. Cả top-up và debit đều trả `400` problem+json; số dư và `debits` không đổi. Thêm `merchantTxnId` dài 65 ký tự thì cũng `400`.
  - `missingOrWrongKey_is401_healthIsOpen`: không có key hoặc key sai thì `401` problem+json cho cả 3 endpoint; `/actuator/health` trả `200` khi không có key.

- [ ] **Step 3: Chạy test, phải hỏng.**
  Run: `./mvnw -B -pl wallet-provider test`
  Expected: FAIL, vì chưa có class nào.

- [ ] **Step 4: Viết `Wallets`, `WalletController`, `ApiKeyFilter`, `DebitConflictException`, `WalletProviderApplication`.**
  - `debit` chạy trong một `@Transactional` (READ COMMITTED), theo thuật toán sau. Thứ tự các bước là thứ bảo đảm M1 nên phải giữ đúng:

    ```
    1. INSERT INTO debits (merchant_txn_id, buyer_id, amount, status)
       VALUES (?, ?, ?, 'PROCESSING') ON CONFLICT (merchant_txn_id) DO NOTHING
       -- a racing call with the same id waits here until the first one commits
    2. if 0 rows inserted: SELECT buyer_id, amount, status FROM debits WHERE merchant_txn_id = ?
         buyer or amount differ (compareTo) -> throw DebitConflictException
         else return the stored status
    3. UPDATE wallets SET balance = balance - ? WHERE buyer_id = ? AND balance >= ?
       status = (1 row) ? SUCCEEDED : INSUFFICIENT_FUNDS
    4. UPDATE debits SET status = ? WHERE merchant_txn_id = ?; return
    ```

  - `topUp`: `INSERT … ON CONFLICT (buyer_id) DO UPDATE SET balance = wallets.balance + EXCLUDED.balance RETURNING balance`.
  - `balance`: không có dòng thì trả `0.00`.
  - Kiểm tra dữ liệu bằng Bean Validation trên record request và trên `@PathVariable`:
    - `@NotNull @DecimalMin(value = "0.01") @Digits(integer = 12, fraction = 2)`;
    - `@NotBlank @Size(max = 64)`.
  - `DebitConflictException` được ánh xạ thành `409` problem+json qua `@ResponseStatus(HttpStatus.CONFLICT)` hoặc `ErrorResponseException`.
  - `ApiKeyFilter`:
    - chỉ lọc đường dẫn bắt đầu bằng `/wallets/`;
    - so key bằng `MessageDigest.isEqual`;
    - sai key thì ghi `401` với `Content-Type: application/problem+json` và body `{"title":"Unauthorized","status":401,"detail":"missing or wrong X-Api-Key"}`.

- [ ] **Step 5: Chạy test, phải qua.**
  Run: `./mvnw -B -pl wallet-provider test`
  Expected: PASS, mọi test của `WalletApiTests`.

- [ ] **Step 6: Commit.**

  ```bash
  git add pom.xml wallet-provider
  git commit -m "feat(wallet): wallet provider with idempotent debits, top-ups and an API key"
  ```

---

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

### Task 3: Compose, seed, smoke và các script đang trả tiền

**Files:**
- Modify: `Dockerfile`, `postgres/init/01-databases.sh`, `compose.yaml`, `toxiproxy/toxiproxy.json`, `scripts/lib.sh`, `scripts/seed-demo.sh`, `scripts/smoke.sh`, `scripts/demo-outage-recovery.sh`, `scripts/k6-duplicate-replay.sh`, `scripts/k5-slow-inventory.sh` (chỉ dòng hướng dẫn quay về chế độ thường), `http/checkout.http`
- Create: `scripts/top-up.sh`, `http/wallet.http`

**Interfaces:**
- Produces (Task 4 dùng), trong `lib.sh`:
  - `sub_of TOKEN`: in claim `sub`. Giải phần payload của JWT theo base64url: đổi `-_` thành `+/`, thêm `=` cho đủ bội số của 4, rồi `jq -r .sub`.
  - `wallet_balance SUB`: in số dư, `GET $WALLET_URL/wallets/SUB` kèm key.
  - `top_up SUB AMOUNT`: in số dư mới; HTTP khác `200` thì `fail`.
  - `amount_eq A B`: thành công khi `jq -n "$A == $B"` ra `true`.
  - `chaos_up`: giờ đặt thêm `PAYMENT_WALLET_URL=http://toxiproxy:18085`.
  - `toxic_proxy_enabled PROXY true|false`: `POST $TOXIPROXY_URL/proxies/PROXY` với `{"enabled": …}`.
  - `debits_of SUB`: in số dòng `debits` của người mua, qua `docker compose exec -T postgres psql -U wallet -d wallet -tA`.

- [ ] **Step 1: Hạ tầng.**
  - **Dockerfile:**
    - `COPY wallet-provider/pom.xml wallet-provider/`;
    - `EXPOSE` thêm 8085;
    - comment danh sách `MODULE` thêm `wallet-provider`.
  - **Init Postgres:** thêm `create_database wallet "${WALLET_DB_PASSWORD:-wallet}"`.
  - **compose.yaml:**
    - postgres có thêm `WALLET_DB_PASSWORD`;
    - service mới `wallet-provider`:
      - build `MODULE: wallet-provider`, chờ postgres healthy;
      - env `SPRING_DATASOURCE_URL: jdbc:postgresql://postgres:5432/wallet`, `WALLET_DB_PASSWORD`, `WALLET_API_KEY: ${WALLET_API_KEY:-wallet-dev-key}`;
      - `mem_limit: 320m`, cổng `8085:8085`;
      - comment: "plays the external wallet provider: outside the marketplace, API key instead of Keycloak";
    - payment có thêm `WALLET_URL: ${PAYMENT_WALLET_URL:-http://wallet-provider:8085}` và `WALLET_API_KEY`. **Không** thêm `depends_on` tới wallet-provider: Payment phải chịu được việc ví chưa sống (K4);
    - comment của `toxiproxy` nói thêm proxy `wallet`.
  - **toxiproxy.json:** thêm `{"name":"wallet","listen":"0.0.0.0:18085","upstream":"wallet-provider:8085","enabled":true}`.

- [ ] **Step 2: Sửa `lib.sh`** theo Interfaces ở trên. Thêm `scripts/top-up.sh USER AMOUNT`: lấy token của USER, tìm `sub`, gọi `top_up`, in `"<user> balance: <x>"`. Script này cho người chạy demo nạp tiền khi dùng web (6.8 của thiết kế tổng).

- [ ] **Step 3: Sửa `seed-demo.sh`.**
  - Chờ `$WALLET_URL` healthy.
  - Với `buyer1` và `buyer2`: nếu số dư nhỏ hơn 1000.00 thì nạp phần còn thiếu, để chạy lại script vẫn an toàn.
  - Comment của sản phẩm 12000.00 đổi thành: "costs more than the 1000.00 the seed gives each buyer: paying is declined until `scripts/top-up.sh buyer1 12000`".

- [ ] **Step 4: Viết lại phần thanh toán của `smoke.sh`.** Người mua là `buyer18`. Thêm tham số thứ 8 `wallet_url` (mặc định `http://localhost:8085`) và chờ nó healthy. Sau khi giỏ đã được xoá, luồng chạy như sau:
  1. Lấy `b0 = wallet_balance $sub`, **trước khi tạo sản phẩm B**. Giá B là `b0 + 50.00` (tính bằng `jq`); giá A giữ 19.99.
  2. Nạp 39.98 (bằng 2 × A). Trả A thì `PAID`, tồn kho A còn 3, số dư bằng `b0`.
  3. Trả B thì đơn quay về `RESERVED` với `paymentFailure == "INSUFFICIENT_FUNDS"`, giữ vòng chờ hiện có.
  4. Nạp 50.00. Trả B lần nữa thì `PAID`. Số dư bằng `0` (`amount_eq`). Tồn kho B còn 4.
  5. Kiểm tra huỷ đơn với một checkout mới gồm 1 sản phẩm A: chờ `RESERVED`, tồn kho A còn 2; huỷ thì `CANCELLED(BUYER_CANCELLED)`, tồn kho A trở lại 3.
  6. Người bán xác nhận A (giữ nguyên). Đây là chỗ 4c nối tiếp.

  Đổi các comment còn nhắc "fake wallet limit".

- [ ] **Step 5: Các script cũ có bước trả tiền.**
  - `demo-outage-recovery.sh`: trước `POST …/pay`, gọi `top_up "$(sub_of "$buyer")" 10.00`.
  - `k6-duplicate-replay.sh`:
    - nạp 30.00 trước khi trả 3 đơn;
    - ảnh chụp thêm `wallet_balance` của `buyer1` và số dòng `debits` có `merchant_txn_id` thuộc các `payment_attempts` của lượt chạy (đọc id từ DB `payment`, đếm ở DB `wallet`);
    - cập nhật comment đầu file.
  - `k5-slow-inventory.sh`: dòng "Back to normal mode" thành `docker compose up -d --force-recreate gateway payment`.
  - `http/checkout.http`: bỏ ví dụ "above the fake wallet limit".
  - `http/wallet.http`: 3 request của wallet-provider, có biến `@apiKey = wallet-dev-key`.

- [ ] **Step 6: Chạy trên stack thật.**
  Run:
  ```bash
  docker compose down -v && docker compose up -d --build
  bash scripts/smoke.sh && bash scripts/smoke.sh   # lần 2: b0 = 0, vẫn xanh
  bash scripts/seed-demo.sh && bash scripts/seed-demo.sh
  bash scripts/demo-outage-recovery.sh
  bash scripts/k6-duplicate-replay.sh
  ```
  Expected:
  - `SMOKE OK` hai lần;
  - `SEED OK` hai lần, và `buyer1` có số dư 1000.00 sau lần thứ hai;
  - `demo-outage-recovery.sh` và `k6-duplicate-replay.sh` kết thúc không có `FAILED`.

- [ ] **Step 7: Commit.**

  ```bash
  git add Dockerfile compose.yaml postgres toxiproxy scripts http
  git commit -m "build: run the wallet provider in compose; smoke pays with a real wallet and tops up after a decline"
  ```

---

### Task 4: Script K1, K4 và M1

**Files:**
- Create: `scripts/k1-payment-retry.sh`, `scripts/k4-payment-outage.sh`
- Modify: `scripts/demo-payment-timeout.sh`

**Interfaces:**
- Consumes: hàm của `lib.sh` (Task 3).
- Quy ước chung: mỗi script mở đầu bằng comment mô tả kịch bản, cách chạy và việc nó dựng lại khi thoát. `trap restore EXIT` đưa `order` và `payment` về cấu hình mặc định bằng `docker compose up -d order payment`, không truyền biến tạm. Có `FAIL_PREFIX` riêng. Dòng cuối in `K1 OK`, `K4 OK` hoặc `M1 OK`. Mỗi script tự tạo shop và sản phẩm có slug `"<script>-$(date +%s)"`.

- [ ] **Step 1: `k1-payment-retry.sh`** (`buyer19`, `ORDER_PAYMENT_DEADLINE=30s docker compose up -d order`, chờ order healthy):
  1. **Thử lại sau khi thiếu tiền:**
     - lấy `b0`; tạo sản phẩm giá `b0 + 10.00`, tồn kho 5; checkout và chờ `RESERVED`;
     - trả tiền thì đơn quay về `RESERVED` với `INSUFFICIENT_FUNDS`;
     - in `"declined: balance <b0>, order <total>"`;
     - nạp 10.00, trả lại thì `PAID`, số dư bằng 0;
     - `debits_of` tăng đúng 2 (một lần thất bại, một lần thành công, hai mã khác nhau).
  2. **Quá hạn:** một checkout khác (tồn kho của sản phẩm thứ hai là 5, đặt 1) chờ `RESERVED`, rồi không làm gì. Đơn phải tới `CANCELLED` với `cancelReason == "PAYMENT_EXPIRED"` trong vòng 60 s, và tồn kho trở lại 5 trong vòng 30 s. In số giây từ `RESERVED` tới `CANCELLED`.

- [ ] **Step 2: `k4-payment-outage.sh`** (`buyer20`; chạy `ORDER_PAYMENT_DEADLINE=30s chaos_up`, nên cả hai phần dùng cùng một cấu hình):
  1. **(a) Payment chết:**
     - nạp đúng giá đơn; `docker compose stop payment`;
     - trả tiền nhận `202`, đơn `PAYING`;
     - ngủ 40 s (qua hạn chót 30 s), đơn **vẫn** `PAYING`;
     - ghi thời điểm rồi `docker compose start payment`; đơn tới `PAID` trong vòng 120 s;
     - số dư giảm đúng giá đơn một lần, `debits_of` tăng 1;
     - in `"recovered <n> s after payment started"`.
  2. **(b) Ví không với tới được:**
     - nạp đúng giá đơn; `toxic_proxy_enabled wallet false`;
     - trả tiền; chờ tới khi `payment_attempts.tries` của lần thử này ≥ 3 (đọc từ DB `payment`), đơn vẫn `PAYING`;
     - `toxic_proxy_enabled wallet true`, ghi thời điểm; đơn `PAID` trong vòng 60 s;
     - số dư giảm một lần, `debits_of` tăng 1;
     - in số lần thử và `"recovered <n> s after the wallet came back"`;
     - `restore` cũng bật lại proxy `wallet`.

- [ ] **Step 3: Viết lại `demo-payment-timeout.sh`** (`buyer20`, `chaos_up`):
  - nạp đúng giá đơn; thêm `toxic_latency wallet 5000 downstream`. Chỉ làm chậm chiều trả lời, nên ví trừ tiền ngay mà Payment hết giờ chờ (2 s);
  - trả tiền; chờ tới khi `tries` ≥ 2, lúc đó đơn vẫn `PAYING`;
  - kiểm tra `debits_of` tăng đúng 1 và số dư đã giảm đúng một lần, **trong khi vẫn đang chậm**. In `"wallet debited once, payment still waiting: tries=<n>"`;
  - `toxic_clear wallet`; đơn `PAID` trong vòng 60 s; số dư và `debits_of` không đổi thêm;
  - comment đầu file: "M1 (phase 3): the payment timed out and the order was cancelled although the money was taken. Since phase 4b: same merchantTxnId resent, charged once, order PAID".

- [ ] **Step 4: Chạy cả ba.**
  Run: `bash scripts/k1-payment-retry.sh && bash scripts/k4-payment-outage.sh && bash scripts/demo-payment-timeout.sh && bash scripts/smoke.sh`
  Expected: `K1 OK`, `K4 OK`, `M1 OK`, `SMOKE OK`; sau đó `docker compose ps` không còn biến tạm (order có hạn chót 15 phút, payment gọi thẳng `wallet-provider:8085`). Ghi lại các số giây in ra để dùng ở Task 5.

- [ ] **Step 5: Commit.**

  ```bash
  git add scripts
  git commit -m "test: K1 payment retry, K4 payment and wallet outage, M1 slow wallet charged once"
  ```

---

### Task 5: Tài liệu của mốc 4b

**Files:**
- Modify: `README.md`, `docs/journal/phase-4-event-driven-saga.md`, `docs/superpowers/specs/2026-12-08-marketplace-microservices-design.md` (mục 9), `docs/superpowers/specs/2026-12-09-giai-doan-4-event-driven-saga-design.md` (mục 4.8)

- [ ] **Step 1: README.**
  - Bảng cổng thêm `8085 | wallet-provider`. Dòng 8083 đổi thành "lần thử thanh toán, gọi wallet-provider".
  - Thay đoạn "Bộ sách sưu tầm bìa da … ví giả lập ở mốc 4a" bằng: seed nạp 1000.00 cho `buyer1` và `buyer2`; trả đơn 12000.00 thì thất bại; `scripts/top-up.sh buyer1 12000` rồi bấm "Thanh toán" lại.
  - Mục "Kịch bản lỗi": thêm `k1-payment-retry.sh`, `k4-payment-outage.sh`, `demo-payment-timeout.sh`, mỗi script một dòng mô tả.
  - Mục "Chế độ chaos": thêm proxy `wallet`.
  - Ghi chú: cần `docker compose down -v` một lần để tạo database `wallet`.
  - Mục "Tiến hoá": thêm dòng mốc 4b. Bỏ câu "Ví giả lập của mốc 4a nằm trong payment-service…".

- [ ] **Step 2: Journal giai đoạn 4, thêm phần "Mốc 4b".**
  - Đã làm gì.
  - M1 trước và sau: giai đoạn 3 thì đơn bị huỷ dù tiền đã bị trừ; 4b thì số liệu của `demo-payment-timeout.sh`.
  - Thời gian phục hồi của K4 (a) và (b), K1 quá hạn, lấy từ Task 4.
  - Giới hạn đã biết:
    - ví chết lâu hơn TTL 24 giờ của Inventory;
    - `NEEDS_REVIEW` phải xử lý tay, chưa có công cụ;
    - API key tĩnh trong repo.
  - Bỏ hai dòng nợ đã trả: "`PaymentAttempt.record()` đọc rồi mới ghi" (sửa bằng `settle_twice_publishesOnce`) và "Ví giả tạm thời".

- [ ] **Step 3: Mục 9 của thiết kế tổng.**
  - Dòng đầu: cập nhật ngày, bỏ chữ "trên nhánh `phase-4`", ghi "4a, 4b xong; còn 4c".
  - Bảng giai đoạn: giai đoạn 4 thành "🔄 Đang làm — 4a, 4b xong".
  - Thêm bảng "Tiêu chí hoàn thành mốc 4b" theo 4 tiêu chí ở mục 8 của spec giai đoạn 4, kèm kết quả thật.
  - Bảng K1–K6:
    - **K1** thành **Đạt** (`k1-payment-retry.sh`);
    - **K4** thành **Đạt** (`demo-outage-recovery.sh` + `k4-payment-outage.sh`);
    - **K3** giữ "Một phần": mỗi lần thử trừ tiền nhiều nhất một lần (`sameTxnConcurrently_debitsOnce`, M1 test), checkout trùng chờ giai đoạn 5.
  - Mục "Còn nợ": M1 đã trả, ví giả đã thay; thêm nợ mới từ journal.

- [ ] **Step 4: Spec giai đoạn 4, mục 4.8.** Thêm các dòng cho những chỗ plan chi tiết hơn spec:
  - `200` với `status` lạ, hay 4xx khác `401`, thì `NEEDS_REVIEW` như `409`;
  - giãn cách tính từ `tries`;
  - ghi kết quả có điều kiện `status = 'PENDING'`;
  - wallet-provider không phụ thuộc `common`.

- [ ] **Step 5: Kiểm tra toàn bộ.**
  Run: `./mvnw -B verify`
  Expected: BUILD SUCCESS. Sau khi push nhánh, CI (`test`, `compose-smoke`) xanh.

- [ ] **Step 6: Commit.**

  ```bash
  git add README.md docs
  git commit -m "docs: phase 4b wallet, K1 and K4 results, M1 resolved"
  ```

- [ ] **Step 7: Push branch và tạo PR.**

  Khi chạy bằng workflow `Execute plan` trên GitHub Actions thì **bỏ qua bước này**: workflow tự push và mở PR (quy tắc 3 trong `.github/plan-runner/prompt.md`). Khi chạy trên máy:

  ```bash
  git push -u origin phase-4b
  gh pr create --base main --head phase-4b --title "Giai đoạn 4b: ví và thanh toán đúng một lần" --body-file <file>
  ```

  Body PR viết bằng tiếng Việt, gồm `## Tóm tắt` (theo từng task), `## Cách kiểm tra` (lệnh test và script đã chạy, kèm kết quả), `## Cần người kiểm tra`; dòng cuối là `🤖 Generated with [Claude Code](https://claude.com/claude-code)`.
  Expected: `gh pr view phase-4b --json state -q .state` in `OPEN`.
