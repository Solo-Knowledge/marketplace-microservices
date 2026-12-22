# Task 7 report

Status: DONE_WITH_CONCERNS. Commit: "feat(monitor): the benchmark dashboard".

Files: observability/dashboards-k8s/benchmark.json (13 panels incl. 2 rows, uid benchmark, refresh 5s, shared crosshair, var run_id = label_values(http_reqs_total{job="k6"}, run_id)); scripts/check-dashboards.sh (RUN_ID, CHECK_AT, EMPTY_OK).
k6 row: VU/VU max, req/s by action, errors by action (with `or 0 * ...` so a clean run still has a series), browse <250ms, k6 checkout <250ms (action=buy,name=checkout), S2 p95 winner/loser by wave.
Server row: order-service checkout p95, CPU per pod / limit, HikariCP pending, consumer lag, HPA current/desired.

## Step 3
- S1: `STACK=k3d RUN_ID=20261222-180615-s1-layer1-run3 CHECK_AT=1797963219` (middle of step 3, from raw meta) -> `DASHBOARDS OK: 64 queries`
- No RUN_ID: `STACK=k3d bash scripts/check-dashboards.sh` -> `DASHBOARDS OK: 50 queries` (unchanged, benchmark.json skipped)
- S2: `RUN_ID=20261222-182239-s2-layer2-run1 CHECK_AT=1797964035` -> the full script FAILS on orders.json "Checkout mỗi giây" (S2 has no /api/checkout; pre-existing dashboard, unrelated). Run with only benchmark.json+system.json (temp copy of script in /tmp) -> `DASHBOARDS OK: 32 queries`.
  The S2 run showed order-service has no /api/checkout series, so "p95 checkout của order-service" is also in EMPTY_OK for S2 runs (with the two k6 S1 panels). For S1 runs, only the S2 p95 panel is EMPTY_OK. Scenario is detected from `*s2*` in RUN_ID.
- Loser histogram of probe S2 exists only for wave 2 and only from ~7s into it; CHECK_AT must be inside a wave for the S2 panel to have series.
- shellcheck v0.12.0 (-x): only SC2034 (FAIL_PREFIX) and SC1091 (lib.sh), both present before this change.

## Step 4
k3d-up.sh unchanged: `--from-file=observability/dashboards-k8s` already takes the folder. Re-applied the ConfigMap as k3d-up.sh does (`configured`), `rollout restart deployment/lgtm` (rolled out). `GET localhost:3000/api/dashboards/uid/benchmark` -> 200; title Benchmark, refresh 5s, 13 panels; /api/search lists it in folder Marketplace.

## Concerns
- NOT visually checked in Grafana (cannot eyeball): layout, units, legends need a human ("Cần người kiểm tra").
- lgtm restart wiped Prometheus data of the earlier probe runs (provisioning requires a restart); run ids above are no longer queryable, re-running Step 3 needs a new probe.
- With CHECK_AT a 1m `$__rate_interval` replacement means the instant must sit >=~10s inside traffic.
- Query hygiene: server panels are not filtered by run_id (only time axis ties them to a run), by design.
