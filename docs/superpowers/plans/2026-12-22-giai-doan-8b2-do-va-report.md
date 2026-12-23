# Giai đoạn 8b-2 — Đo sức chịu tải trên máy local và viết report Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking. **Plan này chạy trên máy của người làm dự án, không chạy bằng workflow `Execute plan`.**

**Goal:** Đo S1 và S2 ở cả hai lớp, mỗi tổ hợp 3 lần, trên máy local (WSL2, 16 nhân, khoảng 15 GB RAM). Commit report và số thô. Trả lời hai câu hỏi của portfolio trong `docs/benchmarks/README.md`, và kết luận chỗ nghẽn có bằng chứng.

**Architecture:** Dùng nguyên công cụ của plan 8b-1 (`scripts/bench/bench.sh`, `benchctl.py`, dashboard "Benchmark"). Plan này không viết công cụ mới. Nó chốt các giá trị mà thiết kế để "chọn sau lần chạy dò", đo, rồi viết kết luận.

**Tech Stack:** như 8b-1.

**Spec:** `docs/superpowers/specs/2026-12-22-giai-doan-8-monitor-va-benchmark-design.md`: mục 8, 9, 10 (tiêu chí 5–8), 11, 12. Bắt đầu khi plan `2026-12-22-giai-doan-8b1-cong-cu-benchmark.md` đã merge vào `main`.

## Global Constraints

- Mọi Global Constraints của plan 8b-1 vẫn áp dụng, trừ hai dòng về runner. Ở đây `BENCH_CPU_REQUEST` không đặt, và `BENCH_OUT` để mặc định (`docs/benchmarks/`).
- **Chỉ đo khi máy rảnh.** Đóng IDE nặng, trình duyệt có nhiều tab và các container khác (`docker ps` chỉ còn k3d). Ghi lại những gì còn chạy.
- **Giá trị đã chốt thì không đổi** (mục 8.4). Bước nhảy VU, độ dài bậc, CPU `requests`/`limits` và mức S2 được chốt ở Task 1 và commit trước lần đo đầu tiên. Đổi một giá trị sau đó thì phải đo lại mọi lần chạy đã dùng giá trị cũ.
- **Không sửa code để con số đẹp hơn** (phi mục tiêu ở mục 2). Gặp lỗi chặn phép đo (ví dụ một service crash) thì ghi vào journal. Lỗi nhỏ thì sửa, ghi rõ "sửa trước khi đo" kèm commit, rồi đo lại từ đầu.
- **Lần chạy có kiểm tra độ đúng thất bại thì không có con số sức chịu tải.** Giữ report của nó, đo thêm một lần thay thế, và ghi cả hai vào journal.
- Kết luận chỗ nghẽn do người viết journal đưa ra, kèm bằng chứng: trace, ảnh dashboard, số trong report. Không có bằng chứng thì ghi "chưa xác định được".

## Review Focus

- **Đo S2 khi các chỗ chặn của Task 0 chưa được xử lý** (suất bị mất, hết kết nối, `cart` OOM). Kỳ vọng: không chạy Task 1 trở đi khi Task 0 chưa xong; mọi lần đo bắt đầu từ commit có cả ba sửa đổi. Kiểm tra ở Task 0, Step 5.
- **Máy nhiễu giữa ba lần chạy** (load trước khi chạy ≥ 3 dù đã chờ đủ 300 s). Kỳ vọng: lần chạy đó được đánh dấu trong report, và nếu trung vị dựa vào nó thì đo thêm một lần. Kiểm tra ở Task 2, Step 3.
- **S2 lớp 2 không làm HPA scale ở mức lớn nhất của profile.** Kỳ vọng: thêm mức vào `profiles.json` (Task 1, Step 4) rồi đo lại cả S2 ở hai lớp, không coi tiêu chí 7 là đạt. Kiểm tra ở Task 3, Step 3.
- **k6 là chỗ nghẽn** (`stopReason = "load-generator"`). Kỳ vọng: con số của lần đó ghi là "giới hạn của máy bắn tải", không phải sức chịu tải của hệ thống. Kiểm tra ở Task 2, Step 3.

---

### Task 0: Gỡ ba chỗ chặn mà lần chạy thử của 8b-1 tìm ra

Lần chạy thử của 8b-1 trên runner (PR #14, mục "Finding để lại"; journal giai đoạn 8, mục "Mốc 8b-1") phát hiện ba chỗ làm phép đo thật hỏng ngay từ đầu. Task này xử lý chúng **trước** mọi lần chạy dò. Trong cả task, vẫn giữ quy tắc của Global Constraints: chỉ sửa khi lỗi nhỏ, và ghi "sửa trước khi đo" kèm commit.

**Files:**
- Modify: `scripts/bench/bench.sh`, `deploy/helm/marketplace/values.yaml` (RAM `cart`), `deploy/helm/marketplace/templates/postgres.yaml` hoặc values của PostgreSQL (`max_connections`), `docs/journal/phase-8-kubernetes-and-benchmark.md`
- Có thể: code của inventory-service và order-service, nếu bước 2 chỉ ra lỗi; nếu vậy thì có test mới đi kèm.

Trước Step 1: cài công cụ và dựng cluster như Task 1, Step 1.

- [ ] **Step 1: Chờ máy rảnh sau khi chuẩn bị.** Trong `bench.sh`, đổi thứ tự: chạy `prepare.sh` trước, rồi tới `wait_idle`, rồi mới chạy k6. Lý do: `prepare.sh` dựng lại cả release, nên load ngay sau đó vẫn 10–12 (số đo trên runner). Ghi load trước khi prepare, và load ngay trước k6 (dùng trong report). Khi load vẫn ≥ `BENCH_LOAD_MAX` sau 300 s thì `meta.json` có `"loadWaitTimedOut": true`.
  - Kiểm tra: chạy `STACK=k3d BENCH_OUT=/tmp/bench-t0 bash scripts/bench/bench.sh s1 layer1 --profile probe`. Kỳ vọng: in `BENCH OK`, và trong log, dòng "Load average before k6" đứng sau `PREPARE OK`.
  - Unittest của `benchctl.py` vẫn xanh. Nếu `meta.json` đổi khoá thì cập nhật fixture.
- [ ] **Step 2: Điều tra việc S2 mất suất khi cụm vừa dựng.** Triệu chứng: đợt 1 nhận nhiều `503` ở "Mua ngay", PAID thấp hơn quota (5/10 và 9/10), sale `ENDED`.
  1. Tái hiện: cài lại release (`prepare.sh layer2 40 /tmp/bench-t0`), rồi chạy ngay `bench.sh s2 layer2 --profile probe`, không làm nóng máy.
  2. Ngay sau đợt 1, tìm lời giải thích trong số liệu sau. Đối chiếu với giới hạn "Suất bị rơi" trong `docs/adr/0006-redis-as-the-flash-sale-gate.md`: suất `CLAIMED` mà không có đơn thì kẹt tới `FLASH_SALE_CLAIM_LEASE` (30 s), job trả mỗi 5 s, trong khi đợt probe chỉ dài 45 s.
     - Trong database inventory: trạng thái các lần giành của sale (`CLAIMED`/`USED`/đã trả) và `remaining`.
     - Log của order-service quanh các `503` (`CircuitBreaker 'inventory' is OPEN`, timeout).
     - Lời trả suất của Order khi "Mua ngay" thất bại.
     - Trace của một lần `503`.
  3. Kết luận, ghi vào journal kèm bằng chứng. Có ba khả năng:
     - **(a) Giới hạn đã biết:** suất trả về quá muộn so với độ dài đợt. Khi đó đặt `saleSeconds` của S2 dài hơn `claim-lease + 10 s`, và ghi điều kiện này vào `profiles.json` (comment) và vào report. Không đổi lease.
     - **(b) Lỗi:** suất mất vĩnh viễn, không quay về sau lease. Sửa theo `docs/guides/development.md`, có test tái hiện lỗi trước (tên theo `hànhĐộng_kếtQuả`). Thêm một đính chính vào ADR-0006, không viết lại. Commit `fix(inventory): …` hoặc `fix(order): …`.
     - **(c) Không tái hiện được** sau 3 lần chạy trên cụm vừa dựng: ghi như vậy, giữ S2 như cũ, và để kiểm tra độ đúng của từng lần đo quyết định.
  - Kiểm tra: `bench.sh s2 layer2 --profile probe` trên cụm vừa dựng in `BENCH OK` 2 lần liên tiếp (trường hợp a, b), hoặc journal ghi rõ trường hợp c.
- [ ] **Step 3: Đủ kết nối PostgreSQL ở lớp 2.**
  - Tính số kết nối lớn nhất: với mỗi service có database, kích thước pool Hikari (mặc định 10 nếu không cấu hình) nhân `maxReplicas` của nó ở lớp 2 (1 nếu không có HPA). Cộng thêm Keycloak và 10 cho quản trị.
  - Đặt `max_connections` của PostgreSQL (tham số `-c max_connections=<n>` trong chart, thành một giá trị của values) lớn hơn tổng đó, làm tròn lên bội số của 50. Ghi phép tính vào comment của values và vào journal. Không giảm pool của service, vì như vậy là đổi hệ thống được đo.
  - Kiểm tra trên k3d, ở lớp 2 với HPA của inventory ép lên 3 replica (`kubectl scale` không áp được khi HPA bật, nên tạm `--set apps.inventory.hpa.minReplicas=3`):
    - `sql postgres "SHOW max_connections"` trả giá trị mới;
    - `sql postgres "SELECT count(*) FROM pg_stat_activity"` nhỏ hơn giá trị đó;
    - log PostgreSQL không có `too many clients`.
- [ ] **Step 4: RAM của `cart`.**
  - Chạy `bench.sh s1 layer1 --profile probe`, rồi lấy RAM lớn nhất của pod `cart`: `max_over_time(container_memory_working_set_bytes{namespace="marketplace",container="cart"}[30m])`.
  - Nâng `apps.cart.resources.memory` tới bội số 64Mi nhỏ nhất mà vẫn lớn hơn mức đo × 1,25, và không dưới 448Mi. Comment trong `values.yaml` ghi lý do, giống order và inventory: lệch Compose (320m), OOMKilled trên k3d khi bật telemetry.
  - Kiểm tra: chạy lại probe S1 lớp 1. Kỳ vọng: `kube_pod_container_status_restarts_total{container="cart"}` không tăng; report không có OOM. Thêm `cart` vào danh sách điểm lệch Compose trong phần "Điều kiện" của report (`benchctl.py`, nếu danh sách đó là hằng; kèm sửa fixture và test).
- [ ] **Step 5: Kiểm tra lại toàn bộ.**
  - `python3 -m unittest discover -s scripts/bench/tests -v` xanh.
  - `bash scripts/bench/tests/chart_test.sh` xanh.
  - `helm lint deploy/helm/marketplace` sạch.
  - `bash scripts/check-chart-env.sh` xanh.
  - Nếu Step 2 sửa code Java: `./mvnw -B -pl <module> -am test` xanh, và K2 (`scripts/k2-flash-sale.sh redis` trên Compose) in `K2 OK`. Ngay cả khi Step 2 không sửa gì, vẫn chạy K2 một lần: đó là mục "Cần người kiểm tra" của 8b-1 sau khi `ensure_buyers` chuyển vào `lib.sh`.
- [ ] **Step 6: Commit.** Mỗi việc một commit:
  - `fix(bench): wait for an idle machine after prepare, not before`;
  - `fix(k8s): enough PostgreSQL connections for layer 2`;
  - `fix(k8s): memory for cart under telemetry`;
  - và commit của Step 2 nếu có.
  Journal ghi cả ba dưới tiêu đề "Sửa trước khi đo".

### Task 1: Dựng k3d trên máy local, chạy dò và chốt giá trị

**Files:**
- Modify: `scripts/bench/profiles.json` (`full`), `deploy/helm/marketplace/values-bench-layer1.yaml`, `deploy/helm/marketplace/values-bench-layer2.yaml`, `docs/journal/phase-8-kubernetes-and-benchmark.md`

- [ ] **Step 1: Cài công cụ và dựng cluster** (nếu Task 0 chưa làm).
  1. Cài k3d, kubectl, helm vào `~/.local/bin`, cùng phiên bản README ghi.
  2. `docker compose --profile observability --profile chaos stop`.
  3. `scripts/k3d-up.sh`, rồi `STACK=k3d bash scripts/smoke.sh`. Kỳ vọng: `SMOKE OK`.
  Tiện thể kiểm tra hai mục "Cần người kiểm tra" còn lại từ 8a: giao diện web trên k3d, và dashboard "Hệ thống" xem bằng mắt. Ghi kết quả vào journal.
- [ ] **Step 2: Chạy dò S1 để chọn bước nhảy.** Thêm tạm một profile `scout` vào `profiles.json`: `startVus 50`, `stepVus 100`, `steps 15`, `holdSeconds 60`. Chạy lần lượt `bench.sh s1 layer1 --profile scout` rồi `bench.sh s1 layer2 --profile scout`, với `BENCH_OUT=/tmp/bench-scout`. Ghi lại:
  - bậc vỡ đầu tiên và ngưỡng vỡ;
  - CPU tổng của node lúc đó;
  - CPU của k6;
  - service nào có CPU sát limit.
- [ ] **Step 3: Chốt S1 `full` và CPU limit.**
  - `stepVus` sao cho bậc vỡ của lần dò rơi vào khoảng bậc 8–15 của `full`; `startVus = stepVus`; `holdSeconds 120`.
  - Nếu ở lần dò có hơn 3 app chạm 1000m trước khi bất kỳ SLO nào vỡ, cân nhắc giữ 1000m. Nếu tổng CPU `requests` ở lớp 2 (tính cả `maxReplicas`) vượt 14 nhân, hạ `requests` xuống. Mọi lựa chọn và lý do ghi vào journal.
  - Xoá profile `scout`.
- [ ] **Step 4: Chạy dò S2 lớp 2 để chọn mức phóng to.** `bench.sh s2 layer2 --profile full` với `BENCH_OUT=/tmp/bench-scout`. Kiểm tra trên dashboard "Benchmark" và trong report xem HPA lên quá 1 replica ở đợt nào.
  - Không đợt nào làm HPA scale: lần lượt tăng `waves` (thêm đợt lớn hơn, tối đa bằng số người mua mà `prepare.sh` tạo được trong 10 phút), rồi `saleSeconds`, rồi giảm `retryEverySeconds` xuống 0,5. Mỗi lần chỉ đổi một thứ, chạy lại tới khi HPA scale.
  - Mức nhỏ nhất làm HPA scale ghi vào journal. Đó là nội dung "mức phóng to nhỏ nhất đã làm HPA scale" của mục 8.2.
- [ ] **Step 4b: Nền S1 trong lúc S2 chạy** (mục 8.2, "người làm quyết định sau khi chạy thử"). Công cụ của 8b-1 không chạy nền S1. Mặc định là không chạy. Ghi quyết định vào journal. Nếu muốn có nền S1, đó là việc của một plan khác, không làm trong plan này.
- [ ] **Step 5: Quyết định service bật HPA ở lớp 2** (mục 11). Lấy ứng viên chỗ nghẽn của lần dò S1 lớp 1 (report trong `/tmp/bench-scout`). Mỗi ứng viên là app (không phải hạ tầng) thì bật HPA 1–3 replica, CPU 70% trong `values-bench-layer2.yaml`. Ghi rằng consumer Kafka không nhanh thêm khi có hơn 3 replica (3 partition).
- [ ] **Step 6: Commit** `perf(bench): fix the step size, CPU limits and S2 level after the scouting runs`. Từ commit này trở đi, cây làm việc phải sạch khi đo.

### Task 2: Đo lớp 1

**Files:**
- Create: `docs/benchmarks/raw/<ngày>-s1-layer1-run{1,2,3}.json`, `docs/benchmarks/<ngày>-s1-layer1.md`, cùng bốn file tương ứng cho `s2-layer1`.

- [ ] **Step 1: S1 lớp 1.** `STACK=k3d bash scripts/bench/bench.sh s1 layer1 --runs 3`. Kỳ vọng: `BENCH OK`. Trong lúc bậc gần vỡ đang chạy, chụp dashboard "Hệ thống" và "Benchmark" (Grafana kiosk, 15 phút gần nhất), lưu `docs/images/phase-8-s1-system.png` và `docs/images/phase-8-s1-benchmark.png`.
- [ ] **Step 2: S2 lớp 1.** `STACK=k3d bash scripts/bench/bench.sh s2 layer1 --runs 3`. Kỳ vọng: `BENCH OK`. HPA tắt ở lớp này, nên report không có HPA scale. Đây là điểm so sánh cho lớp 2.
- [ ] **Step 3: Rà report.** Với mỗi report, kiểm tra:
  - load trước mỗi lần chạy dưới 3;
  - không lần nào có `stopReason = "load-generator"`;
  - ba lần chạy chênh nhau không quá một bậc.
  Không đạt thì đo thêm một lần cho tổ hợp đó (`--runs 1`). Report gộp lại sẽ có 4 lần, trung vị tính trên 4; ghi lý do vào journal.
- [ ] **Step 4: Commit** `perf(bench): layer 1 runs of S1 and S2`.

### Task 3: Đo lớp 2

**Files:**
- Create: số thô và report của `s1-layer2`, `s2-layer2`; `docs/images/phase-8-s2-hpa.png`

- [ ] **Step 1: S1 lớp 2.** `STACK=k3d bash scripts/bench/bench.sh s1 layer2 --runs 3`. Kỳ vọng: `BENCH OK`.
- [ ] **Step 2: S2 lớp 2.** `STACK=k3d bash scripts/bench/bench.sh s2 layer2 --runs 3`. Kỳ vọng: `BENCH OK`. Chụp dashboard "Hệ thống" lúc panel HPA cho thấy `inventory` lên quá 1 replica, lưu `docs/images/phase-8-s2-hpa.png`.
- [ ] **Step 3: Rà report như Task 2, Step 3.** Thêm một điều kiện: cả ba lần S2 lớp 2 đều có HPA lên quá 1 replica (tiêu chí 7). Không đạt thì quay lại Task 1, Step 4.
- [ ] **Step 4: Commit** `perf(bench): layer 2 runs of S1 and S2`.

### Task 4: Kết luận chỗ nghẽn, report tổng hợp và tài liệu

**Files:**
- Modify: `docs/benchmarks/README.md`, `docs/journal/phase-8-kubernetes-and-benchmark.md`, `README.md`, `docs/guides/development.md` (nếu cách chạy đổi), `docs/superpowers/specs/2026-12-08-marketplace-microservices-design.md` (mục 7 và 9), `docs/superpowers/specs/2026-12-22-giai-doan-8-monitor-va-benchmark-design.md` (trạng thái)

- [ ] **Step 1: Tìm bằng chứng cho từng ứng viên chỗ nghẽn** mà report lớp 1 đề xuất ở bậc vỡ đầu tiên.
  - Mở trace của một checkout chậm ở bậc đó (Tempo, `trace-order.sh`) để xem thời gian dồn vào đâu.
  - Đối chiếu CPU, HikariCP và lag trong report.
  - Xem lớp 2 có xác nhận không: scale ứng viên đó thì bậc vỡ có lùi ra xa hơn không.
  Mỗi kết luận viết trong journal, kèm đường dẫn tới report, số liệu và trace id. Không đủ bằng chứng thì ghi "chưa xác định được" và nói còn thiếu gì.
- [ ] **Step 2: Sinh `docs/benchmarks/README.md`.** Chạy `python3 scripts/bench/benchctl.py summary --dir docs/benchmarks --out docs/benchmarks/README.md`, rồi viết thêm đoạn kết luận ở đầu trang. Đoạn này phải có hai câu trả lời, mỗi câu kèm điều kiện (máy, commit, tỉ lệ hành vi, ngưỡng SLO):
  - "Hệ thống chịu được N người dùng đồng thời (R request/s) khi mỗi service một replica, và N′ khi bật HPA cho …";
  - "service nào nghẽn trước".
  Thêm giới hạn của mục 12 và giới hạn 3 partition.
- [ ] **Step 3: README của repo.** Mục "Benchmark" thay câu "chưa có số đo" bằng ba thứ: hai câu trả lời, liên kết tới `docs/benchmarks/README.md`, và ảnh `phase-8-s1-system.png` cùng `phase-8-s2-hpa.png`.
- [ ] **Step 4: Journal, thiết kế tổng, thiết kế giai đoạn 8.**
  - Journal: mục "Mốc 8b-2: số đo" gồm các giá trị đã chốt và lý do, bảng trung vị, kết luận chỗ nghẽn, các lần đo lại và lý do, và "Giới hạn đã biết".
  - Thiết kế tổng: mục 7 ghi tiêu chí "HPA scale Inventory khi chạy flash sale" đã đạt, trỏ tới report; mục 9 ghi 8b xong.
  - Thiết kế giai đoạn 8: thêm dòng trạng thái "8b đã triển khai".
- [ ] **Step 5: Kiểm tra cuối.**
  - `python3 -m unittest discover -s scripts/bench/tests -v` xanh.
  - Mọi report trong `docs/benchmarks/` sinh lại được từ số thô bằng `benchctl.py report`, không đổi nội dung: chạy lại cho từng report, rồi `git diff --exit-code docs/benchmarks`.
  - `grep -rl 'eyJ' docs/benchmarks` không trả về gì.
- [ ] **Step 6: Commit** `docs: phase 8b, capacity of the system and where it breaks`.
