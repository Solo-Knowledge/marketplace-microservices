### Task 1: CPU limit trong chart, hai file values của lớp đo, client Keycloak cho benchmark

**Files:**
- Modify: `deploy/helm/marketplace/templates/app.yaml`, `deploy/helm/marketplace/values.yaml`, `keycloak/marketplace-realm.json`
- Create: `deploy/helm/marketplace/values-bench-layer1.yaml`, `deploy/helm/marketplace/values-bench-layer2.yaml`, `scripts/bench/tests/chart_test.sh`
- Delete: `deploy/helm/marketplace/values-bench-example.yaml` (sửa mọi chỗ README/guides/journal trỏ tới nó)

**Interfaces:**
- Produces:
  - values `appCpuLimit` (mặc định `""`, tức không có limit), `apps.<x>.resources.cpu` (request riêng, mặc định lấy `appCpuRequest`), `apps.<x>.resources.cpuLimit` (mặc định lấy `appCpuLimit`).
  - Hai file layer đặt `appCpuRequest: 500m`, `appCpuLimit: 1000m`, `env.TRACING_SAMPLING: "0.1"` cho mọi app. Riêng `values-bench-layer2.yaml` có thêm `apps.inventory.hpa: {enabled: true, minReplicas: 1, maxReplicas: 3, cpuUtilization: 70}`.
  - Client Keycloak `marketplace-bench`.

- [ ] **Step 1: Viết test chart `scripts/bench/tests/chart_test.sh`.** Test chạy `helm template` và dùng `yq` (image `mikefarah/yq:4`, chạy qua Docker như cách `check-chart-env.sh` đang làm) để khẳng định:
  - Values mặc định: Deployment `inventory` có `resources.requests.cpu == "200m"` và không có `resources.limits.cpu`.
  - Với `-f values-bench-layer1.yaml`: mọi Deployment app có `requests.cpu == "500m"`, `limits.cpu == "1000m"`, env `TRACING_SAMPLING == "0.1"`. Không có HPA nào. Có `spec.replicas == 1`.
  - Với `-f values-bench-layer2.yaml`: có đúng một HPA tên `inventory`, `maxReplicas == 3`, `averageUtilization == 70`. Deployment `inventory` không có `spec.replicas`.
  - Với `--set apps.cart.resources.cpu=300m`: chỉ `cart` có `requests.cpu == "300m"`.
  - In `CHART TESTS OK: <n> checks`, lỗi thì thoát 1.
- [ ] **Step 2: Chạy test.** `bash scripts/bench/tests/chart_test.sh`. Kỳ vọng: thất bại, vì thiếu file layer và chưa có `limits.cpu`.
- [ ] **Step 3: Sửa template, values; tạo hai file layer.** Comment đầu mỗi file layer giải thích lớp đó dùng để làm gì (mục 8.4) và rằng các con số là giá trị khởi đầu, plan 8b-2 sẽ chốt.
- [ ] **Step 4: Chạy lại test và `helm lint`.** `bash scripts/bench/tests/chart_test.sh && helm lint deploy/helm/marketplace && bash scripts/check-chart-env.sh`. Kỳ vọng: cả ba đạt.
- [ ] **Step 5: Thêm client `marketplace-bench` vào realm.** Client public, `directAccessGrantsEnabled: true`, `standardFlowEnabled: false`, `attributes."access.token.lifespan": "14400"`, cùng client scope mặc định với `marketplace-cli`. Kiểm tra trên k3d:
  1. `scripts/k3d-up.sh`.
  2. Lấy token của `buyer1` qua `marketplace-bench`; `exp - iat` của token phải bằng `14400`.
  3. Token đó gọi `GET /api/cart` qua gateway phải trả `200`. Nếu audience hay role khác `marketplace-cli` khiến kết quả không phải `200`, sửa client scope cho tới khi đạt.
  4. Token của `marketplace-cli` vẫn có `exp - iat == 1800`.
  Nếu attribute không làm đổi thời hạn thì dừng task, báo `BLOCKED` kèm token đã giải mã. Không được đổi thời hạn của realm.
- [ ] **Step 6: Kiểm tra throttle thật.** Áp file layer 1: `helm upgrade marketplace deploy/helm/marketplace -n marketplace --reset-then-reuse-values -f deploy/helm/marketplace/values-bench-layer1.yaml --set appCpuRequest=100m --wait --timeout 15m`. Chạy `STACK=k3d bash scripts/smoke.sh`, rồi hỏi Prometheus xem có `container_cpu_cfs_throttled_periods_total` và `container_cpu_cfs_periods_total` cho pod `marketplace` không.
  - Có: đổi panel "CPU bị throttle" của `system.json` thành `rate(throttled_periods) / rate(periods)` theo pod, cập nhật mô tả panel, và ghi tên metric vào journal (Task 8).
  - Không có: giữ panel như cũ, ghi "không có metric CFS dù đã đặt limit" vào journal.
  Sau đó `helm rollback` về revision trước, rồi `STACK=k3d bash scripts/smoke.sh`. Kỳ vọng: `SMOKE OK`.
- [ ] **Step 7: Commit** `feat(k8s): CPU limits and the two benchmark layers`.

