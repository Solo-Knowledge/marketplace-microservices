# Task 6 report: stack, scripts, rebuild script

Status: DONE. Commit `8a46637 feat(order-query): run it in the stack, with a rebuild script` on `phase-7a`. No fix commits were needed: tasks 1-5 behaved correctly on the stack.

## Changes

- `compose.yaml`: `order-query` service (follows the `shipping` pattern: depends on postgres and kafka, `SPRING_DATASOURCE_URL=jdbc:postgresql://postgres:5432/order_query`, `ORDER_QUERY_DB_PASSWORD`, `KAFKA_BOOTSTRAP_SERVERS`, `KEYCLOAK_JWKS`, telemetry anchor, 384m, `8090:8090`). Gateway gets `ORDER_QUERY_URL: http://order-query:8090`, `GATEWAY_ORDER_QUERY_TIMEOUT: ${GATEWAY_ORDER_QUERY_TIMEOUT:-2s}` and `depends_on: order-query`. Postgres gets `ORDER_QUERY_DB_PASSWORD`.
- `postgres/init/01-databases.sh`: `create_database order_query "${ORDER_QUERY_DB_PASSWORD:-order_query}"`. `.env.example`: `ORDER_QUERY_DB_PASSWORD=change-me`.
- `scripts/lib.sh`: `wait_order_routed` now probes `POST /api/orders/0000…/cancel` until 404; new `wait_order_query_routed` (GET `/api/orders` until 200); `sql DATABASE QUERY`, `KAFKA_BIN`, `total_lag`, `offsets` moved here from K6. K2's identical `sql` removed; K3's one-argument `sql` kept.
- K1, K2, K4, `demo-payment-timeout.sh`: call both wait functions. The single post-pay reads (K4 twice, demo-payment-timeout once) became `wait_status … PAYING`. `trace-order.sh`: `order-query-service` added to `EXPECTED_SERVICES`.
- `smoke.sh`: 13th argument `ORDER_QUERY_URL`, waited for. After A is DELIVERED it checks the buyer's list (`?size=100`) and `GET /api/seller/shops/$shop_a/orders?status=DELIVERED` both contain A, and that seller2 gets `totalElements == 0`.
- `demo-outage-recovery.sh`: part 1 expects `404` on GET plus `PENDING` via `sql orders`; part 4 checks the buyer list, the `$paid_order` detail and the seller list (shop taken from the detail) all answer 200 with order stopped. K6: group `order-query-service` (`order-events`), stop/start/health with the others, snapshot of `order_query` `orders` (incl. `paid_at`, `search_text`), `order_lines`, `order_timeline`.
- New `scripts/rebuild-order-query.sh` (steps 1-6 of the brief). Additional rule: an order is only compared if its version in `orders` is unchanged between the two snapshots **and** the read model already had that version before the rebuild. Without the second condition, an order still waiting in the outbox during step 1 would cause a false failure.

Static: `bash -n` passes on every script; `shellcheck -x` (excluding the SC1091/SC2034/SC2016/SC2148 noise already present in the repo) finds nothing in the changed scripts.

## Step 6: fresh stack (project mp7a, runner 4 CPU / 15 GB)

There was no other stack running and the ports were free. Images were built with `docker compose build` from the same tree (exit 0); then `SHIPPING_DISPATCH_DELAY=2s SHIPPING_DELIVERY_DELAY=2s docker compose up -d` started all 14 containers.

- `smoke.sh`:
  ```
  The buyer's list and the seller's list both show the delivered order, to no other seller
  ...
  SMOKE OK
  ```
- `rebuild-order-query.sh`:
  ```
  Before: 5 orders in the read model, order-events ends at 22
  REBUILD OK: 22 messages in 11s (2/s), 5 orders compared, 0 changed meanwhile
  ```
  The rate counts from `docker compose start` and so is dominated by JVM startup (~10 s). It is not a throughput number.
- Negative check (`processed_messages` temporarily removed from `TRUNCATE`; file restored afterwards, `grep` confirmed): every replayed message was skipped as a duplicate. The diff showed all rows of the 3 tables removed, and the status comparison failed:
  ```
  --- order service (id, status, version)
  +++ read model (order_id, status, version)
  -291a080d-…|DELIVERED|6
  ...
  REBUILD FAILED: the rebuilt read model differs (diff above)
  EXIT 1
  ```
  The next run started from that emptied model and printed `REBUILD FAILED: no order to compare`. This is correct: no order had a "before" at the right version. Its replay rebuilt the model, and the run after it gave `REBUILD OK: 22 messages in 11s (2/s), 5 orders compared, 0 changed meanwhile`.
- `k6-duplicate-replay.sh`:
  ```
  Group order-query-service replayed everything: offset 48 of 48, lag 0 (was at 48 before the reset)
  Replay finished 147s into the script, 74s after the start
  Snapshots are identical
  K6 OK
  ```
  The snapshot contains the `order-query: orders/order_lines/order_timeline` sections.
- `demo-outage-recovery.sh`:
  ```
  Still PENDING in the order service after 5 s; GET answers 404 (the read model has not heard of it)
  Part 1 OK: order RESERVED 4s after Kafka start, topics still there
  Part 2 OK: order RESERVED 87s after the order service start
  The buyer's list, order 9fccdd94-… and the seller's list answered 200 (order-query)
  DEMO OK
  ```

## Step 7: upgrade without data loss (mp7a)

Steps: stop `order-query`; `DROP DATABASE order_query`, `DROP USER order_query`; reset the group to earliest (both partitions at 0); run the README command (`CREATE USER … CREATE DATABASE …`); then `docker compose up -d --build` (exit 0).

```
before: {"totalElements":8,"ids":["9fccdd94","287af8fd","603883bd","533b7456","1cc6fb84","1d8965ea","102518b6","7584db70"]}
orders (source) total: 13
offsets: 57 57 0
after:  {"totalElements":8,"ids":["9fccdd94","287af8fd","603883bd","533b7456","1cc6fb84","1d8965ea","102518b6","7584db70"]}
read model total: 13
```
`GET /api/orders` for buyer1 lists the same old orders again, and the read model holds all 13 orders of the source database.

## Concerns

- Demo part 2 took 87 s. This matches the known D4 behaviour (order consumer session timeout, 45 s; 89 s seen in 5c, see the phase 6 journal). Task 6 did not cause it.
- The comment in `postgres/init/01-databases.sh` still says to run `docker compose down -v` after an upgrade that adds a database. The upgrade command from Step 7 belongs in the README (task 7?); I did not change that comment.
- The rebuild rate `n/s` includes startup time (see above). If the README is meant to quote a replay rate, this needs a larger topic or a different starting point for the timer.
- The mp7a stack is still running (no `down -v`).
