# Task 7 report: final verification and documentation (phase 7a)

Runner: GitHub Actions, `nproc` 4, `free -g` total 15 / swap 2, every stack and k6 on the same machine, 2026-12-21 (UTC). One stack at a time.

## Step 2: K1-K4 and the 7a criteria on mp7a (fresh volume)

`docker compose -p mp7a down -v`, then `up -d --build --wait`, `seed-demo.sh` (`SEED OK`), then in sequence, no telemetry:

| Script | Time | Load 1m at start | Result |
|---|---|---|---|
| K1 | 12:10:18-12:11:09 | 11.43 | `declined: balance 0.00, order 10.00` / `expired: RESERVED to CANCELLED in 30 s, stock back to 5` / `K1 OK` |
| K2 redis | 12:11:09-12:15:30 | 5.59 | `Orders of the sale: 16; PAID 10; cancelled OUT_OF_STOCK 0, PAYMENT_EXPIRED 6` / `Stock: available+reserved 90, sold 10, remaining 0, counter before the end 0` / `K2 FAILED: k6 exited with 99 (a threshold or a check failed); the counts above are right`. Thresholds: `buy_now_429 count==0` ok; loser `p(95)=5.26s` (<50 ms fails), winner `p(95)=842.82ms` (<100 ms fails). Checks 20/20 (`order RESERVED within 10 s`, `pay accepted`). |
| K3 | 12:15:30-12:15:57 | 3.01 | `K3 OK: rounds=300 checkouts_created=300 checkouts_replayed=1200 checkouts_empty_cart=0 checkout p50=77.4 ms p95=560.6 ms p99=776.8 ms` |
| K4 | 12:15:57-12:17:28 | 7.88 | `recovered 10 s after payment started` / `tries before the wallet came back: 3` / `recovered 3 s after the wallet came back` / `K4 OK` |
| smoke | 12:17:52-12:18:18 | 3.77 | `SMOKE OK` (shipping recreated with 2 s delays first) |
| rebuild | 12:18:18-12:18:39 | 2.77 | `REBUILD OK: 706 messages in 12s (58/s), 328 orders compared, 0 changed meanwhile` |
| K6 replay | 12:18:52-12:21:27 | 2.87 | `Replay finished 152s into the script, 78s after the start` / `Snapshots are identical` / `K6 OK` |

K2 vs phase 6 (runner, telemetry on): pay accepted now 10/10 (was 10/14), winner p95 843 ms (was 1.64 s), loser p95 5.26 s (was 4.09 s). Investigated the loser: `buy_now_loser` measures `POST /api/flash-sales/*/orders`, still routed to order (route only narrowed to POST); Order Query is only on the status polling path, whose check passed 10/10; conditions differ (telemetry, load). Recorded as not caused by 7a, with the caveat that one run per side cannot compare.

Criterion 1 (12:21:43, `docker compose stop order`): first attempt used buyer1, who had no orders (list 200, `totalElements=0`), so redone with buyer19:
```
order exited
buyer19 list: HTTP 200 totalElements=3
buyer19 detail d49ffe4b-d1f0-4fa2-aa95-3dd262d1e8ab: HTTP 200 status=PAID
POST cancel while order stopped: HTTP 503
GET straight to order-service /api/orders/d49ffe4b-...: HTTP 403   (after restart)
seller1 seller list: HTTP 200 totalElements=4   (order stopped again)
seller2 seller list: HTTP 200 totalElements=0
```
`grep GetMapping order-service/src/main/java` finds nothing.

Order Query stopped (12:22): `GET /api/orders` -> 503 `"Orders cannot be shown right now, try again later"` (`/fallback/order-query`); cart PUT 200; checkout 200 (`PENDING`); the order moved on in `orders` (CANCELLED OUT_OF_STOCK: the seeded product had been sold out by the K runs); after `start order-query` detail 200 `CANCELLED`. Pay with Order Query down not demonstrated (order already cancelled; pay -> 409).

Result files: `scripts/k6/results/k2-flash-sale-redis-phase-7a.json`, `k3-duplicate-checkout-phase-7a.json`.

## Step 1: checkout baseline before/after (same job, sequential)

Before: `git worktree add --detach /tmp/t7/before f9a0009`, project `mp7before` (confirmed old code: `GET :8084/api/orders` -> 200). After: this branch at `8a46637` (+ uncommitted docs only), project `mp7after`. Each: fresh volume, `up -d --build --wait`, `seed-demo.sh`, warm-up, 3 x `run-baseline.sh`, waiting for load1 < 3 (max 2 min) before each run; `down -v`. Both sides' first `seed-demo.sh` failed with inventory 503 (`SEED FAILED: PUT /api/inventory/...: expected 200, got 503`), re-run gave `SEED OK` (first shop's first product left without stock on both sides; the baseline creates its own shop). `checkout-baseline.js` and `seed-demo.sh` are identical in both trees. Worktree removed afterwards (`git worktree list` shows only the main tree).

| run | load1 | p50 | p95 | p99 | max (ms) | checkout/s | http fail | cart misses |
|---|---|---|---|---|---|---|---|---|
| before warmup | 3.22 | 28.7 | 108.0 | 156.2 | 954.0 | 77.4 | 0 | 0 |
| before 1 | 2.77 | 14.7 | 37.5 | 50.8 | 125.8 | 95.1 | 0 | 0 |
| before 2 | 2.88 | 12.7 | 33.3 | 45.0 | 752.8 | 94.8 | 0 | 0 |
| before 3 | 2.94 | 12.8 | 31.8 | 42.3 | 101.8 | 95.4 | 0 | 0 |
| after warmup | 2.81 | 31.9 | 122.6 | 168.8 | 900.6 | 72.5 | 0 | 0 |
| after 1 | 2.89 | 14.9 | 36.4 | 48.2 | 76.6 | 95.1 | 0 | 0 |
| after 2 | 2.99 | 13.5 | 33.7 | 45.9 | 736.9 | 94.4 | 0 | 0 |
| after 3 | 2.96 | 14.0 | 36.9 | 50.9 | 108.8 | 94.6 | 0 | 0 |

Median: before p95 33.3 ms, after 36.4 ms (+9%; ranges 31.8-37.5 and 33.7-36.9 overlap); throughput 95.1 vs 94.6/s. `free -g` before each run: used 5-6, available 9-10. Saved: `checkout-baseline-phase-7a-before.json` (= before 2) and `checkout-baseline-phase-7a-after.json` (= after 1).

## Step 3/4: documentation

README (status, port 8090, eight databases, mermaid, eleven apps, API rows, five gateway breakers, Maven command and `ORDER_QUERY_DB_PASSWORD`, rebuild section incl. REBUILD FAILED on empty model and `n/s` includes JVM startup, upgrade note without `down -v`, Evolution entry, K4/K6 rows), `architecture.md`, `troubleshooting.md`, `development.md`, CLAUDE.md invariant, new journal `docs/journal/phase-7-cqrs-read-model.md`, spec 7 status + section 4 correction, master design section 9 status + 7a criteria table. `postgres/init/01-databases.sh`: header comment only. Criterion 4 written as "chưa kiểm tra".

## Step 5: verify

`./mvnw -B verify` (13:03:33-13:14:09, no stack running): all 13 reactor modules SUCCESS, `BUILD SUCCESS`, `Total time: 10:34 min`, exit 0.

## Commit

`a2ff0b5 docs: phase 7a, order reads served by order-query` (docs, init comment, 4 result JSONs). `.superpowers/` not committed.

## Cleanup

mp7a, mp7before, mp7after: `down -v` (only these projects). Default project untouched. No push, no PR (Step 6 skipped).

## Concerns

- Criterion 4 ("Mua ngay" in a browser) not checked: needs a human.
- Paying while order-query is down was not demonstrated on the stack (the test order was cancelled OUT_OF_STOCK first); checkout with it down was.
- Baseline: +9% p95 median after 7a, within per-side spread; sequential not interleaved, 3 runs per side, saturated 4-core runner: must be re-measured locally.
- K2 loser p95 5.26 s vs 4.09 s in phase 6 (different conditions); latency thresholds fail as before.
- HEAD/OPTIONS on order paths -> 404 at gateway is documented from the Task 3 review, not tested on the stack.
