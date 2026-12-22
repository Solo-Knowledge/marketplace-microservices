### Task 2: Template app và kiểm tra biến môi trường

**Files:**
- Create: `deploy/helm/marketplace/templates/app.yaml`, `scripts/check-chart-env.sh`
- Modify: `deploy/helm/marketplace/values.yaml`, `scripts/k3d-up.sh` (bước build và import)

**Interfaces:**
- Consumes: `marketplace.waitFor`, ConfigMap của Task 1.
- Produces:
  - Map `apps` trong values, khoá là tên service trong Compose. Mỗi phần tử: `module`, `port`, `expose` (bool), `replicas`, `resources`, `hpa {enabled, minReplicas, maxReplicas, cpuUtilization}`, `waitFor` (danh sách `host:port`), `env` (map), `secretEnv` (map).
  - `hpa.enabled: false` cho mọi app, riêng `inventory` có `minReplicas: 1, maxReplicas: 3, cpuUtilization: 70`. Comment trong values ghi rằng các consumer Kafka không nhanh thêm khi có hơn 3 replica, vì topic chỉ có 3 partition.
  - Khi `hpa.enabled`, Deployment không đặt `replicas`, để HPA giữ số replica.
  - `check-chart-env.sh` thoát 0 khi tên biến của từng app khớp nhau, thoát 1 và in `<app>: only in compose: … / only in chart: …` khi lệch.

- [ ] **Step 1: Viết `check-chart-env.sh`.**
  - Phía Compose: tên biến của từng app lấy từ `docker compose config --format json` (anchor `x-telemetry` đã được bung).
  - Phía chart: tên biến lấy từ `helm template deploy/helm/marketplace`. Chuyển YAML sang JSON bằng `yq` (dùng image `mikefarah/yq:4` nếu máy không có), chỉ lấy container chính của Deployment, bỏ init container.
  - Bỏ qua những biến chỉ chart có: `POD_NAME`, `OTEL_RESOURCE_ATTRIBUTES`, `MANAGEMENT_ENDPOINT_HEALTH_PROBES_ENABLED`.
  - Không có `helm` thì dùng image `alpine/helm` (ghim một bản 3.x).
- [ ] **Step 2: Chạy nó.** Kỳ vọng: FAIL, vì `apps` còn rỗng (mỗi app báo `only in compose`).
- [ ] **Step 3: Viết `templates/app.yaml`.** Mỗi app gồm:
  - **Deployment**: `enableServiceLinks: false`. Init container chờ phụ thuộc, lấy theo `depends_on: condition: service_healthy` của Compose; `service_started` thì bỏ qua.
  - **Biến môi trường**: `env` của app, cộng `secretEnv` qua `secretKeyRef` vào Secret `<app>-secrets`. Thêm `POD_NAME` (downward API), `OTEL_RESOURCE_ATTRIBUTES=service.instance.id=$(POD_NAME)` và `MANAGEMENT_ENDPOINT_HEALTH_PROBES_ENABLED=true`.
  - **Probe**: `startupProbe` gọi `/actuator/health/liveness`, `periodSeconds: 5`, `failureThreshold: 60`. `livenessProbe` gọi `/actuator/health/liveness`. `readinessProbe` gọi `/actuator/health/readiness`.
  - **Service**: `LoadBalancer` nếu `expose`, ngược lại `ClusterIP`. Cổng bằng `port`.
  - **HPA** `autoscaling/v2` theo CPU, chỉ tạo khi `hpa.enabled`.
- [ ] **Step 4: Điền `apps` cho mười một app.**
  - Lấy từ `compose.yaml`: `module` (build arg `MODULE`), cổng, `mem_limit`, biến môi trường. Giá trị `${X:-d}` trở thành `d`; mật khẩu và khoá vào `secretEnv`.
  - Riêng `OTLP_URL` đổi thành `http://lgtm.monitoring:4318`, và `TELEMETRY_ENABLED` thành `"true"`.
  - Mọi app có `expose: true`, vì Compose mở cổng của tất cả.
  - Thêm vào `k3d-up.sh`: build `docker build --build-arg MODULE=<module> -t marketplace/<module>:<tag> .` cho mười một module, rồi `k3d image import -c marketplace`. Truyền `--set image.tag=<tag>` cho helm, với `--wait --timeout 15m`.
- [ ] **Step 5: Kiểm tra.**
  - `scripts/check-chart-env.sh` → `CHART ENV OK: 11 apps`.
  - `scripts/k3d-up.sh` → mọi pod `Ready`.
  - `curl -fsS localhost:8084/actuator/health/readiness | jq -r .status` → `UP`.
  - Không pod nào có `REDIS_PORT=tcp`: `kubectl -n marketplace exec deploy/gateway -- env | grep -c 'tcp://'` → `0`.
- [ ] **Step 6: Kiểm tra lần lệch.** Thêm tạm `FOO: bar` vào `environment` của `catalog` trong `compose.yaml`, chạy `check-chart-env.sh`. Kỳ vọng: thoát 1 với `catalog: only in compose: FOO`. Bỏ dòng thêm tạm.
- [ ] **Step 7: Commit** `feat(k8s): deploy the eleven apps from one chart template`.

