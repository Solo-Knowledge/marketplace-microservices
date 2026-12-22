### Task 5: Kịch bản S2, flash sale phóng to

**Files:**
- Create: `scripts/k6/s2-flash-sale.js`

**Interfaces:**
- Consumes: `tokens.json`, `seller-token`, `products.json` (dùng `products[0..waves-1]`, mỗi đợt một sản phẩm), `profiles.json` mục `s2`.
- Produces:
  - Mỗi đợt `w` (đánh số từ 1):
    - seller tạo sale `POST /api/inventory/flash-sales` (giá 5.00, `quota`, mở sau 15 s, kéo dài `saleSeconds`);
    - `waves[w-1]` người mua bấm "Mua ngay" (`POST /api/flash-sales/<id>/orders`) trong vòng 1 s sau khi mở;
    - người thua (`409`) thử lại mỗi `retryEverySeconds` cho tới 5 s trước khi đợt kết thúc;
    - mọi người thắng đều trả tiền (chờ `RESERVED`, gọi `pay`, chờ `PAID`).
  - Giữa hai đợt nghỉ `gapSeconds`.
  - Tag: `wave` (số đợt), `action` ∈ {`buy_now`,`buy_poll`,`pay`}, `outcome` ∈ {`winner`,`loser`} cho `buy_now`.
  - Trend `buy_now_winner`, `buy_now_loser` (ms). Threshold luôn đúng cho `{wave:<w>}` của hai Trend này, để summary có p95 theo đợt.
  - Ghi `sales.json` (`[{wave, saleId, productId, quota, opensAt, endsAt}]`) vào `/work`, qua `handleSummary`.

- [ ] **Step 1: Viết `s2-flash-sale.js`.** Dựa trên `k2-flash-sale.js`; ghi trong comment đầu file những điểm S2 khác K2 (như Task 4). Thời điểm mở của đợt `w` tính từ thời điểm đã tạo sale, không dùng thời gian của máy.
- [ ] **Step 2: Chạy thử trên k3d với profile `probe` ở lớp 2.**
  1. `STACK=k3d BENCH_CPU_REQUEST=100m bash scripts/bench/prepare.sh layer2 40 /tmp/bench-prep`.
  2. Chạy k6 như Task 3, Step 2, với `s2-flash-sale.js` và `RUN_ID=probe-s2`.
  3. Kiểm tra từng sale trong `sales.json`:
     - `sql orders "SELECT count(*) FROM orders WHERE flash_sale_id='<id>' AND status='PAID'"` bằng `quota`;
     - số người mua có hơn một đơn trong sale là 0;
     - `remaining` của sale là 0.
  4. Trong Prometheus có `kube_horizontalpodautoscaler_status_desired_replicas{horizontalpodautoscaler="inventory"}`.
  Ghi lại HPA có scale hay không. Trên runner, với profile probe, không bắt buộc phải scale.
- [ ] **Step 3: Commit** `feat(bench): the S2 scaled-up flash sale`.

