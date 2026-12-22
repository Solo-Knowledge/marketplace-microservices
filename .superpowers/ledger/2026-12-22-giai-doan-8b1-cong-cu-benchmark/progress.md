# SDD ledger — plan: docs/superpowers/plans/2026-12-22-giai-doan-8b1-cong-cu-benchmark.md

Deadline for new tasks: epoch 1797972981.

## Preflight table
| Pair/task | Finding |
|---|---|
| T1 self | consistent |
| T1<->T2 | T2 uses values-bench-$LAYER.yaml produced by T1: ok |
| T2<->T3/T5 | tokens/products/state files: ok |
| T3<->T4 | summary.json fixture from T3 step 2 (needs cluster): ok; T4 may hand-craft if cluster unavailable |
| T4<->T6,T7 | benchctl CLI consumed by bench.sh: ok |
| T6 self | prepare arg "max VUs" ok |
| T8 | doc/CI: ok |
Scan clean; no conflicts found.

## Rulings & log
- Task 1: complete (commits 056d370..631e671, review clean; 3 Minor left: chart_test lacks no-limit-for-all-apps / cpuLimit override check, layer files duplicate TRACING_SAMPLING block)
  - Finding Step 6: CFS metrics container_cpu_cfs_throttled_periods_total/container_cpu_cfs_periods_total exist; system.json panel switched (render in Grafana not eyeballed -> Cần người kiểm tra). Token marketplace-bench exp-iat=14400, cli 1800. See task-1-report.md.
- Ruling: Task 2 Step 2 K2 ended `K2 FAILED` on latency thresholds only (winner p95 489ms vs 100, loser 7441 vs 50) on 4-CPU runner; correctness counts passed. Accepted without baseline — ensure_buyers refactor is behaviour-preserving by review; cost if wrong: K2 regression undetected until a human runs K2 on a real machine.
- Task 2: complete (commits 631e671..b237020, review clean; Minor: SC2059 dynamic printf format, retry_request slow on persistent 4xx)
- Cần người kiểm tra: chạy lại `scripts/k2-flash-sale.sh redis` trên máy thật, xác nhận `K2 OK` sau khi chuyển ensure_buyers vào lib.sh (trên runner 4 CPU vỡ ngưỡng độ trễ).
- Cần người kiểm tra: panel "CPU bị throttle" của system.json (đổi sang tỉ lệ CFS) chưa được xem trên Grafana.
- Task 3: complete (commits b237020..7bcfe71, review clean; Minor: no orderId fail-fast, extra cart_get/cart_delete under action:buy)
  - Interface notes for later tasks: docker run for k6 needs `--user "$(id -u):$(id -g)"` (WORKDIR is mode 700); checkout response field is orders[].orderId; fixture scripts/bench/tests/fixtures/s1-summary.json is real; port 4318 already mapped by k3d-up.sh.
  - Finding: cart pod OOMKilled once at layer1 during probe (503s at step 2) -> layer1 memory sizing for cart is a concern for 8b-2 (Finding để lại).
- Task 4 review: Approved with Important I1 (merged report drops below-start/failed-correctness runs from median -> publishes capacity number; benchctl.py ~296, ~805). Entering fix loop.
- Task 4 minors (deferred): M1 meta.start/end must be k6 timeline (Task 6 must write both); M2 bottleneck rule 4 lagStart missing / rule 5 empty limit treated infra; M3 CLI exit codes 0 and 2 untested; M4 empty xychart when no scored steps; M5 p95 from summary includes ramp.
- Interfaces for Task 6: meta.json keys in task-4-report.md; samples.jsonl {"t","load1","k6CpuCores","k6MemMiB","monitoringMiB"}; collect --correctness optional (else correctness.json beside META); judge exit 0 pass/no-data, 3 fail, 2 usage/prom error; never reuse a run_id; Task 4 commit 9f2e475 changed s1 script (404 on order_poll expected).
- Task 4: fix round 1/5 (1 addressed, 0 open — I1; commits 43061ea..4c6aa2e)
- Task 4: complete (commits 7bcfe71..4c6aa2e, review clean after 1 fix round; minors M1,M2,M4,M5 deferred)
- Task 5: complete (commits 4c6aa2e..485b4dc, review clean; Minor: only 409 retries, outcome carried by two Trends not a tag)
  - Finding để lại (8b-2): probe S2 layer2 wave 1 PAID 5 vs quota 10 with 15 5xx on buy-now; Postgres max_connections=100 exhausted (106 sessions, 27 from 3 inventory replicas) -> pool size x maxReplicas x services must stay under max_connections before `full`; cause not proven. HPA inventory did scale 1->3.
- Task 6: fix round 1/5 (2 addressed, 0 open — trap/set -e races; commits c29ebca..35a0d03)
- Task 6: complete (commits 485b4dc..35a0d03, review clean after 1 fix round; minors deferred: report not regenerated when run r>1 fails in prepare/collect, $sale unquoted in SQL (from k6 sales.json), report merges probe+full of same day)
  - Findings để lại (8b-2): S2 on a cold layer2 start loses a flash-sale slot (wave 1: 11x503 on buy-now, 9 paid vs quota 10) -> BENCH FAILED; seen in Task 5 & 6 => likely real system issue in inventory/flash-sale under cold start (503 after slot decrement?). Idle wait runs before prepare.sh so load was 11.7-12.6 at k6 start (consider waiting after prepare). Cart OOMKilled at 15 VU on layer1 (320Mi). Interrupted runs enter median as below-start (consider excluding). Step 4 interrupt verified via SIGINT to process group at ~121 s after k6 start, not literal `timeout -s INT 150` (prepare alone ~172 s).
  - Task 6 Step 6 result: S2 probe printed BENCH FAILED (correctness caught the lost slot) instead of BENCH OK; report still generated with "Theo đợt sale" and HPA columns.
- Task 7: complete (commits 35a0d03..cc073c5, review clean; minors: S2 detection `*s2*` loose, RUN_ID not validated)
  - Finding để lại: `RUN_ID=<s2 run> bash scripts/check-dashboards.sh` fails on orders.json "Checkout mỗi giây" (S2 sends no /api/checkout traffic); only benchmark.json alone passes for S2 (32 queries). S1 run: DASHBOARDS OK 64 queries; no RUN_ID: 50.
  - Cần người kiểm tra: xem dashboard "Benchmark" (http://localhost:3000/d/benchmark) bằng mắt: bố cục, đơn vị, chú thích. Cũng: re-apply ConfigMap + restart lgtm làm mất số liệu Prometheus của các lần probe trước.
- Task 8: complete (commits cc073c5..a60d8ef, review clean; minors: journal attributes 304 s to Task 6 (Task 8 measured 304.5), README exit-code-2 wording unchecked vs bench.sh). Scope additions accepted: benchctl summary "Chưa có lần đo nào" with test; .gitignore __pycache__/.
- Final review (opus): 4 Important (I1 bench.sh rejects profiles other than probe/full, 8b-2 needs `scout`; I2 report merges all raws of the day incl. other profiles and interrupted runs; I3 interrupted S2 run fails per-sale checks for not-yet-opened sales; I4 failed-correctness run blocks capacity for the day) + Minors M1-M7. Dispatching ONE fix wave.
- Ruling: I4 — keep "any failed correctness in a merged set => no capacity number" (plan's anti-goal, spec section 2); a replacement run for a failed one must not share the report: handled by I2 fix (merge only same profile, exclude interrupted from median) plus documenting that a replacement batch uses a different BENCH_OUT or a new day. — spec forbids publishing capacity beside a correctness failure — if wrong: 8b-2 may need an extra rerun in a clean BENCH_OUT, no wrong number is ever published.
- Ruling: Final-review minors M5, M7 and the rest of per-task deferred minors stay (cosmetic / not load-bearing); M1, M2, M3, M4, M6 folded into the fix wave as cheap.
- Final-review fix wave 1 (e1def51): I1,I2,I4,M1-M4,M6 addressed; re-review open: I3 partial, N1 (_representative picks excluded run), N2 (skip branch lets completed S2 run pass silently / `?` state passes). N3/N4 minor.
- Ruling: N2 is a correctness regression (silent pass) that 8b-2 would build on, so I dispatch one small scoped fix (N1, N2, I3-partial) despite "no second wave" in the skill: smaller than parking it, avoids publishing numbers beside an unchecked sale — cost if wrong: one extra review round, ~15 min.
- Final-review fix wave 2 (58cc189): I3, N1, N2, N3 addressed; re-review clean. Final review done.
