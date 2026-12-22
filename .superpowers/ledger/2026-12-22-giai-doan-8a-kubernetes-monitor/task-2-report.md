# Task 2 report
Status: DONE_WITH_CONCERNS. Commit: feat(k8s): deploy the eleven apps from one chart template.
- Added templates/app.yaml, apps map in values.yaml (generated from `docker compose config`), imageTag/appCpuRequest values, scripts/check-chart-env.sh, `--wait --timeout 15m` in k3d-up.sh (build/import and imageTag already existed from Task 1).
- check-chart-env.sh: FAIL with empty apps; OK (11 apps) after; drift check with FOO on catalog exits 1 with "catalog: only in compose: FOO"; compose.yaml reverted.
- Cluster: all 16 pods Running 1/1; localhost:8084 readiness UP. Cluster left running.
- Found: wallet-provider ApiKeyFilter returned 401 for /actuator/health/liveness|readiness (only exact /actuator/health was open), so probes failed. Fixed by allowing those two exact paths in the filter; WalletApiTests pass.
- Deviation: `env | grep -c 'tcp://'` gives 2 (KUBERNETES_PORT, KUBERNETES_PORT_443_TCP, always injected by k8s, not service links). REDIS_PORT count is 0.
- First deploy hit "pull QPS exceeded" on busybox once; kubelet retried fine.
