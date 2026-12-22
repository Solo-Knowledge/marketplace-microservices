### Task 4: `benchctl.py`: chấm bậc, lấy số liệu, sinh report

**Files:**
- Create: `scripts/bench/benchctl.py`, `scripts/bench/tests/test_benchctl.py`, `scripts/bench/tests/fixtures/` (phản hồi Prometheus giả, `summary.json` giả, số thô giả)

**Interfaces:**
- Consumes: `profiles.json` (Task 3); định dạng `summary.json` của k6 (Task 3, Step 2; chép một bản thật làm fixture).
- Produces, gọi được từ dòng lệnh:
  - `benchctl.py judge --prom URL --run-id ID --scenario s1 --profile P --start EPOCH --step N`.
    - In một dòng JSON `{"step":N,"vus":…,"verdict":"pass|fail|no-data","failed":["checkout_non5xx",…],"values":{…}}`.
    - Mã thoát: 0 khi đạt hoặc không có dữ liệu; 3 khi vỡ.
    - Chấm năm ngưỡng của Global Constraints trên cửa sổ giữ của bậc. Một SLO không có mẫu nào thì là `null`, không tính là vỡ. Cả năm đều `null` thì kết quả là `no-data`.
  - `benchctl.py collect --prom URL --meta META.json --summary SUMMARY.json --samples SAMPLES.jsonl --out RAW.json`.
    - Hỏi Prometheus (`query`, `query_range` bước 15 s) cho từng bậc.
    - Ghi số thô theo khuôn `{"meta":{…},"steps":[…],"services":{"<svc>":{"steps":[…]}},"series":{…},"k6":{…},"correctness":{…}}`.
  - `benchctl.py report RAW.json... --out REPORT.md`: sinh report của một kịch bản, một lớp, gộp nhiều lần chạy.
  - `benchctl.py summary --dir docs/benchmarks --out docs/benchmarks/README.md`.
  - Hàm thuần, unittest gọi trực tiếp, không mạng:
    - `step_windows(profile: dict, start: float) -> list[Window]`
    - `verdict(values: dict) -> tuple[str, list[str]]`
    - `capacity(steps: list) -> dict | None`
    - `bottleneck_candidates(services: dict, step: int) -> list[dict]`
    - `median_runs(raws: list) -> dict`
    - `render_report(raws: list) -> str`
    - `render_summary(reports: list) -> str`
  - Mọi lời gọi Prometheus đi qua một hàm `prom_query(url, expr, at)` / `prom_range(url, expr, start, end, step)`. Test thay hàm này bằng fixture.

**Các quyết định mà test khoá lại** (mục 9.2 và 11, chọn ở đây):
- **Sức chịu tải của một lần chạy** là bậc cuối cùng có `verdict == "pass"` mà mọi bậc trước nó cũng pass. Trả về `{"step","vus","rps_total","rps":{action:…}}`. Bậc 1 đã vỡ thì trả `None`, và report ghi "dưới mức bắt đầu".
- **Bậc dở dang** (cửa sổ giữ chưa chạy hết vì k6 bị dừng) không được chấm.
- **Ứng viên chỗ nghẽn** ở một bậc: mọi service thoả ít nhất một luật dưới đây, xếp theo thứ tự luật rồi theo mức vượt:
  1. CPU trung bình ≥ 90% `limits.cpu`;
  2. tỉ lệ throttle ≥ 25% (chỉ khi có metric CFS);
  3. HikariCP pending trung bình > 1;
  4. consumer lag cuối bậc > 100 và lớn hơn đầu bậc;
  5. với hạ tầng (không có limit): CPU trung bình ≥ 1,0 nhân và tăng ≥ 50% so với bậc trước.
  Không service nào thoả thì kết quả là "chưa xác định được".
- **Trung vị** tính trên ba lần chạy cho `vus`, `rps_total` và p95 từng hành động ở bậc sức chịu tải. Số lần chạy chẵn thì lấy trung bình hai giá trị giữa.
- **Biểu đồ** dùng `mermaid` `xychart-beta`:
  - VU theo bậc;
  - RPS theo bậc;
  - p95 checkout theo bậc, kèm một đường hằng 250.
  CPU từng service theo bậc là **bảng**, không vẽ biểu đồ, vì `xychart` không có chú thích cho nhiều đường. Report ghi lý do này một lần.
- Report theo đúng thứ tự 7 phần của mục 9.2. Phần "Điều kiện" gồm: commit, ngày, `nproc`, RAM, load trước/trong/sau, k3d và k3s, replica, `requests`/`limits` từng service, RAM thật của namespace `monitoring`, CPU/RAM của k6, tỉ lệ hành vi, ngưỡng SLO, `state.json`, và mọi điểm lệch Compose (order/inventory 512Mi, `TRACING_SAMPLING` 0.1).
- Report của S2 thay phần "Theo bậc" bằng "Theo đợt sale": người mua, request/s, p95 người thắng/thua, `desired`/`current` replica của HPA, và mốc thời gian HPA lần đầu lên quá 1. Report ghi S2 khác K2 ở những điểm nào: số người mua theo đợt, quota, nhiều đợt nối nhau, mọi người thắng đều trả tiền, người thua thử lại mỗi giây suốt đợt.

- [ ] **Step 1: Viết test.** Các test trong `test_benchctl.py`, tên theo `hànhĐộng_kếtQuả`:
  - `verdict_allPassing_passes`;
  - `verdict_checkout5xxAt99_4_fails` (ngưỡng 99,5%);
  - `verdict_browseUnder250At94_fails`;
  - `verdict_noCheckouts_isNullNotFail`;
  - `verdict_allNull_isNoData`;
  - `capacity_breaksAtStep4_returnsStep3`;
  - `capacity_breaksAtStep1_returnsNone`;
  - `capacity_skipsUnfinishedLastStep`;
  - `stepWindows_probeProfile_matchesDurations` (warmup 60 s + ramp 15 + giữ 60 cho từng bậc);
  - `bottleneck_cpuAt95PercentOfLimit_isFirst`;
  - `bottleneck_nothingHot_isUndetermined`;
  - `medianRuns_threeRuns_takesMiddle`;
  - `medianRuns_twoRuns_averagesMiddle`;
  - `renderReport_hasSevenSectionsInOrder` (dò tiêu đề `## 1.` … `## 7.`);
  - `renderReport_containsXychartWithSloLine`;
  - `renderReport_failedCorrectness_hasNoCapacityNumber` (phản mục tiêu ở mục 2);
  - `judge_waitsUntilStepEndPlus15s` (hàm `judge_at(window) == window.end + 15`);
  - `renderSummary_answersBothQuestions` (có "bao nhiêu user" và "service nào" kèm điều kiện).
- [ ] **Step 2: Chạy test.** `python3 -m unittest discover -s scripts/bench/tests -v`. Kỳ vọng: thất bại, vì chưa có `benchctl`.
- [ ] **Step 3: Viết `benchctl.py`.** Chỉ dùng thư viện chuẩn (`argparse`, `json`, `urllib`, `statistics`). Truy vấn PromQL của từng chỉ số để thành hằng có tên ở đầu file, tái dùng đúng biểu thức của `system.json`. `$service` thay bằng tên service cụ thể; `$__rate_interval` thay bằng `[<giây của cửa sổ>s]`.
- [ ] **Step 4: Chạy test.** Lệnh như Step 2. Kỳ vọng: mọi test đạt.
- [ ] **Step 5: Commit** `feat(bench): judge steps, collect from Prometheus and render the report`.

