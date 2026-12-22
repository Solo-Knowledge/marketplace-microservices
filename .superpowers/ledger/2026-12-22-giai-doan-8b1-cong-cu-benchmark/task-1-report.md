# Task 1 report

Status: DONE. Commit 631e671 `feat(k8s): CPU limits and the two benchmark layers`.

- Step 2 (red): with the changes stashed the chart test failed (layer files missing, no limits.cpu, override ignored).
- Step 4: `chart_test.sh` prints `CHART TESTS OK: 78 checks`; `helm lint` 0 failed; `check-chart-env.sh` `CHART ENV OK: 11 apps`.
- Step 5 (k3d up with `--set appCpuRequest=100m`; k3d v5.9.0, kubectl v1.35.5, helm v3.19.0 installed in ~/.local/bin):
  - marketplace-bench token for buyer1: exp-iat = 14400, GET /api/cart via gateway = 200.
  - marketplace-cli token: exp-iat = 1800, GET /api/cart = 200.
  - Both tokens have aud null; no client-scope change needed (the new client has the same default scopes as marketplace-cli). Realm accessTokenLifespan (1800) untouched.
- Step 6 finding for the journal (Task 8): with layer 1 applied (helm revision 2), `STACK=k3d bash scripts/smoke.sh` = SMOKE OK, and Prometheus (localhost:9090) HAS `container_cpu_cfs_throttled_periods_total` and `container_cpu_cfs_periods_total` for namespace `marketplace` (11 series each, one per app container that has a limit; the query `rate(throttled)/rate(periods)` by pod returned 0 right after smoke). Conditions: 4-CPU runner, appCpuRequest=100m, limit 1000m, 1 replica each, right after smoke.sh only (no load test, so no real throttling measured).
  - system.json panel "CPU bị throttle" now uses `sum by (pod) (rate(throttled_periods)) / sum by (pod) (rate(periods))` with its description updated (observability/dashboards-k8s/system.json). Not re-applied to the running cluster's Grafana ConfigMap; I did not check the panel renders.
  - `helm rollback` to the previous revision, then smoke: SMOKE OK.
- Docs: README (CPU limit paragraph, layer files, dashboard description) updated; the journal phase 8 got two correction notes (history kept) pointing from values-bench-example.yaml to the two layer files. docs/guides had no reference. Old plan documents under docs/superpowers/plans still mention the deleted file (history, left alone).
- k3d cluster `marketplace` left running (release at the default values, revision 3 after rollback, appCpuRequest=100m from k3d-up). Tools in ~/.local/bin; add to PATH.
