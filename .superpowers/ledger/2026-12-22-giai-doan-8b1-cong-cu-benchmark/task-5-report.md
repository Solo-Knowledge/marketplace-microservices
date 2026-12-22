# Task 5 report: S2 flash sale

File: scripts/k6/s2-flash-sale.js (commit "feat(bench): the S2 scaled-up flash sale"). benchctl.py untouched.

## Design
- setup() creates all sales as seller1 (price 5.00, quota, opens 15 s + (w-1)*(saleSeconds+gapSeconds) after its own creation); returns them as setup data. One `shared-iterations` scenario per wave (vus=iterations=buyers, startTime=(w-1)*period, env WAVE), buyer i uses tokens[exec.scenario.iterationInTest].
- Losers (409) retry every retryEverySeconds until 5 s before end; only 409 retries (K2 retried any non-200). Winners poll RESERVED, pay, poll PAID. Order id of POST /api/flash-sales/<id>/orders is `id` (as in K2; confirmed, winners were paid).
- "Buy now" has responseCallback expectedStatuses(200,409); polls expect 200/404. Tags wave/action/name on every request; `outcome` is not a request tag but is encoded by the Trend (buy_now_winner / buy_now_loser, added with tag wave). Thresholds `buy_now_winner{wave:w}`, `buy_now_loser{wave:w}` max>=0, `http_reqs{wave:w}`.
- handleSummary writes /work/sales.json (opensAt/endsAt ISO strings, accepted by benchctl `_epoch`). `--summary-export` still wrote summary.json (flat legacy format); benchctl.parse_summary on it returns waves {'1': winner/loser, '2': ...} correctly. Consistent with benchctl collect (sales, k6 waves, run_id tag, K6_RPS_WAVE uses `wave` label which exists in Prometheus: http_reqs_total{run_id="probe-s2",wave=...}).

## Step 2 (k3d, layer2, 40 buyers, probe, docker run with --user, RUN_ID=probe-s2)
- prepare.sh layer2 40: OK, 175 s. k6 exit 0, 121 s. checks 45/45 pass.
- Wave 1 (20 buyers): 5 winners, 0 losers, 15 x 5xx on "Buy now" (cold start, first wave). All 5 winners PAID.
- Wave 2 (40 buyers): 10 winners, 1153 loser answers, all 10 PAID.
- Per sale (psql as postgres, see below):
  - wave 1 sale eb84349f: PAID=5 (quota 10) -> FAILS "PAID == quota"; duplicates=0; sale row remaining=0, status ENDED. So 5 slots were consumed without an order (the 5xx).
  - wave 2 sale b2bc5187: PAID=10 == quota; duplicates=0; remaining=0.
- Summary: buy_now_winner{wave:1} p95 1741 ms (n=5), {wave:2} p95 386 ms (n=10); buy_now_loser{wave:2} p95 177 ms (n=1153); buy_now_429 = 0; http_req_failed 1.1% (the 15 5xx).
- Prometheus has kube_horizontalpodautoscaler_status_desired_replicas{horizontalpodautoscaler="inventory"}: HPA DID scale: desired 0 -> 2 at ~17:42:04 (wave 1 ending/wave 2 gap) -> 3 (max) at 17:43:34; `kubectl get hpa`: cpu 162%/70% at the end, 3 replicas.

## Concerns / findings
- After the run `sql orders ...` (psql as user orders) failed: "remaining connection slots are reserved for roles with the SUPERUSER attribute". Postgres max_connections=100, and with Inventory at 3 replicas (27 connections for the inventory db alone, 106 total sessions) it is exhausted. I queried as `postgres` instead. This probably caused the 15 wave-1 5xx (cold + HPA scale-out) but I could not prove it (no error lines in pod logs at default level). Worth noting for the full run: pool size x maxReplicas x services must stay under max_connections.
- Wave 1 lost 5 slots on 5xx, so correctness "PAID == quota" can fail on a cold probe; a retry on 5xx would not recover a counter slot. Not fixed (system behavior, not script).
- shared-iterations: buyers of wave w start index*period after setup end, sales open 15 s + same offset after each sale's creation; drift of a few seconds between creation and setup end is harmless (buyers sleep until opensAt).
