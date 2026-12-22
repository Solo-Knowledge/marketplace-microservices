# Task 4 report: benchctl.py (judge, collect, report, summary)

Status: DONE (with one change outside the brief's file list, see Findings 1)

Commits:
- 9f2e475 fix(bench): count a 404 while polling the new order as expected (scripts/k6/s1-mixed-journey.js)
- 43061ea feat(bench): judge steps, collect from Prometheus and render the report

Files: scripts/bench/benchctl.py, scripts/bench/tests/test_benchctl.py, scripts/bench/tests/fixtures/{raw-s1.json, prom-s1.json, meta-s1.json, samples.jsonl, correctness-s1.json} (s1-summary.json is the real file from Task 3).

## TDD evidence
- RED: `python3 -m unittest discover -s scripts/bench/tests -v` -> `ModuleNotFoundError: No module named 'benchctl'`, `FAILED (errors=1)`.
- GREEN: same command -> `Ran 31 tests ... OK`. All 18 tests the brief names are there, as valid identifiers (for example `test_verdict_checkout5xxAt99_4_fails`, `test_judge_waitsUntilStepEndPlus15s`). There are 13 more: error rate at exactly 1% fails; a no-data step ends the capacity chain; same-rule bottlenecks sort by how far over the threshold they are; failed correctness drops the run from the median; step 1 failing renders "dưới mức bắt đầu"; an unfinished step is rendered "dở dang"; conditions and bottleneck appear in the report; S2 replaces section 3 with waves; the report embeds a summary block; judge_step against fake Prometheus (fail and no-data); collect end to end with fake Prometheus (also checks that no `eyJ` is written); judge CLI exit code 3.
- Because the only RED was the import failure, I ran a mutation check: the 5xx threshold changed to 0.99, judge_at without the +15, capacity ignoring "finished", correctness ignored. Each mutant made at least one test fail. Source restored, 31 OK.

## Interfaces fixed here (Task 6 must produce these)
- `judge ... --step N`: waits until `window.end + 15` and prints `{"step","vus","verdict","failed","values"}`. Exit codes: 0 pass or no-data, 3 fail, 2 usage or Prometheus error. Only `--scenario s1`. Optional `--profiles` (defaults to scripts/bench/profiles.json).
- `collect` takes an extra optional `--correctness FILE`. Without it, it reads `correctness.json` next to META, then `meta.correctness`. Format `[{name, ok, detail}]`. A run with no checks gets `correctness.ok = null` and **no capacity number**.
- META.json keys read: run_id, scenario, layer, profile, start/end (epoch seconds of the k6 run; `end` decides which steps are unfinished), commit, date, imageTag, nproc, memTotalMiB, load {before, after} (strings), versions {k3d, k3s, k6}, deployments [{name, kind, replicas, requests {cpu, memory}, limits {cpu, memory}}], hpa [...], state, stopReason (completed|slo|load-generator|interrupted), and for S2 `sales` [{wave, opensAt, endsAt, ...}] (epoch s/ms or ISO). If deployments is empty, the service list comes from Prometheus. Any string containing `eyJ` is replaced by `[redacted]`.
- SAMPLES.jsonl, one line per sample: `{"t", "load1", "k6CpuCores", "k6MemMiB", "monitoringMiB"}`.
- Raw: `{"meta" (+ measured), "steps", "services", "series", "k6", "correctness"}`, plus `waves` and `hpa` for S2. Step 0 has verdict `warmup`; a step whose hold has not ended has `finished: false` and verdict `unfinished`, with no values and no service numbers.
- Each report ends with `<!-- bench-summary: {...} -->`. `summary --dir` reads only that block (`parse_report_block`), never the Markdown tables.
- Representative run for sections 3 to 5: the run whose capacity is closest to the median. The median counts only runs with a capacity number (failed correctness or "below the starting level" runs are left out), and section 7 says how many runs it used.

## PromQL checked against the live Prometheus (localhost:9090, k3d of this runner)
- Labels exist: k6 `http_reqs_total{run_id, action, step, name, status, expected_response}`. `http_req_duration_milliseconds_bucket` has `le="250"`. The server-side histograms have `le="0.25"` for POST /api/checkout and `le="1"` for `marketplace_order_reservation_seconds_bucket`. `container_cpu_usage_seconds_total{cpu="total"}`, CFS periods for the 11 apps, `kube_pod_container_resource_limits` (cpu for the apps only), `kafka_consumer_fetch_manager_records_lag` and `hikaricp_connections_pending` have instance/service_name labels.
- Ran `collect` + `report` on the real `probe-s1` data (start 1797959718, the second probe run). Collect took about 1 s. The report matches the Task 3 findings: step 2 `checkout_non5xx` = 88.9% (the 8 checkout 503s when cart was OOMKilled), checkout p95 31–34 ms, RAM/CPU per service sensible.
- Prometheus holds two k6 runs under the same run_id `probe-s1` (Task 3's first failed run and the rerun). With the first start time, the error rate came out at 43% (status 400 from the wrong field name). bench.sh's unique run_id avoids this. Never reuse a run_id.

## Findings / concerns
1. **S1 script changed (outside the file list).** On real data, `http_error_rate` was 2.5–5.2% in every step: 404s from `order_poll` just after checkout, because k6 counts them as `expected_response="false"`. With them, every run would break the 1% threshold at step 1 and never get a capacity number. Fix: per-request `responseCallback: http.expectedStatuses(200, 404)` on order_poll. Checked on grafana/k6:2.4.0 with a small script (a status in the expected list is not counted in http_req_failed), and `k6 inspect` parses the changed script. **Not re-run end to end with a real S1 run** (it needs prepare.sh, about 5 min). Task 6 Step 3 will show it.
2. CPU vs limit for a service with several replicas is the sum of CPU over the sum of limits (mean per pod), and the limit is averaged over the window with a `[W:15s]` subquery. One hot pod among cool ones can hide under 90%.
3. Consumer lag uses `sum(... >= 0)` to drop NaN partitions. This is a small difference from the dashboard (which shows it by client_id); a comment in the code explains it.
4. The k6 counters' `increase()` loses part of the first count of a series that first appears inside the hold window (for example a `expected_response="false"` series born mid-hold). The error rate can be slightly low in that case. Not measured.
5. p95 per action in section 3 comes from the k6 summary, so it covers the ramp and the hold of the step (the step tag covers both). RPS and SLOs cover the hold only. The report says this.
6. S2 render/collect paths exist (waves, HPA first > 1, differences from K2), but only render is unit-tested. Collect for S2 depends on Task 5's `sales.json` and `buy_now_winner/loser{wave}` trends and is untested against real data.
7. Running the tests leaves `__pycache__/` under scripts/bench. It is not in .gitignore. I deleted it; Task 8/CI might want a `.gitignore` entry.
8. No Context7 MCP tool was available in this session. I checked the k6 API (`http.expectedStatuses`, per-request `responseCallback`) empirically on the pinned image instead.

## Fix round 1 (review I1, plus optional M3)

Commit: 4c6aa2e fix(bench): no capacity number past a failed run in a merged report (benchctl.py, test_benchctl.py only)

Behaviour now:
- `median_runs` takes the median over **every** run. A run that broke at step 1 ranks below every number: -inf for VUs and RPS, +inf for p95. If the median lands on such a run, or (for an even count) between it and a number, `median = {"belowStart": true, "vus": null, ...}`.
- If **any** run failed correctness, `median` is `None`. Section 1 says "Kiểm tra độ đúng thất bại ở k/n lần chạy ... không có con số cho report này, kể cả trung vị của những lần còn lại". Section 7's median row says "không có (độ đúng thất bại ở ít nhất một lần chạy)". The embedded block has `capacity: null`, `correctnessOk: false`.
- In the block, `capacity` is null when the median is below start, and `belowStart` is true. `render_summary` shows no number whenever `correctnessOk` is false, even if a block carries a capacity.
- Sections 3–5 use the first run without a number when the median is below start or there is none.

Covering tests (RED first: 7 failed or errored before the fix, `FAILED (failures=4, errors=3)`):
- `test_medianRuns_oneFailedCorrectness_hasNoMedian` (replaces `..._failedCorrectness_isLeftOut`, which tested the old behaviour)
- `test_medianRuns_twoBelowStartOneAt100_isBelowStart` (the reviewer's example)
- `test_medianRuns_oneBelowStartOfThree_takesMiddle` (below, 150, 100 -> 100)
- `test_medianRuns_oneBelowStartOfTwo_isBelowStart`
- `test_renderReport_oneOfThreeFailedCorrectness_hasNoCapacityNumber`
- `test_renderReport_mostRunsBelowStart_saysBelowStart`
- `test_renderSummary_failedCorrectness_hasNoCapacityNumber`
- M3 (these test behaviour that already existed, so they passed before the fix): `test_judgeCli_pass_exits0`, `test_judgeCli_noData_exits0`, `test_judgeCli_prometheusDown_exits2`. The first draft of the pass test fed 1.0 to every query (error rate 100%); I fixed the test, not the code.

Command and output:
```
$ PYTHONDONTWRITEBYTECODE=1 python3 -m unittest discover -s scripts/bench/tests
........................................
Ran 40 tests in 0.025s

OK
```
No `__pycache__` left; working tree clean.
