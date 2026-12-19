### Task 7: Chi phí telemetry, và K1–K6 có quan sát

**Files:**
- Create: `docs/journal/phase-6-observability-and-resilience.md`, `docs/images/phase-6-{trace,k4,k5}.png`, kết quả trong `scripts/k6/results/`
- Modify: `scripts/k5-slow-inventory.sh` (thêm biến `RESULT`, mặc định giữ tên cũ)

- [ ] **Step 1: Đo chi phí.** Từ volume trống, `seed-demo.sh`, một lần baseline làm nóng không tính. Rồi xen kẽ tắt, bật, ba lần mỗi bên, chờ load trung bình 1 phút dưới 3 trước mỗi lần. `lgtm` chạy trong cả hai phía, chỉ đổi `TELEMETRY_ENABLED`, để so đúng phần việc của app.

  ```bash
  TELEMETRY_ENABLED=false docker compose --profile observability up -d   # rồi true
  RESULT=checkout-baseline-phase-6-off-1 bash scripts/k6/run-baseline.sh
  ```

  Ghi trung vị p50, p95, p99, checkout mỗi giây và RAM từng container. p95 tăng quá 20% thì thử `TRACING_SAMPLING=0.1`, đo lại, và đổi mặc định nếu nó giải quyết được.

- [ ] **Step 2: Chạy K1 đến K6 khi telemetry bật.** `export TELEMETRY_ENABLED=true` trước: các script gọi `docker compose up` và sẽ tắt telemetry nếu thiếu biến này.

  ```bash
  bash scripts/k1-payment-retry.sh
  RESULT=k2-flash-sale-redis-phase-6 bash scripts/k2-flash-sale.sh redis
  RESULT=k3-duplicate-checkout-phase-6 bash scripts/k3-duplicate-checkout.sh
  bash scripts/k4-payment-outage.sh
  RESULT=k5-level-3-phase-6 bash scripts/k5-slow-inventory.sh 3
  bash scripts/k6-duplicate-replay.sh
  docker compose up -d --force-recreate gateway payment order inventory shipping
  ```

  Expected: mỗi script in dòng `OK` của nó. K2 được phép chỉ trượt ngưỡng độ trễ. Lỗi về độ đúng thì dừng và điều tra trước khi đi tiếp. Ghi giờ bắt đầu và kết thúc của từng kịch bản để mở đúng khoảng thời gian trên dashboard.

- [ ] **Step 3: Đọc dashboard như người trực.** Với K4 và K5, trả lời chỉ bằng dashboard: cái gì hỏng, từ lúc nào, hết lúc nào. Không trả lời được thì sửa dashboard, chạy lại `check-dashboards.sh`, rồi mới chụp.

- [ ] **Step 4: Chụp ba ảnh** (dashboard trong K4, dashboard trong K5, một trace từ `trace-order.sh`) bằng trình duyệt headless trong Docker, khổ 1600×1000, với khoảng thời gian trong URL. Mở ảnh ra xem: có dữ liệu, đọc được chữ. Không chụp tự động được thì ghi vào "Cần người kiểm tra", không dùng ảnh khác thay.

- [ ] **Step 5: Commit.**

  ```bash
  git add docs/journal docs/images scripts/k5-slow-inventory.sh scripts/k6/results
  git commit -m "docs: the cost of telemetry, and K1 to K6 seen on the dashboards"
  ```

