### Task 8: CI và tài liệu

**Files:**
- Modify: `.github/workflows/ci.yml`, `README.md`, `docs/guides/development.md`, `docs/guides/troubleshooting.md`, `docs/guides/architecture.md`, `docs/journal/phase-8-kubernetes-and-benchmark.md`, `docs/superpowers/specs/2026-12-08-marketplace-microservices-design.md` (mục 9), `docs/superpowers/specs/2026-12-22-giai-doan-8a-kubernetes-design.md` (trạng thái)

- [ ] **Step 1: Thêm job `chart` vào CI.** Job chạy `helm lint deploy/helm/marketplace deploy/helm/monitor` và `bash scripts/check-chart-env.sh`, không cần k3d. Thêm `deploy/**` vào bộ lọc `paths` nếu workflow có. Chạy `docker run --rm -v "$PWD:/repo" -w /repo rhysd/actionlint:1.7.12`. Kỳ vọng: sạch.
- [ ] **Step 2: README.**
  - Mục mới "Chạy trên Kubernetes (k3d)": cài công cụ (ghi phiên bản đã dùng ở Task 1), `docker compose stop`, `scripts/k3d-up.sh`, các địa chỉ, `STACK=k3d` cho các script được hỗ trợ (liệt kê), `scripts/k3d-down.sh`. Kèm ảnh `phase-8-system.png`.
  - Mục "Quan sát hệ thống" thêm dashboard "Hệ thống".
- [ ] **Step 3: Hướng dẫn.**
  - `development.md`: checklist "thêm biến môi trường hoặc service mới" ghi phải sửa cả `compose.yaml` và `values.yaml` (CI kiểm tra), thêm cổng thì sửa cả `k3d-up.sh`.
  - `troubleshooting.md`: cổng bị chiếm do Compose đang chạy; `postgres/init` lỗi ở lần đầu thì xoá PVC `data-postgres-0` rồi chạy lại; pod `Pending` do thiếu RAM; HPA báo `<unknown>`.
  - `architecture.md`: một đoạn về hai namespace và đường đi của telemetry.
- [ ] **Step 4: Journal và trạng thái.**
  - Journal: những gì 8a làm; số đo của Task 7; tên metric thật và cách gắn tên pod (Task 4, Step 4); kết quả K4 (c); mục "Giới hạn đã biết" (mục 6 của thiết kế 8a); mục "Cần người kiểm tra" (dashboard "Hệ thống" xem bằng mắt, giao diện web trên k3d).
  - Mục 9 của thiết kế tổng: giai đoạn 8 → 🟨, 8a đã xây xong.
  - Thiết kế 8a: trạng thái "đã triển khai".
- [ ] **Step 5: Kiểm tra cuối.** `./mvnw -B verify` xanh, vì chưa đổi code Java nhưng cần xác nhận. `bash scripts/smoke.sh` trên Compose xanh. Trên k3d, sau `k3d-up.sh` từ đầu: `smoke.sh`, `check-dashboards.sh`, `check-monitor-k3d.sh` đều xanh.
- [ ] **Step 6: Commit** `docs: phase 8a, the system on k3d with a realtime dashboard`.
