# Task 1 report

Versions (for README, Task 8): k3d v5.9.0 (installed to ~/.local/bin), kubectl client v1.37.4, helm v4.3.3 (Helm 4, not 3).
k3s image pinned: rancher/k3s:v1.35.5-k3s1 (k3d 5.9.0 default). Runner: 4 CPU, 15G RAM.

Verified on a real cluster (k3d-up.sh --skip-build, ~22s to create, all pods Ready in ~60s):
- all 5 infra pods Ready; 8 databases; issuer = http://localhost:8180/realms/marketplace; redis PONG; kafka-0 KAFKA_PORT count 0;
  kafka-topics via localhost:9094 inside pod ok; host localhost:8025 -> 200, 5432 open.
- Step 7: with compose mailpit up, k3d-up.sh exit 1 "port 8025 is in use ..." (also 1025), no cluster created.
- k3d-down.sh deletes cluster and is idempotent. Cluster left deleted; compose mailpit stopped (container left stopped, not removed).
- marketplace.waitFor rendered correctly via a throwaway template (not committed; first used in Task 2).

Notes / deviations:
- Services: kafka (ClusterIP 9092) + kafka-external (LB 9094); keycloak (ClusterIP 8080) + keycloak-external (LB 8180->8080), because two LB Services on host port 8080 (gateway) would conflict in k3s servicelb. postgres/redis/mailpit are single LB Services. Also postgres-headless, redis-headless, kafka-headless.
- Postgres readiness uses pg_isready -h 127.0.0.1 (TCP) instead of the socket: the entrypoint's temporary init server only listens on the socket, so the compose check can pass before init finishes.
- Kafka pod has fsGroup 1000; postgres-init ConfigMap defaultMode 0755.
- k3d-up.sh port check also reports every busy port (8025 and 1025), exit 1. Step 5 build loop is written but untested (skip-build only); it passes --set imageTag=<tag> to helm (Task 2 values must read .Values.imageTag). Checks `ss -ltn`.
- Postgres has no database-password Secret: plain env from values, as in compose.
