### Task 6: `bench.sh`, một lệnh cho một lần đo

**Files:**
- Create: `scripts/bench/bench.sh`

**Interfaces:**
- Consumes: `prepare.sh` (Task 2), hai script k6 (Task 3, 5), `benchctl.py` (Task 4), `profiles.json`.
- Produces: `scripts/bench/bench.sh <s1|s2> <layer1|layer2> [--profile probe|full] [--runs N]`. Mặc định là profile `full` và 1 lần chạy. Mỗi lần chạy làm 9 bước:
  1. **Kiểm tra trước khi chạy.** `STACK=k3d`. Profile `full` thì cây làm việc phải sạch. `run_id = <YYYYMMDD-HHMMSS>-<s>-<layer>-run<k>`; `k` là số lần chạy đã có trong ngày cộng 1, đếm từ `BENCH_OUT/raw`.
  2. **Chờ máy rảnh**, theo Global Constraints.
  3. **Chuẩn bị.** Gọi `prepare.sh <layer> <số VU tối đa của profile, hoặc tổng người mua lớn nhất của S2> <workdir>`.
  4. **Bắt đầu lấy mẫu nền mỗi 5 s** vào `samples.jsonl`: `/proc/loadavg`, `docker stats --no-stream` của container k6 (CPU tính bằng nhân, RAM theo MiB), `kubectl top pods -n monitoring` (RAM của monitor).
  5. **Chạy k6 trong một container có tên** (`bench-k6-<run_id>`), với các cờ như Task 3, Step 2, và `--summary-export`.
  6. **Chấm từng bậc trong lúc k6 chạy** (chỉ S1; S2 chạy hết mọi đợt). Ở mỗi `window.end + 15 s`, gọi `benchctl.py judge`. Gặp một trong hai trường hợp sau thì gửi `docker kill --signal=SIGINT bench-k6-<run_id>`, rồi ghi lý do dừng vào `meta.json`:
     - `judge` thoát 3;
     - CPU trung bình của k6 trong bậc vượt 2 nhân (khi đó `stopReason = "load-generator"`).
  7. **Kiểm tra độ đúng**, sau khi chờ tối đa 60 s cho tới khi không còn đơn `PAYING`. Ghi kết quả vào `correctness.json`, mỗi kiểm tra `{name, ok, detail}`:
     - mọi sản phẩm có `available + reserved + committed == tồn kho ban đầu` và `available >= 0`;
     - mọi dòng `checkouts` có đúng một đơn;
     - số dòng `checkouts` nằm giữa `checkouts_ok` và `checkouts_attempted` của k6;
     - số debit `SUCCEEDED` bằng số đơn `PAID`, và tổng tiền của chúng bằng nhau;
     - với S2, thêm ba kiểm tra theo từng sale như Task 5, Step 2.
  8. **Lấy số liệu.** `benchctl.py collect` ghi `BENCH_OUT/raw/<date>-<s>-<layer>-run<k>.json`.
     - `meta.json` gồm: `run_id`, commit, `imageTag`, profile, layer, `nproc`, `free -m`, load trước/sau, phiên bản k3d, k3s, k6, `helm get values marketplace -o json`, `kubectl get deploy,hpa -n marketplace -o json` gọn lại thành replica và resources, `state.json`, `stopReason`.
     - Token không bao giờ được ghi vào số thô.
  9. **Sinh report.** Sau lần chạy cuối, `benchctl.py report` gộp mọi file số thô cùng ngày, kịch bản và lớp vào `BENCH_OUT/<date>-<s>-<layer>.md`. In `BENCH OK: <report>`, hoặc `BENCH FAILED: <lý do>` (thoát 1) khi một kiểm tra độ đúng thất bại. Report vẫn được sinh và ghi rõ là thất bại.
  - Ngắt giữa chừng (`trap` cho `INT`/`TERM`/`EXIT`): dừng container k6, dừng việc lấy mẫu, giữ những gì đã có, không xoá `BENCH_OUT`.

- [ ] **Step 1: Viết `bench.sh`.** Theo khuôn của các script hiện có: `set -euo pipefail`, `source scripts/lib.sh`, `FAIL_PREFIX="BENCH FAILED"`.
- [ ] **Step 2: Kiểm tra lối thoát sớm.** `STACK=compose bash scripts/bench/bench.sh s1 layer1` phải thoát mã 2 với thông báo chỉ chạy trên k3d. Thêm một thay đổi giả vào `README.md`, rồi chạy `STACK=k3d bash scripts/bench/bench.sh s1 layer1 --profile full`: kỳ vọng thoát mã 2, thông báo "cây làm việc chưa sạch". Sau đó `git checkout README.md`.
- [ ] **Step 3: Chạy S1 trọn vẹn bằng profile probe.** `STACK=k3d BENCH_CPU_REQUEST=100m BENCH_OUT=/tmp/bench-out bash scripts/bench/bench.sh s1 layer1 --profile probe`. Kỳ vọng:
  - in `BENCH OK`;
  - report trong `/tmp/bench-out` có đủ 7 phần, có ít nhất một khối `xychart-beta`, có bảng CPU từng service;
  - trong số thô không có chuỗi nào khớp `eyJ` (dấu hiệu của JWT).
- [ ] **Step 4: Ngắt giữa chừng.** Chạy lại lệnh ở Step 3 với `timeout -s INT 150` (rơi vào khoảng bậc 1). Kỳ vọng:
  - không còn container `bench-k6-*` (`docker ps`);
  - số thô có `stopReason = "interrupted"`;
  - report ghi bậc dở dang là "dở dang" và không chấm nó;
  - các kiểm tra độ đúng đều `ok`.
- [ ] **Step 5: Chạy hai lần.** Chạy lại lệnh ở Step 3 với `--runs 2`. Kỳ vọng: hai file số thô mới mang số `run<k>` tiếp theo số lớn nhất đã có trong ngày, không ghi đè file cũ; report có một hàng cho mỗi lần chạy và một hàng trung vị.
- [ ] **Step 6: Chạy S2 bằng profile probe.** `STACK=k3d BENCH_CPU_REQUEST=100m BENCH_OUT=/tmp/bench-out bash scripts/bench/bench.sh s2 layer2 --profile probe`. Kỳ vọng: `BENCH OK`; report có phần "Theo đợt sale" và cột HPA.
- [ ] **Step 7: Commit** `feat(bench): one command for a measured run`.

