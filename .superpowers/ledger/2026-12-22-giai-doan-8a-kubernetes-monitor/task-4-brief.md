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

