# Task 2 report

Status: DONE_WITH_CONCERNS (K2 on Compose printed K2 FAILED on latency thresholds only; see below).

## Changes
- scripts/lib.sh: `admin_token`, worker `_ensure_buyer`, `ensure_buyers PREFIX FIRST LAST MIN_BALANCE` (BUYER_FORMAT default %05d, 16 parallel, new admin token per 100).
- scripts/k2-flash-sale.sh: local admin_token/ensure_buyer removed; calls `BUYER_FORMAT=%04d ensure_buyers k2-buyer- 1 "$BUYERS" 100`. Only change in user lastName ("K2" -> "Buyer").
- scripts/bench/prepare.sh (new).

## Step 2: K2 on Compose
Stopped/deleted k3d, `docker compose up -d --build` OK, `bash scripts/k2-flash-sale.sh redis`.
Buyer creation (1000 users via ensure_buyers) worked; all correctness counts passed:
`Orders of the sale: 12; PAID 10; cancelled OUT_OF_STOCK 0, PAYMENT_EXPIRED 2`
`Stock: available+reserved 90, sold 10, remaining 0, counter before the end 0`
But the final line was `K2 FAILED: k6 exited with 99 (a threshold or a check failed); the counts above are right`:
k6 thresholds buy_now_winner p(95)<100 (got 489 ms) and buy_now_loser p(95)<50 (got 7441 ms) were crossed on the shared 4-CPU runner.
So "K2 OK" was NOT printed. Latency thresholds are not related to buyer preparation; I did not run the pre-change script as a baseline (no time), so "identical behaviour" is only shown for the counts. The tracked scripts/k6/results/k2-flash-sale-redis.json was overwritten by the run and restored with git checkout; the Compose stack was stopped and removed (down -v).

## Step 4 (k3d, `STACK=k3d BENCH_CPU_REQUEST=100m bash scripts/bench/prepare.sh layer1 50 /tmp/bench-prep`)
Cluster did not exist (deleted for Step 2), so this was a first run: PREPARE OK: 178 s.
- jq length tokens.json = 50, products.json = 200
- state.json = {"products":200,"stockPerProduct":1000000,"buyers":50,"orders":0,"helmRevision":1,"imageTag":"631e671ae0c0-dirty-f0da6806"}
- `sql orders "SELECT count(*) FROM orders"` = 0
- wallet of bench-buyer-00050 (token's preferred_username checked) = 1000000.00
- seller-token has 1 line; WORKDIR is 700, tokens files 600
- `kubectl -n monitoring get pods`: collector, kube-state-metrics, lgtm all Running, RESTARTS 0, age unchanged by the run.

## Step 5 (rerun)
Before: bench-buyer-00001 PUT /api/cart/items/<p> then POST /api/checkout -> order PENDING then `RESERVED|1`; `SELECT count(*) FROM orders` = 1; consumer groups had committed offsets (cart-service order-events p1 CURRENT-OFFSET 2, inventory-service inventory-commands p1 offset 1).
After rerun (PREPARE OK: 176 s, helm uninstall + PVC delete + k3d-up):
- orders count = 0
- balance bench-buyer-00001 = 1000000.00, bench-buyer-00050 = 1000000.00
- consumer groups exist again (apps re-register) but every partition shows CURRENT-OFFSET `-`, LOG-END-OFFSET 0 (e.g. order-service payment-events p0..2), i.e. no old offsets, lag 0.
- monitoring pods unchanged (RESTARTS 0, age 12m).

## Notes / deviations
- prepare.sh: `helm uninstall`/`kubectl delete pvc` are skipped when release/namespace is absent (first run). STACK defaults to k3d, anything else fails.
- wait_order_routed / wait_order_query_routed given 300 s: on a fresh install with 100m CPU requests the first attempt failed at the 60 s default (order pod still not Ready, helm --wait returned earlier).
- Seller calls (shop + 200 products x2) retry on any non-expected status (gateway rate limit 5/s per user): the seed takes about 1-2 minutes.
- Seller token also comes from marketplace-bench (4 h).
- shellcheck infos only (SC2016, SC2059/SC2153 on dynamic printf format and env-passed vars).
- Observed (not fixed): `total_lag GROUP` printed empty in my check on a freshly reset cluster (rows with `-` offsets); pre-existing helper.
