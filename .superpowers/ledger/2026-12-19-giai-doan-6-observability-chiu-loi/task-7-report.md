# Task 7 report

Status: DONE_WITH_CONCERNS
Commit: 4bbf4c1 docs: the cost of telemetry, and K1 to K6 seen on the dashboards
Journal: docs/journal/phase-6-observability-and-resilience.md (all figures, conditions, exact failure output)

All figures were measured on the runner (nproc 4, 15 GiB RAM, swap 2 GiB, whole stack plus k6 on one machine), 2026-12-19, UTC times. They are compared only with each other. No default was changed.

## Step 1: telemetry cost (3 runs per side, interleaved, empty volume, warm-up excluded, load1 < 3 before each run)

| run | p50 ms | p95 ms | p99 ms | checkout/s | carts emptied in 5 s |
|---|---|---|---|---|---|
| warm-up (off) | 81.0 | 222.3 | 328.9 | 42.0 | 99.71% (FAIL, 20 missed) |
| off-1 | 35.0 | 105.6 | 197.9 | 83.6 | 100% |
| on-1 | 95.8 | 245.0 | 338.4 | 38.4 | 100% |
| off-2 | 73.1 | 236.1 | 446.3 | 51.9 | 100% |
| on-2 | 72.4 | 213.6 | 290.0 | 46.1 | 99.93% (FAIL, 5) |
| off-3 | 58.6 | 220.8 | 370.8 | 51.6 | 99.87% (FAIL, 11) |
| on-3 | 91.6 | 238.0 | 345.3 | 39.4 | 100% |
| median off / on | 58.6 / 91.6 (+56%) | 220.8 / 238.0 (+8%) | 370.8 / 338.4 | 51.6 / 39.4 (-24%) | |

- p95 rose by less than 20%, so I did not run the `TRACING_SAMPLING=0.1` experiment.
- Load average went up to about 16 during the runs, so the machine was saturated.
- RAM: the Java apps sit at their `mem_limit` on both sides, so `docker stats` shows no difference. The `lgtm` container grows across the session (498 MiB to 1053 MiB) because it has no volume.
- Telemetry off still creates spans; only the export is off. The difference above is the cost of exporting, plus `lgtm` running on the same machine.
- 3 of 7 runs (warm-up, on-2, off-3) failed the `carts_emptied_within_5s` threshold, with exit code 99. These are recorded as not passed.

## Step 2: K1 to K6 with telemetry on

- **K1, first run, FAILED** (correctness check): `K1 FAILED: order ff5b22e6-... did not reach CANCELLED within 60s, last status: RESERVED`. I investigated:
  - The order's deadline was set correctly (30 s).
  - The Step 1 baselines had left about 56k unpaid orders: 29,973 still RESERVED, 15,231 of them overdue.
  - `PaymentDeadlineJob` cancels about 16 orders/s (100 every ~6 s, from the order log), oldest deadline first, so the K1 order was queued behind tens of thousands of older ones.
  - Confirmed by resetting the volume (`down -v`, telemetry on, seed) and running again: `K1 OK` (05:03:44 to 05:04:39). I changed no code. This is recorded as a known limit.
- **K2 FAILED** (05:04:39 to 05:09:54). Counts are correct: 10 PAID, sold 10, remaining 0, no duplicates. Failures:
  - latency thresholds: loser p95 4.09 s against <50 ms, winner p95 1.64 s against <100 ms;
  - `pay accepted` 10/14: 4 payments got a 503 `/fallback/order` while the gateway's order breaker was open.

  This is overload, but it is not recorded as a pass, and it is more than the latency-only failure the plan allows.
- **K3 FAILED** (05:09:54 to 05:10:45): `one_checkout_per_round` 84%, 48 rounds not answered 200/422, p99 10.02 s (the gateway's 10 s timeout). The script stops before its database count, so I counted by hand: 267 orders, 267 distinct checkouts, 267 `checkouts` rows, so **no duplicates**. The cause of the 10 s hangs is not established. Rerun alone with load < 3 (05:21:11 to 05:21:44): `K3 OK: rounds=300 created=300 replayed=1200 empty_cart=0 p95=2319.9 ms`. Both results files are committed.
- **K4 OK** (05:10:45 to 05:12:26).
- **K5 rc 0** (05:12:26 to 05:15:56; the script has no OK line). Checkout PENDING 100% in all three phases; view_stock had 98.7% errors in phase 2 and 17.3% in phase 3.
- **K6 OK** (05:15:56 to 05:19:01).
- The final `docker compose up -d --force-recreate ...` was run.

## Step 3: reading the dashboards

- On the first read, the dashboards could not answer K5: the breaker state panel never showed OPEN. They also hid the K4 wallet-down window (the open-payment panel showed nothing).
- Cause: Grafana draws one point per minute and the gauges were sampled at those points only.
- Fix: the breaker state, waiting-orders and open-payments queries now use `max_over_time(...[$__interval])`, with the panel descriptions updated. `check-dashboards.sh` now also substitutes `$__interval`. Result: `DASHBOARDS OK: 31 queries`.
- I tried `$__rate_interval` first and dropped it: its window is several minutes wide, so K2's order breaker still showed red at 05:15.
- After the fix, both K4 and K5 can be answered from the dashboards alone (what broke, from when, until when), with one-minute resolution and up to one step of lag.
- Still missing (not fixed): the dashboard does not show that inventory is *slow* when the latency sits in Toxiproxy. It only shows gateway breaker rejections and 5xx.

## Step 4: screenshots

- `docs/images/phase-6-{k4,k5,trace}.png` were taken with Playwright/Chromium in Docker at 1600x1000, with the time range in the URL. I looked at each one: data present, text legible.
- The trace image is trace `54ba6b2f...` (9 services, 60 spans in Grafana; `TRACE OK`).

## Concerns

1. K2 and K3 did not pass in the main sequence; only the K3 rerun passed. All listed under "Cần đo lại trên máy local" with exact commands.
2. The dashboard query change and the `check-dashboards.sh` change go beyond the brief's file list. The brief's Step 3 asked for dashboard fixes, so they are included in the same commit. README not touched; Task 9 should check whether it describes these panels.
3. The deadline job's throughput (~16 orders/s on the runner) means any load test leaves a long expiry backlog. Worth a look in Task 8 or later.
4. Telemetry cost spread between runs of the same side is large (off p95 ranged 105.6 to 236.1 ms). Three runs per side were done as planned, but the p50 and throughput conclusions are weak.
5. The stack is left down (`docker compose down`, volumes kept). `scripts/k6/results/k5-level-3-phase-6.log` is not committed (gitignored, like earlier .log files).
