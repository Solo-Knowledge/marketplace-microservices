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

