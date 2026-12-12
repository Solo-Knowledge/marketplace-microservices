# Task 6 report

Status: DONE_WITH_CONCERNS. Real stack run (docker 29.4.2, 8 GB runner).

Results (excerpts):
- up -d --build: ~3m50s from clean. Cart service /actuator/health UP.
- seed-demo.sh: SEED OK (see concern 3). smoke.sh: ... "A replayed checkout returns the same orders" / SMOKE OK
- k6-duplicate-replay.sh: "# cart of buyer1 / [{"productId":"ca1f6b7e-...","quantity":1}]", "Group cart-service replayed everything: offset 70 of 70, lag 0", "Snapshots are identical", K6 OK
- demo-outage-recovery.sh: "3 monolith down: paid and confirmed, checkout 503 ..." "4 order service down: catalog and cart 200 ..." DEMO OK
- docker compose down -v at the end.

Deviations / findings:
1. redis/users.acl: added `+info` to the cart user. With `-@dangerous` the cart service health went DOWN
   ("NOPERM User cart has no permissions to run the 'info' command": Spring's Redis health indicator runs INFO), so
   smoke could not pass. The plan's ACL line differs by this one token; a comment in the file says why.
   Alternative: disable the redis health indicator in cart-service.
2. k6 script total_lag/offsets: on a fresh stack an empty partition (payment-commands p1) has CURRENT-OFFSET "-" and
   LOG-END 0, so the group lag read "none" and the script failed "payment-service still has lag before the snapshot".
   Now an empty partition without a committed offset counts as lag 0. (Pre-existing weakness, exposed by the fresh stack.)
3. seed-demo.sh right after `up -d` failed once with 503 from inventory (only waits for gateway/monolith/wallet); a rerun
   succeeded. Not changed.
Other: Redis tag redis:8.12.2-alpine, same as TestcontainersConfiguration. CART_CLIENT_SECRET is not passed in compose
(inventory's secret is not either; the app default is used). Gateway also depends_on cart (service_started).
