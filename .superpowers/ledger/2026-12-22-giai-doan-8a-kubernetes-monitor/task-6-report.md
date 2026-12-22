# Task 6 report
Status: DONE. Commit: feat(scripts): run K4 and K6 on k3d.

Changes: chart templates/toxiproxy.yaml (Deployment, Service toxiproxy 18082/18085, Service toxiproxy-api LoadBalancer 8474; uses the ConfigMap toxiproxy-config that k3d-up.sh already creates), values chaos.* (enabled false, cpuRequest 25m, env overrides merged in app.yaml), chaos_up on k3d, K4 (+ part c), K6.

Deviations/fixes:
- k3d_upgrade used --reuse-values, which does not pick up new chart defaults (chaos.* was nil). Now --reset-then-reuse-values.
- Toxiproxy cpu request is 25m (chaos.cpuRequest): node had ~50m free, 250m left it Pending.
- lib.sh edge cases (wait --for=delete with no pod, stop recording 0 replicas) were not hit.

Verification (k3d, 4 CPU): K4 OK incl. (c) "recovered 11 s after the pod was deleted"; (a) 4 s, (b) 5 s. K6 OK. helm values identical and replicas identical to before after K4, K6 and the interrupted run. Interrupt (timeout -s INT 45, during (a)): values same, payment replicas 1, toxiproxy removed. Compose (k3d-down, docker compose start): K4 OK, K6 OK (a 11 s, b 4 s). Compose stopped at the end; no k3d cluster is running (recreate with scripts/k3d-up.sh).
Note: helm history grew (rollbacks); a first K4 attempt with the earlier template failed and was rolled back.
