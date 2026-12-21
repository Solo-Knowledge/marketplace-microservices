# Task 6 report: measurement scripts and index decision

Status: DONE. Measured the full default size (1,000,000 orders) on a GitHub Actions runner (4 CPUs, 15983 MB RAM,
load average 1.6 2.3 2.9 at the end of the search run; other containers of the mp7b stack were running idle).
Figures are a runner measurement, not a reference machine. Postgres was the stack's container, order-query bench
container limited to 384 MB.

## READ LAG (idle, 50 checkouts, buyer2)

    READ LAG: n=50 p50=209ms p95=226ms max=227ms

One successful GET takes a median of 11 ms (resolution). Target p95 < 1 s: met. (A 5-run smoke gave p50=171ms p95=320ms.)
The ~200 ms is the outbox publisher poll plus Kafka and the consumer, not the GET.

## Search and overview, 1,000,000 orders (big shop 100,000 of seller1, small shop 1,000 of seller2)

Data in the big shop: 48,780 orders contain "ao", exactly 10 contain "hiem7731", 0 contain "khongco". orders table with
indexes: 382 MB. Generation took 110 s. Raw output of `bash scripts/measure-order-search.sh`:

  orders with 'áo' in the big shop: 48780
  orders with 'hiem7731' in the big shop: 10
  orders with 'khongco' in the big shop: 0
  table size: 382 MB (orders with indexes)

### Index set: V1 (1000000 orders, 100 runs after 5 warm-up, ms)

| Query | Shop | p50 | p95 | max |
|---|---|---|---|---|
| no filter | big | 19.6 | 29.8 | 39.6 |
| rare word | big | 109.2 | 157.8 | 189.0 |
| common word | big | 59.0 | 94.4 | 105.5 |
| no match | big | 105.6 | 157.9 | 185.4 |
| two words | big | 113.5 | 161.3 | 201.7 |
| overview 30 days | big | 139.4 | 189.8 | 241.4 |
| overview 366 days | big | 735.7 | 1057.7 | 1183.1 |
| no filter | small | 4.6 | 6.7 | 12.0 |
| rare word | small | 4.5 | 6.2 | 10.1 |
| common word | small | 4.8 | 6.3 | 8.3 |
| no match | small | 4.4 | 6.3 | 9.0 |
| two words | small | 4.1 | 6.0 | 9.4 |
| overview 30 days | small | 5.1 | 8.2 | 15.8 |
| overview 366 days | small | 10.9 | 17.6 | 25.3 |

             index          |  size  | idx_scan 
    ------------------------+--------+----------
     idx_orders_buyer       | 72 MB  |        0
     idx_orders_seller_shop | 102 MB |     3261
     orders_pkey            | 38 MB  |       40
    (3 rows)
    

### Index set: trigram (1000000 orders, 100 runs after 5 warm-up, ms)

| Query | Shop | p50 | p95 | max |
|---|---|---|---|---|
| no filter | big | 13.5 | 18.6 | 21.7 |
| rare word | big | 101.1 | 141.5 | 183.0 |
| common word | big | 53.3 | 91.3 | 97.3 |
| no match | big | 94.2 | 147.8 | 179.9 |
| two words | big | 105.1 | 148.7 | 192.0 |
| overview 30 days | big | 133.5 | 178.8 | 242.5 |
| overview 366 days | big | 728.5 | 1002.0 | 1176.6 |
| no filter | small | 3.2 | 7.4 | 10.1 |
| rare word | small | 2.7 | 4.1 | 5.6 |
| common word | small | 2.8 | 4.1 | 7.2 |
| no match | small | 2.8 | 5.7 | 7.8 |
| two words | small | 3.0 | 4.2 | 5.1 |
| overview 30 days | small | 3.2 | 4.2 | 5.2 |
| overview 366 days | small | 7.8 | 10.0 | 12.5 |

             index          |  size  | idx_scan 
    ------------------------+--------+----------
     idx_orders_buyer       | 72 MB  |        0
     idx_orders_search      | 27 MB  |        0
     idx_orders_seller_shop | 102 MB |     3309
     orders_pkey            | 38 MB  |        4
    (4 rows)
    

### Index set: paid (1000000 orders, 100 runs after 5 warm-up, ms)

| Query | Shop | p50 | p95 | max |
|---|---|---|---|---|
| no filter | big | 12.5 | 20.9 | 28.4 |
| rare word | big | 98.0 | 118.5 | 137.1 |
| common word | big | 53.6 | 80.5 | 100.7 |
| no match | big | 93.6 | 142.9 | 164.6 |
| two words | big | 104.6 | 148.6 | 205.6 |
| overview 30 days | big | 95.7 | 134.7 | 175.7 |
| overview 366 days | big | 697.7 | 994.8 | 1135.2 |
| no filter | small | 2.4 | 3.6 | 8.2 |
| rare word | small | 2.8 | 3.9 | 4.5 |
| common word | small | 4.9 | 9.9 | 14.9 |
| no match | small | 4.4 | 7.4 | 10.3 |
| two words | small | 2.7 | 4.2 | 4.8 |
| overview 30 days | small | 2.7 | 4.3 | 5.7 |
| overview 366 days | small | 7.4 | 10.0 | 12.3 |

             index          |  size  | idx_scan 
    ------------------------+--------+----------
     idx_orders_buyer       | 72 MB  |        0
     idx_orders_seller_shop | 102 MB |     3084
     idx_orders_shop_paid   | 54 MB  |      417
     orders_pkey            | 38 MB  |        4
    (4 rows)
    
SEARCH MEASURED: 1000000 orders on 4 CPUs, 15983 MB RAM, load 1.60 2.28 2.88

## Index decision (rule of the brief)

Targets at the big shop: search p95 < 200 ms, overview p95 < 500 ms.

- V1 (no extra index): every search row is already under 200 ms (157.8 to 161.3 ms p95); overview 30 days 189.8 ms (met);
  overview 366 days 1057.7 ms: MISSED (target 500 ms).
- trigram: PostgreSQL never chose it (idx_scan 0, 27 MB). p95 changes are noise (rare word 157.8 -> 141.5, no match 157.9 -> 147.8).
  No row went from miss to hit, none halved. Dropped.
- paid: used (idx_scan 417, 54 MB) but only for the 30-day overview (189.8 -> 134.7 ms, a 29% cut, and it was already
  inside the target). The 366-day overview, the only miss, stays at 994.8 ms (from 1057.7): no miss became a hit, and no row's
  p95 was halved. Dropped.

Result: no index kept, no V2__seller_read_indexes.sql, no order-query test re-run needed (no schema change).
The 366-day overview at the biggest shop is a recorded miss: it aggregates about 80,000 paid orders and joins their lines
(top products), which no index of these shapes shortens.

## Verification

- 20,000-order smoke ran first (big shop 2,000 orders); table output fine.
- After runs: `docker ps -a | grep bench` empty, `psql -l | grep bench` empty. Stack mp7b still running.
- Added `scripts/measure-*.sh` to paths-ignore in .github/workflows/ci.yml.
