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

