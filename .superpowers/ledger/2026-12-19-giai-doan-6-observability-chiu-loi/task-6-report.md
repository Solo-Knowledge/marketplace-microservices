# Task 6 report: two dashboards

Status: DONE_WITH_CONCERNS
Commit: 636cddf feat: dashboards for orders and services, with SLOs; check-dashboards.sh runs every query

## Files
- observability/dashboards.yaml: provider `marketplace`, folder "Marketplace", path /otel-lgtm/marketplace-dashboards, allowUiUpdates false
- observability/dashboards/orders.json: uid `orders`, "Đơn hàng và Saga", 15 panels, 20 queries
- observability/dashboards/services.json: uid `services`, "Service", variable `$service` (label_values(http_server_requests_seconds_count, service_name), multi, All = `.*`), 9 panels, 11 queries
- scripts/check-dashboards.sh: goes through every `targets[].expr` at every nesting level (`jq '.. | objects | select(has("targets"))'`, so panels inside collapsed rows are included), swaps `$__rate_interval` for 1m and `$service` for `.*`, calls /api/v1/query, and fails with "<file> / <panel title>" when a query is rejected or returns no series. It also fails when a file is missing or is not valid JSON.
- compose.yaml (lgtm): `GF_DASHBOARDS_DEFAULT_HOME_DASHBOARD_PATH=/otel-lgtm/marketplace-dashboards/orders.json`, plus two read-only mounts (the provisioning yaml goes to .../provisioning/dashboards/marketplace.yaml).
- No pom change: the Resilience4j metrics were already exported.

## Step 1: metric names read from Prometheus
Read after `TELEMETRY_ENABLED=true docker compose --profile observability up -d --build` and `smoke.sh` (SMOKE OK). The `__name__` list had 408 names. The ones the dashboards use:
- http_server_requests_seconds_{bucket,count,sum}. Labels: service_name, uri, method, status, outcome. Has a le="0.25" bucket (from the SLO setting).
- hikaricp_connections_{active,pending,max} (label pool)
- tomcat_threads_{busy,config_max}
- kafka_consumer_fetch_manager_records_lag (labels topic, partition, client_id)
- resilience4j_circuitbreaker_state. Labels: name, state ∈ {closed, open, half_open, forced_open, disabled, metrics_only}, one 0/1 series per state. Present for the gateway (catalog, cart, inventory, order) and for order-service (inventory, catalog, cart).
- resilience4j_circuitbreaker_not_permitted_calls_total
- jvm_memory_used_bytes, jvm_memory_max_bytes (area="heap"; max > 0 for every heap pool), jvm_gc_pause_seconds_sum
- marketplace_order_events_total{type}, marketplace_order_reservation_seconds_{bucket,count} (has a le="1" bucket), marketplace_orders_waiting{status}, marketplace_payments_open{status}, marketplace_outbox_unsent, marketplace_outbox_oldest_age_seconds
- marketplace_dead_letters_total{topic}: missing after smoke because it had never incremented. I produced one non-JSON message on `inventory-commands` (not the forever-retained `order-events`). Inventory dead-lettered it and `marketplace_dead_letters_total{service_name="inventory-service",topic="inventory-commands"} 1` appeared. The panel still uses `or vector(0)`.

## Panels
Orders: 3 SLO stats over 30m, on order-service POST /api/checkout and the reservation timer. Red below 99.5% / 95% / 95%. 5xx uses `(… or vector(0))`. Also: checkout/s by status; checkout p50/p95/p99; events/s by type; waiting orders (PENDING, PAYING); open payment attempts (NEEDS_REVIEW series drawn red) plus a NEEDS_REVIEW stat (red at >= 1); reservation p50/p95/p99; outbox unsent and oldest age by service; consumer lag by service; dead letters by topic (`or vector(0)`).
Services: req/s, 5xx ratio (`or 0 * total` so services with no 5xx show 0), p95. All three exclude /actuator. Then: breaker state-timeline (0 closed / 1 half-open / 2 open incl. forced_open, mapped to đóng / nửa mở / mở); not-permitted calls; Hikari active/pending/max; Tomcat busy/max; heap used vs max; GC seconds per second.

## Verification
- Step 2, before the dashboards existed: `DASHBOARDS FAILED: scripts/../observability/dashboards/orders.json not found` (the message changed later to "is missing or not valid JSON"), exit 1.
- Traffic before the final check: smoke.sh (twice), seed-demo.sh (SEED OK), trace-order.sh (TRACE OK, longest outbox wait 203 ms), one dead-letter message.
- Step 5: `docker compose --profile observability up -d lgtm && bash scripts/smoke.sh && bash scripts/check-dashboards.sh` gave `SMOKE OK`, then `DASHBOARDS OK: 31 queries`.
- Grafana API: /api/search?tag=marketplace lists `orders` "Đơn hàng và Saga" and `services` "Service" in folder Marketplace, with meta.provisioned=true. /api/dashboards/home answers `{"redirectUri":"/d/default-home-dashboard/don-hang-va-saga"}`. A panel query run through Grafana's /api/ds/query with `$__rate_interval` returned status 200 with 1 frame.
- The stack was taken down afterwards (`docker compose --profile observability down`, volumes kept).

## Concerns
- I could not open Grafana in a browser. Layout, colours, the state-timeline value mappings and the Vietnamese text have not been looked at. Only the API and the queries were checked (human check is tracked separately).
- Grafana 13 serves the home page under uid `default-home-dashboard` (a copy loaded from the file path), not under uid `orders`. The provisioned `orders` dashboard also exists. Both come from the same file.
- The SLO stats show "No data" after 30 minutes with no checkout (division by an empty denominator). check-dashboards.sh therefore needs recent traffic, as the brief expects (smoke first).
- With `$service` set to a service that has no breaker (for example catalog-service), the breaker panels are empty. That is correct, but it looks like missing data.
- The Grafana datasource has timeInterval 60s, so in the UI `$__rate_interval` is at least about 4m. The script uses 1m, as the brief says.
- README has no observability section yet (none was added by Tasks 1-5). I did not add one in this task; the plan's docs task should cover the dashboards and check-dashboards.sh.
- The one dead-letter message stays in `inventory-commands-dlt` on the local Kafka volume.
