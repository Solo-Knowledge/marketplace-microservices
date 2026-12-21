# Task 5 report

Changes: scripts/smoke.sh (product A renamed "Áo dài lụa"; timeline, search, summary checks), scripts/rebuild-order-query.sh
(REPLAY_TIMEOUT env, `Replay alone` line from processed_messages), observability/dashboards/orders.json (panel id 15,
stat "Read model: message chưa đọc"; Consumer lag and DLT panels narrowed to w9 so it fits in the same row),
compose.yaml + .env.example + application.yml (ORDER_QUERY_CONSUMERS -> spring.kafka.listener.concurrency, default 1).

Step 4 (project mp7b, SHIPPING_*_DELAY=2s, TELEMETRY_ENABLED=true, --profile observability), all run on this machine:
- docker compose build: exit 0
- bash scripts/smoke.sh: `SMOKE OK`
- bash scripts/check-dashboards.sh: `DASHBOARDS OK: 32 queries`
- bash scripts/rebuild-order-query.sh (consumers=1):
  `Replay alone: 22 messages in 0.18s (119/s), consumers=1`
  `REBUILD OK: 22 messages in 12s (1/s), 5 orders compared, 0 changed meanwhile`
- ORDER_QUERY_CONSUMERS=3 docker compose up -d order-query, then rebuild:
  `Replay alone: 22 messages in 0.11s (197/s), consumers=3`
  `REBUILD OK: 22 messages in 15s (1/s), 5 orders compared, 0 changed meanwhile`
- bash scripts/k6-duplicate-replay.sh: `K6 OK`

Caveat: only 22 messages, so the replay rates are tiny-sample and not a real throughput measurement (unmeasured at scale).
The "consumers" value is read from the container env (printenv ORDER_QUERY_CONSUMERS), default 1.

README (Task 7) should mention: ORDER_QUERY_CONSUMERS (default 1, max useful 3 = partitions of order-events), REPLAY_TIMEOUT
(default 600) for rebuild-order-query.sh, and the `Replay alone` line (measured from processed_messages after TRUNCATE, excludes JVM
start; prints n/a when span is 0), plus the new dashboard panel.
Stack mp7b left RUNNING; order-query currently runs with ORDER_QUERY_CONSUMERS=3.
