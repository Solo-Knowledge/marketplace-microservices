# Task 8 report
Status: DONE. Commits: 6be71ae `ci: lint the Helm charts` (job `chart`: helm lint + check-chart-env.sh; no paths filter change needed, workflow uses paths-ignore and deploy/** is not ignored); b12728e `docs: phase 8a, the system on k3d with a realtime dashboard`.

Docs: README (new section "Chạy trên Kubernetes (k3d)" with versions, STACK=k3d script list, screenshot; dashboard "Hệ thống" under Quan sát hệ thống; status line), development.md (env var checklist + values.yaml/PORTS in new-service list), troubleshooting.md (k3d section), architecture.md (two namespaces, telemetry path), journal (8a summary, decisions, K4 (c) 11 s, Giới hạn đã biết, Cần người kiểm tra), general design section 9 -> 🟨, 8a spec -> "đã triển khai".

Final checks (runner 4 CPU, 15 GB):
- actionlint 1.7.12: clean. helm lint: 2 charts, 0 failed. check-chart-env: OK (11 apps).
- ./mvnw -B verify: BUILD SUCCESS (EXIT=0).
- Compose (k3d stopped first, up -d --build with 2s shipping delays): seed OK, smoke.sh SMOKE OK.
- Compose stopped, fresh k3d-up.sh (cluster deleted before): 3m34.7s, all pods Running; STACK=k3d seed, smoke.sh SMOKE OK, check-dashboards.sh OK 50 queries, check-monitor-k3d.sh OK (restart 12 s, OOM 10 s).
State at end: k3d cluster running (default values); Compose containers stopped (not removed, no down -v).
Concerns: dashboard appearance and web UI on k3d unverified (stated in journal); a minor Helm 4-only test; Surefire printed "kill self fork JVM" ERROR line in one module but build succeeded.
