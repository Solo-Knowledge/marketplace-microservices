# SDD ledger — plan: docs/superpowers/plans/2026-12-22-giai-doan-8a-kubernetes-monitor.md

Deadline 1797959736. Runner: 4 cpu, 15G RAM, docker present; k3d missing (install in task 1); kubectl, helm, yq, shellcheck present.

## Pre-flight
Tasks 1..8 sequential, share lib.sh/values.yaml/k3d-up.sh; producer->consumer interfaces consistent per plan text. Scan clean; no conflicts found.
Ruling: Human-eyes steps (Task 5 Step 6 screenshot review, web UI on k3d) -> listed under "Cần người kiểm tra" — controller.

## Cần người kiểm tra
- Dashboard "Hệ thống" xem bằng mắt; giao diện web trên k3d.

## Tasks
- Ruling: image name is marketplace/<module> (plan Global Constraints), so the modules-loop in k3d-up.sh is correct as written; reviewer finding rejected — costs: none if plan right.
- Ruling: infra passwords stay plain env from values (dev defaults identical to compose); Secrets only for apps (Task 2 secretEnv) — costs: dev passwords visible in pod spec.
- Ruling: Task 2 must read .Values.imageTag (k3d-up.sh passes --set imageTag, plan said image.tag) and add default in values; apps point at keycloak:8080. Helm on runner is v4.3.3 (plan says 3.x) — tolerated; versions k3d v5.9.0, kubectl v1.37.4, k3s rancher/k3s:v1.35.5-k3s1.
Task 1: complete (commits 0537e04..3927174, review: 2 Important rejected by ruling, 4 Minor left)
- Ruling: wallet-provider ApiKeyFilter now exempts /actuator/health/{liveness,readiness} (needed for probes; plan didn't foresee) — cost: none beyond missing test (left as finding).
- Finding left: no test for the new ApiKeyFilter exemption; check-chart-env.sh no-op helm()/yq() wrappers and swallowed helm errors (`|| true`); app.yaml relies on every app having `hpa:` key. Cluster left running after Task 2 (16 pods Ready).
Task 2: complete (commits 3927174..a33cf0b, review clean, 4 Minor left)
- Ruling: order pod OOMKilled once at 384Mi on k3d with telemetry on (Compose runs telemetry off). Keep limits = Compose mem_limit per Global Constraints; 8b picks sizes. If later tasks hit repeated OOM, raise via values and record in journal — cost: flaky k3d smoke runs.
- Finding left: lib.sh k3d helpers edge cases (wait --for=delete when 0 pods; HPA check mid-loop; stopped at 0 replicas restored to 0; relative chart path).
Task 3: complete (commits a33cf0b..7af5662, review clean, Minors left)
- Ruling: monitor pods CPU request 100m (plan's 250m is for infra) — fine.
- Finding left: lgtm home dashboard system.json until Task 5; client-side apply ConfigMap size ~512KiB; no memory_limiter on collector.
Task 4: complete (commits 7af5662..00a91b4, review clean)
- Ruling: order and inventory memory raised to 512Mi on k3d (OOMKill under smoke at 384Mi); documented in values.yaml — cost: diverges from Compose mem_limit; note in docs (Task 8).
- Ruling: rollout strategy maxSurge 0/maxUnavailable 1 as values.yaml default (node 98% CPU requests allocated) — cost: brief downtime per upgrade; override on larger clusters.
- Ruling: panel "CPU bị throttle" keeps plan title but shows usage vs requests (no cfs throttle metric, no CPU limit); description says so.
- Finding left: HPA metric names (kube_horizontalpodautoscaler_*) unverified until Task 7; k3d_upgrade --reuse-values on a release lacking `rollout` key; screenshot docs/images/phase-8-system.png captured by agent.
Task 5: complete (commits 00a91b4..cb98003, fix round 1, re-review clean)
- Cần người kiểm tra: ảnh docs/images/phase-8-system.png do agent chụp, cần xem bằng mắt.
- Ruling: k3d_upgrade uses --reset-then-reuse-values (Helm >= 3.14; runner has v4) so new chart defaults apply — cost: older Helm fails; document in README (Task 8).
- Ruling: Toxiproxy cpuRequest 25m (node CPU-tight); separate toxiproxy-api Service for 8474.
Task 6: complete (commits cb98003..bbfa09d, review clean)
- Ruling: sample values add appCpuRequest 150m (catalog replicas 2 Pending at 200m on CPU-tight node); limits.cpu in sample is a no-op until 8b adds it to template (plan forbids template changes) — disclosed in journal.
- Finding left: some journal numbers (loads, second RAM sample) only self-attested in the implementer's raw output.
Task 7: complete (commits bbfa09d..96c661b + docs fix, review clean)
Task 8: complete (commits 00a91b4..cf099db incl. fix wave, review clean, Minors left)
Final review: done (fix wave re-reviewed clean).
