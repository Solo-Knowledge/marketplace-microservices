# Giai đoạn 8 — Kubernetes và benchmark

## Tên metric thật

Đo trên k3d (k3s v1.35.5), `kube-state-metrics` v2.21.0, collector `otel/opentelemetry-collector-contrib` 0.167.0, sau `smoke.sh`; runner 4 CPU, 15 GB RAM. Metric của Kubernetes đi qua collector rồi qua OTLP vào Prometheus của LGTM, nên dashboard dùng đúng tên dưới đây.

- **Giữ nguyên tên và hậu tố `_total`.** Có 193 metric `kube_*` và `container_*`. Các metric Task 5 dùng:
  - `kube_pod_status_phase{phase}`, `kube_pod_container_status_restarts_total`, `kube_pod_container_status_ready`, `kube_pod_container_status_waiting_reason`, `kube_pod_container_resource_limits{resource="memory"}`, `kube_pod_container_resource_requests`, `kube_pod_info`.
  - `kube_deployment_spec_replicas`, `kube_deployment_status_replicas_available`, `kube_statefulset_status_replicas_ready`.
  - `container_memory_working_set_bytes`, `container_cpu_usage_seconds_total{cpu="total"}`, `container_oom_events_total`, `container_spec_memory_limit_bytes`, `container_network_receive_bytes_total`, `container_network_transmit_bytes_total`.
- **Chỉ xuất hiện khi sự kiện đã xảy ra:** `kube_pod_container_status_last_terminated_reason` và `kube_pod_container_status_terminated_reason` chưa có series nào khi chưa có container bị dừng. Truy vấn trên chúng trả rỗng cho tới lúc đó, nên `check-dashboards.sh` sẽ báo "no series" nếu một panel dùng chúng khi chưa có sự cố.
- **Nhãn:** `namespace`, `pod`, `container` có trên cả `kube_pod_*` lẫn `container_*`, nên nối được bằng `pod`. Nhãn rỗng bị OTLP bỏ hẳn, vì vậy dòng cgroup của cả pod và container `pause` (không có `container`) bị loại bằng `container!=""`. Dòng `id="/"` và `/kubepods…` là của node, không có `pod`.
- **Có thêm nhãn `job`, `instance`, `service_name`, `service_instance_id`** do collector gắn: `job="cadvisor"` hoặc `"kube-state-metrics"`, `instance` là tên node hoặc `kube-state-metrics:8080`.
- **Metric của app mang tên pod.** `Spring Boot` đọc `OTEL_RESOURCE_ATTRIBUTES=service.instance.id=$(POD_NAME)`: ví dụ `jvm_memory_used_bytes{job="gateway", instance="gateway-7dbdd9d4c5-m4sgb", service_instance_id="gateway-7dbdd9d4c5-m4sgb"}`. `instance` và `service_instance_id` đều là tên pod, không cần `management.opentelemetry.resource-attributes`. `job` là tên service.
- Ví dụ nối đã chạy được: `sum by (pod) (container_memory_working_set_bytes{namespace="marketplace",container!=""}) / on(pod) group_left() sum by (pod) (kube_pod_container_resource_limits{resource="memory",namespace="marketplace"})` trả 16 pod.
