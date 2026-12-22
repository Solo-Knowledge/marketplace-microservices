# Task 7 report
Status: DONE_WITH_CONCERNS. Commit 43d3452 (feat(k8s): sample benchmark values and the measured memory budget).
Files: deploy/helm/marketplace/values-bench-example.yaml, docs/journal/phase-8-kubernetes-and-benchmark.md (all numbers and conditions there).
Findings:
- Default 200m app CPU request: catalog replica 2 Pending (Insufficient cpu), helm --wait failed (revision 3). Added appCpuRequest: 150m in the example file only; then catalog readyReplicas=2, HPA 24%/70%.
- limits.cpu "1" is ignored: template renders only resources.memory (template untouched per brief).
- HPA panel metric names in system.json are correct (kube_horizontalpodautoscaler_status_{current,desired}_replicas have data); no change.
- helm rollback 2 + smoke: SMOKE OK. check-dashboards STACK=k3d: first run failed on orders.json "Checkout mỗi giây" (no traffic in 1m window), rerun after smoke: OK 50 queries.
- k3d-up.sh: fresh 3m34.7s (Maven + Docker layer cache present, new tag so images rebuilt), rerun 29.5s.
- RAM after smoke: node container 7.155 GiB, pods total 5412 Mi, marketplace 4411, monitoring 955, kube-system 46.
- Had to docker stop a lingering Compose toxiproxy container (port 8474) before k3d-up.
Cluster left running (default values, revision 5).
