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
