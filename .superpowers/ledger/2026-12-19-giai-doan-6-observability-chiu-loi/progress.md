# SDD ledger — plan: docs/superpowers/plans/2026-12-19-giai-doan-6-observability-chiu-loi.md

Spec: docs/superpowers/specs/2026-12-19-giai-doan-6-observability-chiu-loi-design.md (reachable)
Deadline for new tasks: epoch 1797661373. Runner: GitHub Actions; docker available.

## Pre-flight scan
| Pair/Task | Finding |
|---|---|
| T1 self | Steps 1-3 already done ([x]); steps 4-7 remain. Consistent. |
| T1→T3 | TraceContexts/Outbox produced by T1, consumed by T3. OK |
| T2→T3 | T2 step 3 runs order-service tests incl. T3 draft code; commit excludes other order files. OK |
| T3→T4 | trace_context column consumed by trace-order.sh. OK |
| T4→T6 | metrics names verified at T6 step1. OK |
| T5,T6 | both modify compose.yaml / gateway pom; different hunks. OK |
| T7/T8 | runner rules (lines 434-439) govern. T8 D3 code only with evidence. |
| T9 | step 7 skipped (workflow). README stays 5/8 if measured only on runner. |
Scan clean; no conflicts requiring rulings.

## Rulings
Task 1: complete (commits 0db9501..894e6bf, review clean; 3 Minor unfixed: import order, 60s retry loop, vacuous-ish untraced assertion)
Ruling: Task 2 test uses @DirtiesContext(AFTER_EACH_TEST_METHOD)+test.fresh-token property instead of BEFORE_EACH — BEFORE_EACH made tests vacuous (stub on stopped server) — cost if wrong: slightly slower tests, none functionally
Task 2: complete (commits 894e6bf..9adf8ee, review clean; 3 Minor unfixed). D1 evidence: old token client waits ~8s (surefire 10.2s/8.5s), test red on old code -> journal 5a suspicion confirmed for token call
Task 3: complete (commits 9adf8ee..039930f, review clean; 3 Minor unfixed; README for new metrics/columns deferred to Task 9)
Ruling: Task 4 replaced `management.tracing.export.enabled` by `management.tracing.export.otlp.enabled` (plan property disables propagation too, so trace_context was NULL with telemetry off and verify failed) — same default and env var — if wrong: export toggle may differ in Boot minor versions; plan text stale
Note: with TELEMETRY_ENABLED=false spans are still created (not exported) — Task 7 on/off cost compares export cost only.
Task 4: fix round 1/5 (1 addressed, 0 open — log flood; commits 43f171d..2b66d56)
Task 4: complete (commits 039930f..2b66d56, review clean after 1 round). Unverified: Grafana link not opened in browser.
Task 4 minor: stack-trace logs for exporter now silenced (broken exporter invisible in logs).
Task 5: complete (commits 2b66d56..be6daf4, review clean; minors: catalog404 test weak, cart Redis 503 not counted, README line ~150 stale -> Task 9). Stack: breaker opens at call 20, recovery 9.3s.
Task 6: complete (commits be6daf4..636cddf, review clean; minors: dead-letter panel blank legend series, NEEDS_REVIEW stat lacks noValue, SLO tiles empty w/o traffic)
## Cần người kiểm tra
- Hai dashboard (orders, services) và một trace trong Grafana http://localhost:3000: layout, màu, chữ tiếng Việt chưa ai nhìn (runner không có trình duyệt). Chạy: TELEMETRY_ENABLED=true docker compose --profile observability up -d --build; bash scripts/seed-demo.sh
- Giao diện web http://localhost:8081 (nợ 4a-5c) và email http://localhost:8025.
- Task 6 side effect: một message không phải JSON nằm trong inventory-commands-dlt trên volume Kafka cục bộ của runner (vô hại, runner bỏ đi).
Task 7: complete (commit 636cddf..4bbf4c1, review clean; 3 runs/side. p95 +8%, p50 +56%, thr -24% đo trên runner 4 cores/15GB). K1 failed first (30k unpaid orders drain; passed after volume reset), K2 failed (latency thresholds + 4/14 503 with order breaker open), K3 failed (requests hung to 10s gateway timeout, cause unknown; no duplicates; solo rerun passed), K4/K5/K6 passed.
Task 7: minor (deferred): journal K5 'đến khi nào' overstated (bar red ~80s past breaker close); '16 lõi' assumption on local machine; K3 hang: Hikari/Tomcat panels for window not checked -> pick up in Task 8 D1/Task 9 journal.
Ruling: Task 7 dashboards: 3 panels use max_over_time($__interval) + check-dashboards.sh handles $__interval (outside brief's file list) — needed so dashboard shows short states — cost: up to one step of lag.
Task 8: fix round 1/5 (3 addressed Important wording, 0 open; commits c78a5e5..80c1ec1)
Task 8: complete (commits 4bbf4c1..80c1ec1, review clean after 1 round). Findings: D3 no evidence on runner (outbox unsent peaked 49 <100), no fix; D1 symptom not seen, token bug fixed+tested; D4 confirmed 5/5 (42.2-43.2s; ~30s session timeout wait); D2 chưa kết luận. Extra: Full GC freezes 9.9-15.8s at container 384MiB limit (swap likely), explains 10s hangs; defaults not changed (proposal only).
Ruling: Task 9 Step 4 — measurements only on runner => spec marks phase 6 'đã xây xong, chờ đo trên máy local', README stays 5/8, commit message must not say "phase 6 complete".
Task 9: complete (commits 80c1ec1..4c78587, final review: 1 Important doc fix + minors fixed in e0e7ee3; final review done)
Final review minors left: Grafana port 3000 published on all interfaces (anonymous admin); cart breaker ignores Redis 503; JWTs in k6 result files; deferred minors from tasks 1-8.
