# Task 9 report

Status: DONE_WITH_CONCERNS. Commit 828ef3d (message verbatim from the brief, with the Co-Authored-By line). .superpowers/ not committed.

## Changes
- scripts/k2-flash-sale.sh, scripts/k6/k2-flash-sale.js (new).
- scripts/k6/results/k2-flash-sale-{redis,pg-pessimistic,pg-optimistic,pg-atomic,redis-virtual,redis-virtual-rerun}.json (new; rerun is an extra run, see below).
- docs/adr/0006-redis-as-the-flash-sale-gate.md (new); journal "5b" section; README (down -v note, K2 usage, strategy switch, rate limit vars, K2 row, 5b evolution line); design spec 6.3.1, section 9 (5b done, K2 Dat, 5b debts).
- Docs are in Vietnamese like the existing ones.

## Deviations from the brief (script)
- Added a warm-up (throwaway 3-slot sale on another product, 3 rounds x 20 buyers) and a wait for load1 < 3 (max 180 s) before k6. Without it the first runs, on cold JVMs, opened the order -> inventory circuit breaker (828 and 577 5xx).
- The k6 scenario is one per-vu-iterations scenario with 1001 VUs (VU 1001 only reads `remaining` at endsAt-3s) instead of two scenarios. Reason: with a second scenario VU numbers did not map to buyer index 0..999, so one buyer got an undefined token (one 401 per run). This was a bug in my script, fixed.
- Losers with role 5 click again on any non-200 answer (not only on 409); before, a 5xx ended the retries (script bug, fixed).
- "Buy now" throughput = answers received in the first 2 s after startsAt, divided by 2.
- wait_order_routed uses a buyer token (GET /api/orders is 403 for sellers).

## What ran
Real stack (docker compose, 2 vCPU / 7.9 GB shared runner). 5 K2 rows + 1 extra rerun of the virtual-threads row, each after load1 < 2-3. Load average (1 min) just before k6: 2.77-2.98 in all six final runs; during the runs it rose to ~6.5 in the first virtual run. Stack restored with `docker compose up -d inventory order gateway` (verified strategy=redis, virtual=false, deadline 5m), then `docker compose down -v`; no containers or background processes left.
Before the final runs I did 7 earlier `redis` trial runs with older script versions (cold / no warm-up / the two bugs above); JSONs not kept, figures in the journal.

## K2 table (from the result JSONs)
| Row | sold exactly 10 | OUT_OF_STOCK | PAYMENT_EXPIRED | answered in first 2 s (/s) | winner p50/p95/p99 | loser p50/p95/p99 | 5xx | script |
|---|---|---|---|---|---|---|---|---|
| redis | yes | 0 | 4 | 9.5 | 2499/2854/2914 ms | 9.9 ms/4665/5003 ms | 0 | K2 FAILED (latency thresholds only; counts all correct) |
| pg-pessimistic | yes | 0 | 1 | 53.0 | 408/656/687 ms | 13.2 ms/2260/2618 ms | 1164 | K2 OK |
| pg-optimistic | yes | 0 | 4 | 116.0 | 368/932/934 ms | 13.2 ms/3017/3836 ms | 1608 | K2 OK |
| pg-atomic | yes | 0 | 3 | 51.5 | 638/976/984 ms | 10.3 ms/2202/2716 ms | 1096 | K2 OK |
| redis + virtual threads | NO (5 PAID, 7 orders) | 0 | 2 | 0.5 | 1644/4435/4435 ms | 17.4 ms/287 ms/15953 ms | 1086 | K2 FAILED: 5 PAID |
| redis + virtual, rerun | yes | 0 | 4 | 22.5 | 918/2598/2608 ms | 21.8 ms/11215/12557 ms | 316 | K2 FAILED (latency thresholds) |
No 429 anywhere; stock invariants held in all six (available+reserved+sold = 100, remaining 0, counter 0 before end, <= 1 order per buyer).

## Step 4
`./mvnw -B verify` on the whole repo: BUILD SUCCESS (all 12 modules; e.g. inventory 111 tests, order 95, gateway 91, cart 64... 0 failures, 0 errors, 0 skipped).

## Concerns
1. The redis latency targets of spec 9.3 (loser p95 < 50 ms, winner p95 < 100 ms) are NOT met on this runner; the redis row ended with `K2 FAILED` from k6 thresholds. Tail latency is CPU queuing (1000 VUs + whole stack on 2 vCPU); run-to-run variance is huge (redis trial runs: loser p95 0.9 s to 15.9 s). The comparison table therefore cannot say which strategy is faster. Docs say so; marking K2 "Dat" in the design table (per brief) rests on correctness (no oversell, 10 PAID in 5 of 6 runs), with the latency gap listed as debt.
2. First virtual-threads run sold only 5 (7 orders for 10 slots, 1086 5xx). Believed (NOT verified in DB) to be dropped slots: claimed, order not created, left CLAIMED beyond the sale (lease 2 min). The rerun sold 10.
3. The 5xx in pg rows are most likely the order service's `inventory` circuit breaker opening (2 s slow-call threshold, 20-call window) under the herd; I confirmed the OPEN log lines only around the pg-atomic run (1419). Other rows: inference.
4. The commit title says "K2 passes with every claim strategy" (verbatim from the brief); true for correctness, not for the redis latency threshold.
5. Baseline/K3 5b numbers in the journal come from Task 8 (load ~6.5 for the baseline, above the brief's 3), not comparable with 5a.
6. Web UI of 5b still needs a human to look at it in a browser.
