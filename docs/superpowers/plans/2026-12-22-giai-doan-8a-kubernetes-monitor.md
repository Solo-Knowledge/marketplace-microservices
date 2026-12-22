# Giai đoạn 8a — Hệ thống trên k3d bằng Helm, cùng monitor realtime Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Một lệnh (`scripts/k3d-up.sh`) dựng toàn bộ hệ thống, gồm hạ tầng, mười một app và monitor, trên k3d bằng hai Helm chart. Dashboard "Hệ thống" cho thấy hiện trạng realtime của mọi pod. `smoke.sh`, `trace-order.sh`, `check-dashboards.sh`, K4 và K6 chạy được trên cả Compose và k3d.

**Architecture:**
- Chart `deploy/helm/marketplace` có một template `app` lặp qua map `apps` trong values. Hạ tầng (PostgreSQL, Kafka, Redis, Keycloak, Mailpit, Toxiproxy) mỗi thành phần một template. Tên Service trùng tên service trong Compose, nên phần lớn biến môi trường giữ nguyên giá trị.
- Chart `deploy/helm/monitor` gồm `grafana/otel-lgtm`, `kube-state-metrics`, và một OpenTelemetry Collector scrape `kube-state-metrics` cùng cAdvisor của kubelet rồi đẩy OTLP vào LGTM. Hai chart nằm ở hai namespace `marketplace` và `monitoring`.
- File cấu hình dùng chung với Compose (`postgres/init`, `redis/users.acl`, realm Keycloak, `toxiproxy/toxiproxy.json`, dashboard) không chép vào chart. `k3d-up.sh` tạo ConfigMap từ chính các file đó, vì Helm không đọc được file nằm ngoài thư mục chart.
- `scripts/lib.sh` thêm `STACK=compose|k3d`. Các hàm chạm vào stack (`sql`, Kafka CLI, dừng, chạy lại, đổi cấu hình) gọi `docker compose` hoặc `kubectl`/`helm` tuỳ nền.

**Tech Stack:** k3d 5.x (k3s), Helm 3, kubectl, `grafana/otel-lgtm:0.44.0`, `kube-state-metrics` v2.x, `otel/opentelemetry-collector-contrib`, bash + curl + jq, Docker.

**Spec:** `docs/superpowers/specs/2026-12-22-giai-doan-8a-kubernetes-design.md` (toàn bộ), cùng mục 6 và 7 của `docs/superpowers/specs/2026-12-22-giai-doan-8-monitor-va-benchmark-design.md`. Riêng dashboard "Benchmark" (mục 7.2) để sang 8b: nó cần số liệu của k6, mà cách k6 ghi vào Prometheus chỉ được chốt ở 8b (mục 9.1).

## Global Constraints

- **Mọi pod đặt `enableServiceLinks: false`.** Kubernetes chèn biến `<SERVICE>_PORT=tcp://…` cho từng Service. Gateway đọc `${REDIS_PORT:6379}`, còn image `apache/kafka` đổi mọi biến `KAFKA_*` thành thuộc tính của broker; một Service tên `redis` hay `kafka` sẽ làm hỏng cả hai.
- Tên Service trong namespace `marketplace` trùng tên service trong `compose.yaml`: `postgres`, `redis`, `keycloak`, `kafka`, `gateway`, `catalog`, `cart`, `inventory`, `payment`, `wallet-provider`, `order`, `order-query`, `shipping`, `notification`, `mailpit`, `toxiproxy`, `web`. Monitor là `lgtm` trong namespace `monitoring`.
- Cổng mở ra máy host đúng như `compose.yaml`: `8080`–`8090`, `8180` (Keycloak, targetPort 8080), `5432`, `6379`, `9094`, `8025`, `1025`, `8474` (Toxiproxy, chỉ khi `chaos.enabled`), `3000`, `3200`, `9090`, `4318`. Keycloak giữ thêm cổng 8080 trong cluster, vì các app gọi `http://keycloak:8080`.
- Image giống Compose: `postgres:18-alpine`, `redis:8.12.2-alpine`, `quay.io/keycloak/keycloak:26.8.2`, `apache/kafka:4.4.0`, `axllent/mailpit:v1.27.10`, `ghcr.io/shopify/toxiproxy:2.12.0`, `grafana/otel-lgtm:0.44.0`. App build bằng `Dockerfile` hiện có (`MODULE`), không dùng Buildpacks hay Jib.
- Tên image app là `marketplace/<module>:<tag>`. Tag là `git rev-parse --short=12 HEAD`; nếu cây làm việc có thay đổi chưa commit, thêm `-dirty-` và 8 ký tự đầu của `sha256` tính trên `git diff HEAD`. Không dùng `latest`.
- RAM `requests` = `limits` = `mem_limit` của Compose cho từng container. Giá trị khởi đầu cho những container Compose không đặt limit: PostgreSQL `1Gi`, Toxiproxy `64Mi`, `kube-state-metrics` `128Mi`, collector `256Mi`. CPU chỉ đặt `requests`: app `200m`, hạ tầng `250m`. Không đặt `limits.cpu` (8b chọn).
- Telemetry trên k3d mặc định bật (`TELEMETRY_ENABLED=true`, `OTLP_URL=http://lgtm.monitoring:4318`). Mỗi app có `OTEL_RESOURCE_ATTRIBUTES=service.instance.id=$(POD_NAME)`, lấy `POD_NAME` qua downward API.
- Secret: giá trị dev mặc định giống `${X:-default}` trong `compose.yaml`, đặt trong values và ghi đè được. Không thêm secret nào khác.
- **Compose không đổi hành vi.** Mọi script, khi chạy với `STACK` không đặt, chạy y như trước. `docker compose up` cùng `smoke.sh` trên Compose vẫn xanh.
- **Compose và k3d không chạy cùng lúc** (chung cổng). Trước khi dựng k3d thì `docker compose stop` stack đang chạy, **không bao giờ `down -v`**.
- Tài liệu và tên dashboard viết tiếng Việt. Code, comment, commit viết tiếng Anh. Commit scope là `k8s`, `monitor`, `scripts`.
- Chỉ ghi số đã đo, kèm `nproc`, RAM, load và nơi đo.
- **Chạy trên runner GitHub Actions:** mỗi vòng là một máy mới. Task nào cần cluster thì tự dựng lại bằng `k3d-up.sh`. `k3d`, `kubectl`, `helm` chưa có thì cài bản phát hành chính thức mới nhất vào `~/.local/bin`, rồi ghi phiên bản đã dùng vào README.

## Review Focus

- **Chạy lại `k3d-up.sh` sau khi sửa code, trên cluster đã có dữ liệu.** Kỳ vọng: pod của app đổi sang image mới (tag mới), dữ liệu PostgreSQL còn nguyên. Kiểm tra ở Task 3, Step 6.
- **Stack Compose đang chạy khi gọi `k3d-up.sh`.** Kỳ vọng: dừng ngay, báo đúng cổng bị chiếm, không tạo cluster dở dang. Kiểm tra ở Task 1, Step 7.
- **K4 bị ngắt giữa chừng** (Ctrl-C, hay một bước `fail`). Kỳ vọng: `helm rollback` đưa release về như trước, replica như trước. Kiểm tra ở Task 6, Step 5.
- **Biến do Kubernetes tự chèn** (`KAFKA_PORT`, `REDIS_PORT`). Kỳ vọng: không có trong bất kỳ pod nào. Kiểm tra ở Task 1, Step 6 và Task 2, Step 5.
- **`STACK=k3d` với một script chưa hỗ trợ** (ví dụ `k2-flash-sale.sh`). Kỳ vọng: thoát mã khác 0 với thông báo rõ, trước khi gọi bất kỳ lệnh `docker compose` nào. Kiểm tra ở Task 3, Step 4.

## Cấu trúc file

```
deploy/helm/marketplace/
  Chart.yaml, values.yaml
  values-bench-example.yaml          ví dụ đổi limit/replica/HPA (Task 7)
  templates/_helpers.tpl              nhãn, tên image, đoạn chờ phụ thuộc
  templates/app.yaml                  Deployment + Service + Secret + HPA cho mỗi phần tử của `apps`
  templates/postgres.yaml, kafka.yaml, redis.yaml, keycloak.yaml, mailpit.yaml, toxiproxy.yaml
deploy/helm/monitor/
  Chart.yaml, values.yaml
  templates/lgtm.yaml, kube-state-metrics.yaml, collector.yaml
observability/dashboards-k8s/system.json     dashboard "Hệ thống" (chỉ nạp trên k3d)
scripts/k3d-up.sh, k3d-down.sh, check-chart-env.sh, check-monitor-k3d.sh   (mới)
scripts/lib.sh, smoke.sh, trace-order.sh, check-dashboards.sh, k4-payment-outage.sh, k6-duplicate-replay.sh
scripts/{k1,k2,k3,k5}-*.sh, demo-*.sh, measure-*.sh, pending-to-reserved.sh, rebuild-order-query.sh   (chỉ thêm `require_compose`)
observability/dashboards/orders.json, services.json    (refresh 10s)
.github/workflows/ci.yml                (job `chart`)
docs/journal/phase-8-kubernetes-and-benchmark.md (mới), README.md, docs/guides/*.md, thiết kế tổng mục 9
```

---

### Task 1: Cluster và hạ tầng trên k3d

**Files:**
- Create: `scripts/k3d-up.sh`, `scripts/k3d-down.sh`, `deploy/helm/marketplace/Chart.yaml`, `values.yaml`, `templates/_helpers.tpl`, `templates/{postgres,kafka,redis,keycloak,mailpit}.yaml`

**Interfaces:**
- Produces:
  - `k3d-up.sh [--skip-build]`: tên cluster `marketplace` (biến `K3D_CLUSTER`). Bước 1 kiểm tra công cụ, bước 2 kiểm tra cổng, bước 3 tạo cluster nếu chưa có, bước 4 tạo ConfigMap, bước 5 build và import image, bước 6 `helm upgrade --install`. Thêm tham số helm qua biến `HELM_EXTRA_ARGS`.
  - ConfigMap trong `marketplace`: `postgres-init` (từ `postgres/init/`), `redis-acl` (`redis/users.acl`), `keycloak-realm` (`keycloak/`), `toxiproxy-config` (`toxiproxy/`). Tạo bằng `kubectl create configmap … --from-file … --dry-run=client -o yaml | kubectl apply -f -`.
  - Pod hạ tầng: `postgres-0`, `kafka-0`, `redis-0` (StatefulSet, PVC `local-path`). Keycloak và Mailpit là Deployment.
  - Helper `marketplace.waitFor`: init container `busybox:1.37` chạy `until nc -z -w 2 <host> <port>; do sleep 2; done` cho mỗi `host:port` trong danh sách. Service chỉ dẫn tới pod đã ready, nên TCP mở được nghĩa là phụ thuộc đã khoẻ.

- [ ] **Step 1: Cài công cụ nếu thiếu.** Chạy `k3d version && kubectl version --client && helm version`. Thiếu cái nào thì cài bản chính thức vào `~/.local/bin`. Ghi lại ba phiên bản (dùng ở Task 8).
- [ ] **Step 2: Viết `k3d-up.sh` phần kiểm tra.**
  - Thiếu công cụ thì in `missing: <tool> (see README "Chạy trên Kubernetes")` và thoát 1.
  - Với mỗi cổng ở Global Constraints, nếu cluster chưa tồn tại mà cổng đã bị chiếm (`ss -ltn`), in `port <n> is in use (is the Compose stack running? docker compose stop)` và thoát 1, trước khi tạo gì.
- [ ] **Step 3: Tạo cluster.** `k3d cluster create marketplace --servers 1 --agents 0 --k3s-arg '--disable=traefik@server:0'`, với một `-p "<n>:<n>@loadbalancer"` cho mỗi cổng. Ghim image k3s theo bản mặc định của k3d đã cài, ghi tên vào README. Cluster đã có thì bỏ qua bước này.
- [ ] **Step 4: Template hạ tầng.**
  - Lệnh, biến môi trường và healthcheck chép từ `compose.yaml`. Healthcheck trở thành `readinessProbe` (exec hoặc `httpGet` port 9000 `/health/ready` cho Keycloak).
  - Kafka giữ `KAFKA_ADVERTISED_LISTENERS: INTERNAL://kafka:9092,EXTERNAL://localhost:9094`, có Service headless `kafka-headless` cho StatefulSet. Service mở ra ngoài có `type: LoadBalancer` với cổng bằng cổng host.
  - Mỗi pod đặt `enableServiceLinks: false`.
- [ ] **Step 5: Chạy** `scripts/k3d-up.sh --skip-build` (lúc này chưa có app), rồi `kubectl -n marketplace wait --for=condition=Ready pod --all --timeout=600s`. Kỳ vọng: mọi pod `Ready`.
- [ ] **Step 6: Kiểm tra hạ tầng từ máy host.**
  - `kubectl -n marketplace exec postgres-0 -- psql -U postgres -tAc "SELECT count(*) FROM pg_database WHERE datname IN ('catalog','inventory','payment','orders','wallet','shipping','notification','order_query')"` → `8`.
  - `curl -fsS http://localhost:8180/realms/marketplace/.well-known/openid-configuration | jq -r .issuer` → `http://localhost:8180/realms/marketplace`.
  - `kubectl -n marketplace exec redis-0 -- redis-cli --user healthcheck --pass x --no-auth-warning ping` → `PONG`.
  - `kubectl -n marketplace exec kafka-0 -- env | grep -c '^KAFKA_PORT='` → `0`.
- [ ] **Step 7: Kiểm tra cổng bị chiếm.** `k3d-down.sh`, rồi `docker compose up -d mailpit` và `scripts/k3d-up.sh --skip-build`. Kỳ vọng: thoát 1, báo `port 8025 is in use`, `k3d cluster list` không có `marketplace`. Sau đó `docker compose stop mailpit`.
- [ ] **Step 8: `k3d-down.sh`** xoá cluster (`k3d cluster delete marketplace`). Chạy được cả khi cluster không tồn tại.
- [ ] **Step 9: Commit** `feat(k8s): run the shared infrastructure on k3d`.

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

### Task 3: `STACK` trong `lib.sh`, và `smoke.sh` trên k3d

**Files:**
- Modify: `scripts/lib.sh`, `scripts/smoke.sh`
- Modify (chỉ thêm `require_compose` ngay sau `source lib.sh`): `k1-payment-retry.sh`, `k2-flash-sale.sh`, `k3-duplicate-checkout.sh`, `k5-slow-inventory.sh`, `demo-outage-recovery.sh`, `demo-payment-timeout.sh`, `measure-order-search.sh`, `pending-to-reserved.sh`, `rebuild-order-query.sh`

**Interfaces:**
- Produces (trong `lib.sh`; `STACK="${STACK:-compose}"`, giá trị khác `compose` hay `k3d` thì `fail`):
  - `on_k3d`: thành công khi `STACK=k3d`.
  - `require_compose`: trên k3d thì `fail "$(basename "$0") runs on Compose only (STACK=k3d is not supported)"`.
  - `sql DATABASE QUERY`: giữ chữ ký cũ. Trên k3d là `kubectl -n marketplace exec -i postgres-0 -- psql -U "$1" -d "$1" -tA -c "$2"`.
  - `kafka_cli TOOL ARGS...`: chạy `$KAFKA_BIN/<TOOL>` trong container Kafka (`docker compose exec -T kafka` hoặc `kubectl exec -i kafka-0`).
  - `stack_stop SERVICE...`, `stack_start SERVICE...`, `stack_kill SERVICE`.
    - Compose: `stop`, `start`, `kill`.
    - k3d, `stack_stop`: ghi số replica hiện tại vào mảng `STOPPED_REPLICAS[svc]`, scale về 0, rồi `kubectl wait --for=delete pod -l app.kubernetes.io/name=<svc>`.
    - k3d, `stack_start`: scale về số đã ghi (mặc định 1), rồi `kubectl rollout status`.
    - k3d, `stack_kill`: `kubectl delete pod -l … --wait=false`.
    - Trên k3d, `stack_stop` fail nếu service có HPA: `"<svc> has an HPA; turn it off before this script"`.
  - `k3d_upgrade HELM_ARGS...`: lần gọi đầu ghi `helm history` revision hiện tại vào `K3D_BASE_REVISION`. Sau đó chạy `helm upgrade marketplace deploy/helm/marketplace -n marketplace --reuse-values --wait <args>`.
  - `k3d_restore`: nếu có `K3D_BASE_REVISION` thì `helm rollback marketplace "$K3D_BASE_REVISION" --wait`. Sau đó trả các service còn trong `STOPPED_REPLICAS`.
  - `total_lag`, `offsets`, `debits_of`, `trace_id_of` đổi sang `kafka_cli` và `sql`, không đổi chữ ký.

- [ ] **Step 1: Ghi kết quả Compose làm mốc.** Trên Compose (stack đang chạy, `STACK` không đặt), chạy `bash scripts/smoke.sh`. Kỳ vọng: `SMOKE OK` (dùng để so sau khi sửa).
- [ ] **Step 2: Sửa `lib.sh` theo Interfaces.** Mọi chỗ `docker compose exec` trong `lib.sh` đi qua `sql` hoặc `kafka_cli`. `smoke.sh` không gọi `docker compose` (đã kiểm tra), nên chỉ cần chạy được với lib mới.
- [ ] **Step 3: Thêm `require_compose`** vào chín script trong danh sách Files.
- [ ] **Step 4: Kiểm tra.**
  - `STACK=k3d bash scripts/k2-flash-sale.sh; echo $?`. Kỳ vọng: dòng `k2-flash-sale.sh runs on Compose only…`, mã `1`, và không có dòng nào của `docker compose`.
  - `STACK=foo bash scripts/smoke.sh`. Kỳ vọng: thoát 1.
  - `shellcheck` (image `koalaman/shellcheck:v0.12.0`) sạch trên `lib.sh`.
- [ ] **Step 5: Chạy smoke trên cả hai nền.** Trên k3d (`docker compose stop` trước, rồi `scripts/k3d-up.sh`), chạy `STACK=k3d bash scripts/smoke.sh`. Kỳ vọng: `SMOKE OK` (đơn tới `DELIVERED`, email tới Mailpit). Sau đó `k3d-down.sh`, `docker compose start`, chạy `bash scripts/smoke.sh`. Kỳ vọng: `SMOKE OK`.
- [ ] **Step 6: Chạy lại `k3d-up.sh` trên cluster đã có dữ liệu.**
  - Trên k3d sau smoke, ghi `n1=$(STACK=k3d bash -c 'source scripts/lib.sh; sql catalog "SELECT count(*) FROM shops"')`.
  - Thêm một dòng comment vào một file Java bất kỳ (chưa commit), chạy `scripts/k3d-up.sh`.
  - Kỳ vọng: tag image có `-dirty-`; `helm history marketplace -n marketplace` thêm một revision; pod `catalog` mới chạy image có tag đó; đếm lại số shop vẫn bằng `n1`.
  - Bỏ dòng comment.
- [ ] **Step 7: Commit** `feat(scripts): pick Compose or k3d with STACK`.

### Task 4: Monitor trên k3d

**Files:**
- Create: `deploy/helm/monitor/Chart.yaml`, `values.yaml`, `templates/{lgtm,kube-state-metrics,collector}.yaml`
- Modify: `scripts/k3d-up.sh` (cài `monitor` trước `marketplace`; ConfigMap `dashboards` trong `monitoring` từ `observability/dashboards/*.json`, `observability/dashboards-k8s/*.json` và `observability/dashboards.yaml`)

**Interfaces:**
- Produces:
  - Service `lgtm` trong `monitoring`, kiểu `LoadBalancer`, cổng `3000`, `3200`, `9090`, `4318`.
  - LGTM mount ConfigMap `dashboards` vào đúng đường dẫn mà Compose dùng (`/otel-lgtm/marketplace-dashboards`, file provisioning ở `/otel-lgtm/grafana/conf/provisioning/dashboards/marketplace.yaml`). Trang chủ là `system.json`.
  - Collector: receiver `prometheus` với `scrape_interval: 10s`, gồm hai job.
    - `kube-state-metrics`: scrape Service của nó.
    - `cadvisor`: `kubernetes_sd_configs` role `node`, `https://<node>:10250/metrics/cadvisor`, bằng token của ServiceAccount, `insecure_skip_verify: true`.
    - Exporter `otlphttp` tới `http://lgtm:4318`.
  - RBAC: `kube-state-metrics` có ClusterRole `list`/`watch` theo tài liệu của dự án. Collector có `get` trên `nodes`, `nodes/metrics`, `nodes/proxy`, và `list`/`watch` trên `nodes`.

- [ ] **Step 1: Viết hai template `lgtm` và `kube-state-metrics`.** Ghim bản v2.x mới nhất của `registry.k8s.io/kube-state-metrics/kube-state-metrics` và ghi vào values. LGTM giới hạn RAM `2Gi` như Compose.
- [ ] **Step 2: Viết template collector.** Ghim một bản `otel/opentelemetry-collector-contrib`.
- [ ] **Step 3: Dựng và kiểm tra.** `scripts/k3d-up.sh`, chạy `STACK=k3d bash scripts/smoke.sh` để có traffic, rồi `STACK=k3d bash scripts/check-dashboards.sh`. Kỳ vọng: `DASHBOARDS OK`. Hai dashboard cũ có dữ liệu trên k3d, vì app gửi OTLP tới `lgtm.monitoring`.
- [ ] **Step 4: Ghi tên metric thật.** Chạy `curl -s localhost:9090/api/v1/label/__name__/values | jq -r '.data[]' | grep -E '^(kube_|container_)'`, rồi ghi lại tên các metric sẽ dùng ở Task 5. Đường OTLP có thể đổi hậu tố `_total` hoặc tên nhãn, nên **dashboard dùng tên đúng như ở đây**, không dùng tên trong tài liệu của Prometheus. Xác nhận nhãn `instance` hoặc `service_instance_id` mang tên pod trên metric của app (từ `OTEL_RESOURCE_ATTRIBUTES`). Nếu Boot không đọc biến này, đặt `management.opentelemetry.resource-attributes` trong values bằng biến `MANAGEMENT_OPENTELEMETRY_RESOURCE_ATTRIBUTES_SERVICE_INSTANCE_ID`, và ghi cách đã dùng vào journal.
- [ ] **Step 5: Commit** `feat(monitor): run Grafana LGTM and Kubernetes metrics on k3d`.

### Task 5: Dashboard "Hệ thống" và `check-dashboards.sh`, `trace-order.sh` trên k3d

**Files:**
- Create: `observability/dashboards-k8s/system.json`, `scripts/check-monitor-k3d.sh`
- Modify: `scripts/check-dashboards.sh`, `scripts/trace-order.sh`, `scripts/lib.sh` (`observability_up`), `observability/dashboards/orders.json`, `services.json`

**Interfaces:**
- Consumes: tên metric đã ghi ở Task 4, Step 4.
- Produces:
  - Dashboard uid `system`, tiêu đề "Hệ thống", `refresh: "5s"`, biến `$service`.
  - Mỗi panel dùng `$__rate_interval`. Không panel nào dùng cửa sổ dài hơn `1m`, để một thay đổi hiện ra trong khoảng 30 s.
  - Panel theo service:
    - "Pod sẵn sàng / mong muốn"
    - "CPU (nhân)", kèm `requests`
    - "RAM so với limit (%)"
    - "CPU bị throttle"
    - "Restart (15 phút)"
    - "OOM kill gần đây"
    - "Request/giây"
    - "Tỉ lệ 5xx"
    - "p95"
  - Panel chung:
    - "Consumer lag theo group"
    - "HikariCP đang chờ"
    - "HPA: replica hiện có / mong muốn"
    - Ba stat SLO, dùng cùng biểu thức với dashboard "Đơn hàng và Saga"
  - Hạ tầng (`postgres`, `kafka`, `redis`, `keycloak`) có mặt ở các panel CPU, RAM, restart.
  - `check-monitor-k3d.sh` in `MONITOR OK: pod restart seen in <s>s, OOM kill seen in <s>s`, và fail nếu một trong hai quá 30 s.

- [ ] **Step 1: Sửa `check-dashboards.sh` trước.** Trên k3d, thêm `observability/dashboards-k8s/system.json` vào danh sách; trên Compose giữ hai file cũ. Chạy `STACK=k3d bash scripts/check-dashboards.sh`. Kỳ vọng: FAIL, vì `system.json` chưa có.
- [ ] **Step 2: Viết `system.json` theo Interfaces.** Đổi `refresh` của `orders.json` và `services.json` từ `30s` thành `10s` (cả trên Compose).
- [ ] **Step 3: Chạy** `STACK=k3d bash scripts/check-dashboards.sh` sau `smoke.sh`. Kỳ vọng: `DASHBOARDS OK`.
- [ ] **Step 4: Sửa `trace-order.sh` và `observability_up`.** Trên k3d, `observability_up` không gọi Compose, chỉ chờ Grafana và Tempo. Còn `trace-order.sh` thì cần lần giao hàng ngắn: trên k3d gọi `k3d_upgrade --set apps.shipping.env.SHIPPING_DISPATCH_DELAY=2s --set apps.shipping.env.SHIPPING_DELIVERY_DELAY=2s` và `trap k3d_restore EXIT`. Chạy `STACK=k3d bash scripts/trace-order.sh`. Kỳ vọng: trace chứa đủ tám service, như tiêu chí 1 của giai đoạn 6.
- [ ] **Step 5: Viết `check-monitor-k3d.sh`.**
  - **Phần 1**: `kubectl -n marketplace delete pod -l app.kubernetes.io/name=catalog`, rồi hỏi Prometheus mỗi 2 s tới khi thấy pod mới, hoặc thấy số ready của `catalog` giảm rồi hồi lại, theo biểu thức của panel "Pod sẵn sàng". In số giây.
  - **Phần 2**: tạo pod `oom-probe` (`busybox:1.37`, `limits.memory: 16Mi`, lệnh `tail /dev/zero`) trong `marketplace`. Hỏi Prometheus tới khi biểu thức của panel "OOM kill gần đây" trả pod đó. In số giây, rồi xoá pod.
- [ ] **Step 6: Chạy nó.** Kỳ vọng: `MONITOR OK`, cả hai số dưới 30 s. Mở Grafana `localhost:3000` để chụp một ảnh dashboard "Hệ thống" lúc `smoke.sh` đang chạy, lưu `docs/images/phase-8-system.png`. Người kiểm tra sẽ xem lại bằng mắt; ghi vào journal là ảnh do agent chụp.
- [ ] **Step 7: Commit** `feat(monitor): add the realtime system dashboard`.

### Task 6: Toxiproxy trong chart, K4 và K6 trên k3d

**Files:**
- Create: `deploy/helm/marketplace/templates/toxiproxy.yaml`
- Modify: `deploy/helm/marketplace/values.yaml`, `templates/app.yaml`, `scripts/lib.sh` (`chaos_up`), `scripts/k4-payment-outage.sh`, `scripts/k6-duplicate-replay.sh`

**Interfaces:**
- Consumes: `stack_stop`, `stack_start`, `stack_kill`, `k3d_upgrade`, `k3d_restore`, `kafka_cli`, `sql`.
- Produces:
  - `chaos.enabled` (mặc định `false`): tạo Deployment và Service `toxiproxy`, dùng ConfigMap `toxiproxy-config`, cổng `8474` mở ra host, cổng nghe `18082`, `18085` trong cluster.
  - Khi bật, template ghi đè `INVENTORY_URL` của `gateway` thành `http://toxiproxy:18082` và `WALLET_URL` của `payment` thành `http://toxiproxy:18085`, giống `chaos_up` của Compose.
  - `chaos_up` trên k3d: `k3d_upgrade --set chaos.enabled=true "$@"`. Script truyền thêm `--set` cho biến riêng của nó.

- [ ] **Step 1: Thêm Toxiproxy vào chart.** `helm template --set chaos.enabled=true deploy/helm/marketplace | grep -A1 'name: WALLET_URL'` cho `http://toxiproxy:18085`. `check-chart-env.sh` vẫn xanh (chỉ so tên).
- [ ] **Step 2: Sửa K4.**
  - Trên k3d, `ORDER_PAYMENT_DEADLINE=30s chaos_up` trở thành `chaos_up --set apps.order.env.ORDER_PAYMENT_DEADLINE=30s`.
  - `restore` gọi `k3d_restore`. `docker compose stop/start payment` đổi thành `stack_stop/stack_start payment`. Các truy vấn `psql` đi qua `sql`.
  - Thêm phần (c), chỉ trên k3d: đơn `RESERVED`, nạp tiền, `POST /pay`, rồi `stack_kill payment` ngay sau `202`. Chờ `PAID` trong 120 s, gọi `check_charged_once`, in `recovered <s> s after the pod was deleted`.
  - Phần (a) và (b) giữ kỳ vọng cũ.
- [ ] **Step 3: Sửa K6.** Đổi `docker compose up -d shipping` với độ trễ 2 s thành `k3d_upgrade --set apps.shipping.env.SHIPPING_DISPATCH_DELAY=2s --set apps.shipping.env.SHIPPING_DELIVERY_DELAY=2s` trên k3d. `stop`/`start` bảy service đổi sang `stack_stop`/`stack_start`; reset offset đi qua `kafka_cli`; `restore` gọi `k3d_restore`. Trên Compose hành vi giữ nguyên.
- [ ] **Step 4: Chạy trên k3d.**
  - `helm get values marketplace -n marketplace -o json > /tmp/before.json`, rồi `STACK=k3d bash scripts/k4-payment-outage.sh`. Kỳ vọng: `K4 OK`, có dòng của phần (c).
  - `helm get values … -o json | diff - /tmp/before.json` không có khác biệt. Mọi Deployment có replica như trước.
  - `STACK=k3d bash scripts/k6-duplicate-replay.sh`. Kỳ vọng: `K6 OK`, và cùng phép so values như trên.
- [ ] **Step 5: Kiểm tra lần bị ngắt.** `STACK=k3d timeout -s INT 45 bash scripts/k4-payment-outage.sh` (dừng giữa phần (a), lúc payment đang 0 replica). Kỳ vọng: `helm get values` như `/tmp/before.json`; `kubectl -n marketplace get deploy payment -o jsonpath='{.spec.replicas}'` → `1`; Toxiproxy đã gỡ (`chaos.enabled` không còn).
- [ ] **Step 6: Chạy lại K4, K6 trên Compose** (`k3d-down.sh`, `docker compose start`). Kỳ vọng: `K4 OK`, `K6 OK` như trước.
- [ ] **Step 7: Commit** `feat(scripts): run K4 and K6 on k3d`.

### Task 7: Values cho benchmark, HPA và số đo RAM

**Files:**
- Create: `deploy/helm/marketplace/values-bench-example.yaml`

**Interfaces:**
- Produces: một file values mẫu để 8b nhân bản. Nó đổi `resources` của `inventory` (thêm `limits.cpu: "1"`), bật `hpa` cho `inventory`, và đặt `replicas: 2` cho `catalog`. Không sửa template.

- [ ] **Step 1: Áp file mẫu.** `helm upgrade marketplace deploy/helm/marketplace -n marketplace --reuse-values -f deploy/helm/marketplace/values-bench-example.yaml --wait`.
- [ ] **Step 2: Kiểm tra.**
  - `kubectl -n marketplace get hpa inventory -o jsonpath='{.status.currentMetrics[0].resource.current.averageUtilization}'` cho một số (không rỗng, không `<unknown>`); chờ tối đa 60 s, vì metrics-server cần một chu kỳ.
  - `kubectl -n marketplace get deploy catalog -o jsonpath='{.status.readyReplicas}'` → `2`.
  - Panel "HPA" của dashboard "Hệ thống" có dữ liệu.
- [ ] **Step 3: Trả về mặc định.** `helm rollback`, rồi chạy lại `STACK=k3d bash scripts/smoke.sh`. Kỳ vọng: `SMOKE OK`.
- [ ] **Step 4: Đo.** Ghi số đo vào `docs/journal/phase-8-kubernetes-and-benchmark.md` (tạo mới, theo khuôn của journal giai đoạn 7), kèm `nproc`, `free -g`, load và nơi đo.
  - RAM: `kubectl top pods -A` và `docker stats --no-stream k3d-marketplace-server-0` sau `smoke.sh`, gồm tổng của cluster, tổng phần monitor (namespace `monitoring`), và từng pod.
  - Thời gian `k3d-up.sh` lần đầu (cluster mới, cache Maven đã có) và lần chạy lại không đổi code.
- [ ] **Step 5: Commit** `feat(k8s): sample benchmark values and the measured memory budget`.

### Task 8: CI và tài liệu

**Files:**
- Modify: `.github/workflows/ci.yml`, `README.md`, `docs/guides/development.md`, `docs/guides/troubleshooting.md`, `docs/guides/architecture.md`, `docs/journal/phase-8-kubernetes-and-benchmark.md`, `docs/superpowers/specs/2026-12-08-marketplace-microservices-design.md` (mục 9), `docs/superpowers/specs/2026-12-22-giai-doan-8a-kubernetes-design.md` (trạng thái)

- [ ] **Step 1: Thêm job `chart` vào CI.** Job chạy `helm lint deploy/helm/marketplace deploy/helm/monitor` và `bash scripts/check-chart-env.sh`, không cần k3d. Thêm `deploy/**` vào bộ lọc `paths` nếu workflow có. Chạy `docker run --rm -v "$PWD:/repo" -w /repo rhysd/actionlint:1.7.12`. Kỳ vọng: sạch.
- [ ] **Step 2: README.**
  - Mục mới "Chạy trên Kubernetes (k3d)": cài công cụ (ghi phiên bản đã dùng ở Task 1), `docker compose stop`, `scripts/k3d-up.sh`, các địa chỉ, `STACK=k3d` cho các script được hỗ trợ (liệt kê), `scripts/k3d-down.sh`. Kèm ảnh `phase-8-system.png`.
  - Mục "Quan sát hệ thống" thêm dashboard "Hệ thống".
- [ ] **Step 3: Hướng dẫn.**
  - `development.md`: checklist "thêm biến môi trường hoặc service mới" ghi phải sửa cả `compose.yaml` và `values.yaml` (CI kiểm tra), thêm cổng thì sửa cả `k3d-up.sh`.
  - `troubleshooting.md`: cổng bị chiếm do Compose đang chạy; `postgres/init` lỗi ở lần đầu thì xoá PVC `data-postgres-0` rồi chạy lại; pod `Pending` do thiếu RAM; HPA báo `<unknown>`.
  - `architecture.md`: một đoạn về hai namespace và đường đi của telemetry.
- [ ] **Step 4: Journal và trạng thái.**
  - Journal: những gì 8a làm; số đo của Task 7; tên metric thật và cách gắn tên pod (Task 4, Step 4); kết quả K4 (c); mục "Giới hạn đã biết" (mục 6 của thiết kế 8a); mục "Cần người kiểm tra" (dashboard "Hệ thống" xem bằng mắt, giao diện web trên k3d).
  - Mục 9 của thiết kế tổng: giai đoạn 8 → 🟨, 8a đã xây xong.
  - Thiết kế 8a: trạng thái "đã triển khai".
- [ ] **Step 5: Kiểm tra cuối.** `./mvnw -B verify` xanh, vì chưa đổi code Java nhưng cần xác nhận. `bash scripts/smoke.sh` trên Compose xanh. Trên k3d, sau `k3d-up.sh` từ đầu: `smoke.sh`, `check-dashboards.sh`, `check-monitor-k3d.sh` đều xanh.
- [ ] **Step 6: Commit** `docs: phase 8a, the system on k3d with a realtime dashboard`.
