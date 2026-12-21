# Task 7 Part A report (measurements, Steps 1-3)

Machine: GitHub Actions runner (not local). nproc=4, 15 GB RAM (free -g total 15), load at start of each side 14-18 right after stack startup (JVM warm-up). Measured on the runner: must be re-measured locally.
SHIPPING_DISPATCH_DELAY=2s SHIPPING_DELIVERY_DELAY=2s on all stacks.

## Step 1: baseline (NOT interleaved: before side fully, then after side; two stacks do not fit with RAM)
Before = worktree f9a0009 (project mp7before). After = branch phase-7b at afb5e24 (project mp7after). Each: up --build, seed, one warm-up, three measured runs; median-p95 run saved. Worktree removed, mp7before down -v.
Note: the first seed-demo.sh right after `up` hit a 503 from inventory on both sides (stack still warming); on "after" the first attempt of the warm-up/runs (4 requests, setup() failed) was discarded and redone after waiting 60 s and a successful seed. On "before" the failed seed was not repeated, the k6 setup creates its own data and passed.

| run | side | p50 ms | p95 ms | p99 ms | http_req_failed | iterations/s |
|---|---|---|---|---|---|---|
| warm-up | before | 69.69 | 204.23 | 270.49 | 0% | 30.7 |
| 1 | before | 20.64 | 58.14 | 79.07 | 0% | 69.3 |
| 2 | before | 18.76 | 53.13 | 70.17 | 0% | 74.4 |
| 3 (saved) | before | 18.11 | 53.30 | 70.86 | 0.005% (3 req; 1 cart add check failed) | 71.1 |
| warm-up | after | 70.76 | 214.07 | 291.90 | 0% (k6 checks: 7 failed of 22240, cart emptied 99.87%) | 30.3 |
| 1 (saved) | after | 21.58 | 62.06 | 84.63 | 0% | 69.5 |
| 2 | after | 20.85 | 58.80 | 79.20 | 0% | 71.6 |
| 3 | after | 21.94 | 62.14 | 85.63 | 2.26% (113 checks failed; max 6.19 s stall; thresholds failed) | 62.4 |

Saved: checkout-baseline-phase-7b-before.json (run 3), checkout-baseline-phase-7b-after.json (run 1). Median p95: before 53.30, after 62.06 (about +16%, p50 +19%: 18.1 -> 21.6 ms). Not explained; could be noise (the spread among after runs 58.8-62.1 vs before 53.1-58.1, with an outlier after run 3) or the cost of extra order-query load from 7b projections. Not investigated. The after-3 error burst (2.26%, 6 s max) was not diagnosed.

## Step 2: replay speed (mp7after, `order` stopped, order-events 84962 messages, 3 partitions, 42482 orders)
```
Replay alone: 84962 messages in 102.89s (825/s), consumers=1
Replay alone: 84962 messages in 101.67s (835/s), consumers=1
Replay alone: 84962 messages in 53.96s (1574/s), consumers=3
Replay alone: 84962 messages in 73.73s (1152/s), consumers=3
```
Mean 1 consumer: 102.3 s; mean 3 consumers: 63.8 s; ratio 1.60 (pairs: 1.88 best, 1.40 worst; noisy run 4 = 73.7 s). Ratio >= 1.5 on the means -> default changed to 3 in order-query-service/src/main/resources/application.yml (`${ORDER_QUERY_CONSUMERS:3}`), compose.yaml (`:-3`), .env.example (`=3`). Docs (README etc.) still say 1: Part B must update. Tests not run with the new default (Part B verify will).
Full REBUILD OK lines: 116 s (1), 115 s (1), 69 s (3), 92 s (3); 42481 orders compared, 0 changed meanwhile.

## Step 3: acceptance on mp7b, fresh volumes, final code (includes consumers=3 default)
- smoke.sh: SMOKE OK
- rebuild-order-query.sh: `Replay alone: 22 messages in 0.1s (215/s), consumers=3` / `REBUILD OK: 22 messages in 15s (1/s), 5 orders compared, 0 changed meanwhile`
- k6-duplicate-replay.sh: `Snapshots are identical` / K6 OK
- demo-outage-recovery.sh: DEMO OK
- measure-read-lag.sh: `READ LAG: n=50 p50=211ms p95=230ms max=275ms` (one GET median 10 ms)
- measure-order-search.sh (full 1,000,000 orders, default): `SEARCH MEASURED: 1000000 orders on 4 CPUs, 15983 MB RAM, load 2.15 2.58 4.94` (took about 10 min). Full output:

```
| Query | Shop | p50 | p95 | max |
|---|---|---|---|---|
| no filter | big | 24.2 | 40.6 | 64.5 |
| rare word | big | 111.4 | 152.6 | 185.2 |
| common word | big | 59.0 | 68.5 | 72.3 |
| no match | big | 104.5 | 143.8 | 187.3 |
| two words | big | 115.2 | 181.3 | 213.2 |
| overview 30 days | big | 146.7 | 221.2 | 248.8 |
| overview 366 days | big | 746.5 | 1079.0 | 1188.5 |
| no filter | small | 4.9 | 11.2 | 14.5 |
| rare word | small | 4.9 | 6.4 | 12.6 |
| common word | small | 4.9 | 5.6 | 8.7 |
| no match | small | 4.9 | 6.2 | 9.8 |
| two words | small | 4.5 | 5.7 | 8.4 |
| overview 30 days | small | 5.0 | 6.4 | 7.4 |
| overview 366 days | small | 10.2 | 13.6 | 14.6 |

             index          |  size  | idx_scan 
    ------------------------+--------+----------
     idx_orders_buyer       | 72 MB  |        0
     idx_orders_seller_shop | 102 MB |     3213
     orders_pkey            | 38 MB  |       40
    (3 rows)
    

### Index set: trigram (1000000 orders, 100 runs after 5 warm-up, ms)

| Query | Shop | p50 | p95 | max |
|---|---|---|---|---|
| no filter | big | 14.2 | 19.6 | 26.7 |
| rare word | big | 104.2 | 152.0 | 188.6 |
| common word | big | 55.1 | 85.3 | 106.2 |
| no match | big | 99.9 | 131.0 | 190.8 |
| two words | big | 109.3 | 159.0 | 197.4 |
| overview 30 days | big | 137.3 | 189.6 | 231.0 |
| overview 366 days | big | 739.8 | 1081.2 | 1201.5 |
| no filter | small | 2.7 | 3.3 | 6.5 |
| rare word | small | 3.2 | 4.4 | 5.4 |
| common word | small | 2.9 | 4.3 | 5.4 |
| no match | small | 2.7 | 4.0 | 6.0 |
| two words | small | 2.9 | 4.1 | 4.9 |
| overview 30 days | small | 3.1 | 4.4 | 7.2 |
| overview 366 days | small | 7.8 | 11.6 | 17.4 |

             index          |  size  | idx_scan 
    ------------------------+--------+----------
     idx_orders_buyer       | 72 MB  |        0
     idx_orders_search      | 27 MB  |        0
     idx_orders_seller_shop | 102 MB |     3411
     orders_pkey            | 38 MB  |        4
    (4 rows)
    

### Index set: paid (1000000 orders, 100 runs after 5 warm-up, ms)

| Query | Shop | p50 | p95 | max |
|---|---|---|---|---|
| no filter | big | 13.8 | 25.2 | 28.5 |
| rare word | big | 95.9 | 159.7 | 184.0 |
| common word | big | 51.7 | 61.3 | 73.5 |
| no match | big | 97.5 | 136.7 | 178.0 |
| two words | big | 105.7 | 151.8 | 191.6 |
| overview 30 days | big | 94.9 | 144.6 | 163.8 |
| overview 366 days | big | 694.3 | 1021.2 | 1158.6 |
| no filter | small | 4.5 | 6.6 | 8.6 |
| rare word | small | 3.3 | 6.2 | 7.7 |
| common word | small | 3.2 | 4.6 | 5.5 |
| no match | small | 3.0 | 3.8 | 4.7 |
| two words | small | 3.2 | 5.8 | 10.6 |
| overview 30 days | small | 3.0 | 3.5 | 4.9 |
| overview 366 days | small | 8.3 | 9.9 | 13.3 |

             index          |  size  | idx_scan 
    ------------------------+--------+----------
     idx_orders_buyer       | 72 MB  |        0
     idx_orders_seller_shop | 102 MB |     3022
     idx_orders_shop_paid   | 54 MB  |      413
     orders_pkey            | 38 MB  |        4
    (4 rows)
    
```

All exit codes 0. Skipped: nothing. All stacks (mp7before, mp7after, mp7b) removed with down -v; worktree removed. Raw per-run k6 JSON of the non-saved runs not kept in repo. Commit: see git log (a7487ae).
