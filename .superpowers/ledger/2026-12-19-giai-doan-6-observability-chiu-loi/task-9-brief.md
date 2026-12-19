### Task 9: Tài liệu và đóng giai đoạn

**Files:**
- Create: `docs/adr/0008-traces-across-database-waits.md`
- Modify: `README.md`, `docs/guides/{architecture,development,troubleshooting}.md`, `CLAUDE.md`, `docs/superpowers/specs/2026-12-08-marketplace-microservices-design.md` (mục 9), `docs/journal/phase-6-observability-and-resilience.md`

- [ ] **Step 1: ADR-008.** Vì sao ngữ cảnh trace nằm trong database; vì sao một trace cho cả hành trình thay vì nhiều trace có liên kết; vì sao starter thay vì agent. Nêu cái giá: trace dài, trace thay đổi khi đọc lại message. ADR-003 chỉ thêm một dòng đính chính ở chỗ nói `tracingspancontext` chưa ghi gì.

- [ ] **Step 2: README.** Trạng thái 6/8. Mục mới "Quan sát hệ thống" với một lệnh bật, hai link dashboard, ba ảnh. Thêm cổng 3000, 3200, 9090, 4318; biến môi trường mới; `trace-order.sh`, `check-dashboards.sh`. Catalog hay Cart không phản hồi trả `503` (trước là `502` và `504`). Thêm dòng ở "Tiến hoá". Nâng cấp từ 5c **không** cần `down -v`.

- [ ] **Step 3: Hướng dẫn.**
  - `troubleshooting.md`: mục "Đơn bị kẹt" bắt đầu bằng trace của đơn, rồi mới tới SQL; mục breaker có bốn route.
  - `architecture.md`: một đoạn về trace ở "Ba cơ chế phải hiểu"; dòng "Service chết thì sao" của catalog và cart.
  - `development.md`: checklist service mới có khối `management` và neo `x-telemetry`; checklist thêm job có việc chờ trong database thì lưu `trace_context`.
  - `CLAUDE.md`, mục Bất biến, thêm: "**Việc chờ trong database mang theo trace của nó** (`TraceContexts`). Thiếu trace không bao giờ làm hỏng việc."

- [ ] **Step 4: Thiết kế tổng, mục 9.** Giai đoạn 6 ✅ kèm link (nếu Task 7 và 8 mới chỉ đo trên runner thì ghi "đã xây xong, chờ đo trên máy local", README giữ 5/8, và commit ở Step 6 không ghi "phase 6 complete"); bảng tiêu chí 6a, 6b, 6c; K5 bỏ "Dashboard theo thời gian thực" khỏi cột còn thiếu; nợ đã trả và nợ mới. Sửa dòng CI của 5c: xanh trên `main` tại `4c8603a` (chạy tay ngày 2026-12-19). Spec giai đoạn 6 đổi trạng thái.

- [ ] **Step 5: Kiểm tra lần cuối từ volume trống**, đúng theo lệnh vừa viết trong README.

  ```bash
  docker compose --profile observability down -v
  ./mvnw -B verify
  # lệnh bật trong README, rồi:
  bash scripts/seed-demo.sh && bash scripts/smoke.sh && bash scripts/trace-order.sh && bash scripts/check-dashboards.sh
  ```

  Expected: BUILD SUCCESS, `SMOKE OK`, `TRACE OK`, `DASHBOARDS OK`.

- [ ] **Step 6: Commit.**

  ```bash
  git add README.md CLAUDE.md docs
  git commit -m "docs: phase 6 complete: one trace per order, dashboards, and what they explained"
  ```

- [ ] **Step 7: Push, mở PR và chạy CI** sau khi người dùng đồng ý. Khi chạy bằng workflow `Execute plan` thì bỏ qua bước này. Trước khi merge, `gh workflow run CI --ref phase-6` phải xanh cả `test`, `compose-smoke`, `plan-runner`.

**Cần người kiểm tra:**
- Hai dashboard và một trace trong Grafana (`http://localhost:3000`): đọc có hiểu không.
- Giao diện web ở `http://localhost:8081` (nợ từ 4a tới 5c): trang sản phẩm, giỏ, đơn hàng với đếm ngược, shop của người bán, khung flash sale; và email ở `http://localhost:8025`.
