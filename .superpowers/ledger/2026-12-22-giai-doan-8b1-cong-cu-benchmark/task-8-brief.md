### Task 8: CI và tài liệu

**Files:**
- Modify: `.github/workflows/ci.yml`, `README.md`, `docs/guides/development.md`, `docs/guides/troubleshooting.md`, `docs/journal/phase-8-kubernetes-and-benchmark.md`, `docs/superpowers/specs/2026-12-08-marketplace-microservices-design.md` (mục 9)
- Create: `docs/benchmarks/README.md` (khung, chưa có số)

- [ ] **Step 1: CI.**
  - Job `chart` chạy thêm `bash scripts/bench/tests/chart_test.sh`.
  - Job mới `bench-tools` chạy `python3 -m unittest discover -s scripts/bench/tests -v` và shellcheck (`koalaman/shellcheck:v0.12.0`) cho `scripts/bench/*.sh`.
  - Chạy `docker run --rm -v "$PWD:/repo" -w /repo rhysd/actionlint:1.7.12`. Kỳ vọng: sạch.
- [ ] **Step 2: README.** Thêm mục "Benchmark":
  - một lệnh;
  - hai kịch bản, hai lớp, profile `probe`/`full`;
  - kết quả nằm ở `docs/benchmarks/`;
  - đo cần máy rảnh và cây làm việc sạch;
  - con số chỉ đúng trên máy đã đo;
  - dashboard "Benchmark".
  Ghi rõ là chưa có số đo; số đo đến từ plan 8b-2. Đổi mọi chỗ còn trỏ tới `values-bench-example.yaml`.
- [ ] **Step 3: Hướng dẫn.**
  - `development.md`: checklist "thêm một endpoint vào benchmark" (tag `action`/`name` trong k6; nếu cần thì thêm truy vấn mới vào `benchctl.py` và `benchmark.json`).
  - `troubleshooting.md`:
    - `prepare.sh` treo ở `helm uninstall` thì xoá release bằng tay rồi xoá PVC;
    - k6 nhận `429` thì có VU dùng chung token, hoặc request thiếu token;
    - `judge` báo `no-data` thì kiểm tra `K6_OTEL_*` và cổng 4318;
    - pod `Pending` ở lớp 2 thì giảm `BENCH_CPU_REQUEST`.
- [ ] **Step 4: `docs/benchmarks/README.md`.** Khung từ `benchctl.py summary` khi chưa có report nào: một câu nói chưa có lần đo nào, và cách chạy.
- [ ] **Step 5: Journal và trạng thái.**
  - Journal giai đoạn 8 thêm mục "Mốc 8b-1: công cụ benchmark":
    - quyết định của plan này (mục "Đã kiểm chứng", cách đặt lại state, luật ứng viên chỗ nghẽn, lý do không vẽ CPU bằng biểu đồ);
    - kết quả Task 1, Step 5 và 6 (thời hạn token, metric CFS);
    - thời gian `prepare.sh` và thời gian một lần chạy probe trên runner (ghi rõ runner 4 CPU, không phải số sức chịu tải);
    - "Cần người kiểm tra": xem dashboard "Benchmark" bằng mắt trong một lần chạy.
  - Mục 9 của thiết kế tổng: 8b-1 xong, 8b-2 chưa.
- [ ] **Step 6: Kiểm tra cuối.**
  - `python3 -m unittest discover -s scripts/bench/tests -v` xanh.
  - `bash scripts/bench/tests/chart_test.sh` xanh.
  - `helm lint` hai chart xanh.
  - `bash scripts/check-chart-env.sh` xanh.
  - Trên k3d dựng từ đầu: `STACK=k3d bash scripts/smoke.sh` xanh; `STACK=k3d BENCH_CPU_REQUEST=100m BENCH_OUT=/tmp/bench-final bash scripts/bench/bench.sh s1 layer1 --profile probe` in `BENCH OK`.
  - `./mvnw -B verify` xanh, vì realm có đổi.
  - `bash scripts/smoke.sh` trên Compose xanh.
- [ ] **Step 7: Commit** `docs: phase 8b-1, the benchmark tools`.
