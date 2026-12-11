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

