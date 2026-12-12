### Task 7: Load test K3, baseline và tài liệu

**Files:**
- Create: `scripts/k3-duplicate-checkout.sh`, `scripts/k6/k3-duplicate-checkout.js`, `docs/adr/0007-what-counts-as-a-duplicate-checkout.md`, `docs/journal/phase-5-concurrency-and-load.md`
- Modify: `scripts/k6/run-baseline.sh`, `README.md`, `docs/superpowers/specs/2026-12-08-marketplace-microservices-design.md` (mục 9)

- [ ] **Step 1: `k3-duplicate-checkout.js`** (k6 2.4.0, theo khuôn của `checkout-baseline.js`).
  - Scenario `per-vu-iterations`: `VUS = 15` (người mua `buyer01`…`buyer15`), `ITERATIONS = 20` mỗi người. Tổng 300 vòng.
  - Mỗi vòng:
    1. `PUT /api/cart/items/${PRODUCT_ID}` số lượng 1;
    2. `http.batch` 5 `POST /api/checkout` cùng lúc (tag `name: checkout`): hai request cùng header `Idempotency-Key: k3-${__VU}-${__ITER}-${Date.now()}`, ba request không có header (giả "nhiều tab");
    3. chờ giỏ rỗng như baseline (tối đa 5 s, không đo).
  - Mỗi request chỉ được trả `200` hoặc `422`. Mọi `200` trong một vòng phải cùng `checkoutId`. Đúng **một** `200` không có header `Idempotent-Replayed`.
  - Metric:
    - `Counter`: `checkouts_created`, `checkouts_replayed`, `checkouts_empty_cart`;
    - `Rate`: `one_checkout_per_round`, threshold `rate==1`;
    - `http_req_duration{name:checkout}` với `summaryTrendStats: ['avg','med','p(95)','p(99)','max']`.
  - Có tối đa 5 request mỗi người mỗi vòng, nằm trong mặc định rate limit của 5b.

- [ ] **Step 2: `k3-duplicate-checkout.sh`.**
  1. Lấy token `seller1`, tạo shop và một sản phẩm giá 10.00, tồn kho 1.000.000 (theo `setup()` của baseline).
  2. Ghi lại `started_at` bằng `date -u +%FT%TZ`.
  3. Chạy k6 trong Docker như `run-baseline.sh`, `--summary-export=/results/k3-duplicate-checkout-phase-5a.json`, truyền `PRODUCT_ID`.
  4. Kiểm tra trong database `orders`. Với `subs` = `sub` của `buyer01`…`buyer15` và `rounds` = số vòng đã chạy (`iterations` trong file kết quả):
     - `SELECT count(*), count(DISTINCT checkout_id) FROM orders WHERE buyer_id IN (subs) AND created_at >= started_at` phải ra đúng `rounds rounds`;
     - số dòng `checkouts` của các `buyer_id` đó từ `started_at` cũng phải bằng `rounds`.
  5. In `K3 OK` kèm `rounds`, `checkouts_created`, `checkouts_replayed`, `checkouts_empty_cart`, p50/p95/p99 của checkout. Sai bất kỳ điều kiện nào thì in `K3 FAILED: …` và thoát mã khác 0.

- [ ] **Step 3: Chạy K3 và baseline.**
  - `run-baseline.sh` nhận biến `RESULT` (mặc định `checkout-baseline-phase-5a`) làm tên file kết quả, để không ghi đè kết quả của giai đoạn 4.

  Run: `bash scripts/k3-duplicate-checkout.sh && bash scripts/k6/run-baseline.sh`
  Expected: `K3 OK`; baseline kết thúc không vi phạm threshold. Ghi p50/p95/p99 của cả hai lần chạy.

- [ ] **Step 4: ADR-007**, theo dạng ADR-003 đến ADR-005 (bối cảnh, quyết định, hệ quả, đối chiếu production):
  - hai định nghĩa "trùng" (gửi lại cùng request, checkout lại cùng giỏ); vì sao chọn phiên bản giỏ (spec 4.5);
  - thứ tự tra cứu ở 7.2; vì sao không có "cùng khoá khác nội dung → 422";
  - phiên bản giỏ không lùi khi Redis mất dữ liệu (Global Constraints);
  - giới hạn: sửa giỏ trong khoảng trễ của outbox rồi checkout lại thì dòng cũ bị đặt lần nữa;
  - đối chiếu: `Idempotency-Key` theo cách của các API thanh toán.

- [ ] **Step 5: Journal giai đoạn 5** (file mới, phần "5a — Redis, Cart và chống checkout trùng"):
  - đã xây;
  - quyết định trong lúc làm (kể cả các quyết định của người lập kế hoạch trong plan này);
  - số liệu K3 và baseline so với giai đoạn 4 (p50 13,3 ms, p95 25,0 ms, p99 51,1 ms);
  - nợ đã trả: "dòng mới thêm lại bị xoá", K3 checkout trùng;
  - giới hạn đã biết của 5a.

- [ ] **Step 6: README và mục 9 của thiết kế tổng.**
  - README:
    - bảng cổng thêm 8088 (cart-service), 6379 (Redis);
    - sơ đồ container thêm Redis và cart-service;
    - cách chạy K3;
    - ghi chú `docker compose down -v` khi lên 5a (user Redis, client `marketplace-cart`);
    - mục "Tiến hoá" thêm mốc 5a.
  - Mục 9:
    - giai đoạn 5 "🟡 Đang làm (5a xong)";
    - bảng "Tiêu chí hoàn thành mốc 5a" theo 5 tiêu chí ở mục 8 của spec giai đoạn 5;
    - K3 thành **Đạt** (dẫn test và `k3-duplicate-checkout.sh`);
    - mục "Còn nợ": chuyển hai khoản đã trả sang "Đã trả ở mốc 5a".

- [ ] **Step 7: Kiểm tra toàn bộ.**
  Run: `./mvnw -B verify`
  Expected: BUILD SUCCESS. Sau khi push nhánh, CI (`test`, `compose-smoke`) xanh.

- [ ] **Step 8: Commit.**

  ```bash
  git add scripts docs README.md
  git commit -m "docs: ADR-007, K3 under load, phase 5a in the journal and README"
  ```

- [ ] **Step 9: Push branch và tạo PR.**

  Khi chạy bằng workflow `Execute plan` trên GitHub Actions thì **bỏ qua bước này**: workflow tự push và mở PR (quy tắc 3 trong `.github/plan-runner/prompt.md`). Khi chạy trên máy:

  ```bash
  git push -u origin phase-5a
  gh pr create --base main --head phase-5a --title "Giai đoạn 5a: Redis, Cart và chống checkout trùng" --body-file <file>
  ```

  Body PR viết bằng tiếng Việt, gồm:
  - `## Tóm tắt` (theo từng task);
  - `## Cách kiểm tra` (lệnh test và script đã chạy, kèm kết quả);
  - `## Cần người kiểm tra`;
  - dòng cuối: `🤖 Generated with [Claude Code](https://claude.com/claude-code)`.

  Expected: `gh pr view phase-5a --json state -q .state` in `OPEN`.
