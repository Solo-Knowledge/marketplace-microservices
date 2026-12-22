### Task 7: Dashboard "Benchmark"

**Files:**
- Create: `observability/dashboards-k8s/benchmark.json`
- Modify: `scripts/check-dashboards.sh`

**Interfaces:**
- Produces:
  - Dashboard uid `benchmark`, tên "Benchmark", làm mới 5 s, biến `run_id` (`label_values(http_reqs_total{job="k6"}, run_id)`).
  - Hàng trên, phía k6, lọc theo `run_id="$run_id"`:
    - VU (`vus`);
    - request/giây theo `action`;
    - tỉ lệ "xem dưới 250 ms" và "checkout dưới 250 ms" (từ bucket `le="250"`);
    - lỗi theo `action` (`expected_response="false"`);
    - p95 người thắng/thua của S2 theo `wave`.
  - Hàng dưới, phía server, cùng trục thời gian:
    - p95 checkout của `order-service`;
    - CPU theo pod so với limit;
    - HikariCP pending;
    - consumer lag;
    - replica hiện có / mong muốn của HPA.
  - `check-dashboards.sh` nhận thêm hai biến:
    - `CHECK_AT` (epoch giây): truyền `time=` cho mọi truy vấn;
    - `RUN_ID`: thay `$run_id`.
    Khi `RUN_ID` được đặt, `benchmark.json` có trong danh sách kiểm tra. Khi không đặt, dashboard này được bỏ qua. Panel S2 nằm trong `EMPTY_OK` khi `run_id` là của S1, và ngược lại với panel của S1.

- [ ] **Step 1: Viết `benchmark.json`.** Dùng lại khuôn panel, đơn vị và tiếng Việt của `system.json`.
- [ ] **Step 2: Sửa `check-dashboards.sh`.**
- [ ] **Step 3: Kiểm tra.** Sau một lần chạy probe S1 (Task 6, Step 3), chạy `STACK=k3d RUN_ID=<run_id> CHECK_AT=<thời điểm giữa bậc 3> bash scripts/check-dashboards.sh`. `<run_id>` và thời điểm lấy trong `meta.json`. Kỳ vọng: `DASHBOARDS OK`. Chạy thêm `STACK=k3d bash scripts/check-dashboards.sh`, không đặt `RUN_ID`: kỳ vọng vẫn `DASHBOARDS OK` như trước.
- [ ] **Step 4: Cập nhật `k3d-up.sh` nếu cần** để ConfigMap `dashboards` chứa file mới (`--from-file=observability/dashboards-k8s` đã lấy cả thư mục, nên chỉ cần kiểm tra). Mở `http://localhost:3000/d/benchmark` qua `curl` API `/api/dashboards/uid/benchmark`. Kỳ vọng: `200`.
- [ ] **Step 5: Commit** `feat(monitor): the benchmark dashboard`.

