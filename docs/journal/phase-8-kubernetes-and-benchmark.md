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

## Values mẫu cho benchmark và HPA

File mẫu: `deploy/helm/marketplace/values-bench-example.yaml` (không sửa template). Nó bật `hpa` cho `inventory` (1–3 replica, CPU 70%), đặt `replicas: 2` cho `catalog` và `appCpuRequest: 150m`.

**Điều kiện đo** (runner GitHub Actions, `nproc` = 4, `free -g`: total 15, ngày 2026-12-22, giờ UTC; k3d một node, k3s v1.35.5, tag ảnh `bbfa09dcb496`; cây làm việc sạch):

- **Với `appCpuRequest` mặc định 200m thì file mẫu không xếp được.** Node đã cấp 3950m / 4000m CPU requests (98%). `helm upgrade --wait` quá hạn 3 phút: replica thứ hai của `catalog` `Pending` (`FailedScheduling`: `Insufficient cpu`). Bản phát hành đó có trạng thái `failed` (revision 3). HPA của `inventory` vẫn tạo được và báo `cpu: 8%/70%`, nhưng không còn chỗ cho pod thứ hai nếu tải tăng.
- **Với `appCpuRequest: 150m`** (dòng đã nằm trong file mẫu) CPU requests còn 3550m (88%), `helm upgrade --wait` xong, `catalog` có `readyReplicas` = 2 và `kubectl get hpa inventory` trả `averageUtilization` = 24 sau chừng 45 s (chưa có số ngay lúc `--wait` xong, vì metrics-server cần một chu kỳ).
- **`limits.cpu: "1"` của `inventory` chưa có tác dụng.** Template chỉ đọc `resources.memory`, nên khoá `limits.cpu` trong file mẫu bị bỏ qua; muốn có thì 8b thêm vào template.
- **Panel "HPA: replica hiện có / mong muốn"** của dashboard "Hệ thống" có dữ liệu: Prometheus có `kube_horizontalpodautoscaler_status_current_replicas{horizontalpodautoscaler="inventory"}` = 1 và `..._status_desired_replicas` = 1; tên trong `system.json` đúng, không phải sửa. Khi tắt HPA thì panel trống, và `check-dashboards.sh` chấp nhận điều đó (`EMPTY_OK`).
- **Trả về mặc định:** `helm rollback marketplace 2` (revision 2 là bản mặc định) xong, không còn HPA, `catalog` về 1 replica, `STACK=k3d bash scripts/smoke.sh` in `SMOKE OK`.
- **`check-dashboards.sh` với `STACK=k3d`** lần đầu báo `orders.json / Checkout mỗi giây: no series` vì ngay trước đó không có checkout nào trong cửa sổ 1 phút; chạy lại sau `smoke.sh` thì `DASHBOARDS OK: 50 queries`.

## Bộ nhớ trên k3d

Đo sau `smoke.sh` xanh, stack mặc định (không có file mẫu), cùng runner như trên. Load trung bình (1/5/15 phút) lúc đo: 1,69 / 5,96 / 5,95 (máy còn nóng vì vừa build và chạy smoke). `free -g` của máy: used 7, buff/cache 7, available 8. `kubectl top` là working set của cgroup; chỉ một mẫu cho mỗi pod, chưa lặp.

| Phạm vi | RAM |
|---|---|
| `docker stats --no-stream k3d-marketplace-server-0` | 7,155 GiB / 15,61 GiB (45,8%); `kubectl top nodes`: 7303 Mi |
| Tổng mọi pod (`kubectl top pods -A`) | 5412 Mi |
| Namespace `marketplace` (16 pod) | 4411 Mi |
| Namespace `monitoring` (`lgtm`, `collector`, `kube-state-metrics`) | 955 Mi |
| Namespace `kube-system` (không tính phần còn lại của node) | 46 Mi |

Từng pod (Mi): `lgtm` 824, `keycloak` 572, `kafka-0` 411, `order` 393, `inventory` 383, `payment` 322, `shipping` 301, `catalog` 297, `notification` 286, `cart` 285, `gateway` 270, `order-query` 263, `postgres-0` 220, `wallet-provider` 209, `web` 187, `collector` 104, `kube-state-metrics` 27, `metrics-server` 20, `coredns` 15, `local-path-provisioner` 10, `mailpit` 8, `redis-0` 4. Các pod `svclb-*` dưới 1 Mi mỗi cái.

Phần lệch giữa 7,155 GiB của container node và 5412 Mi (≈5,3 GiB) của các pod (khoảng 1,9 GiB) là k3s, containerd, page cache và các tiến trình của node; chưa tách nhỏ hơn. Tổng `requests` bộ nhớ của node là 9740 Mi (60%) và `limits` 9770 Mi (61%), nên stack còn dư chỗ; thứ cạn trước là CPU requests (98%).

Một lần đo thứ hai, sau cả vòng bật HPA rồi `helm rollback`, `smoke.sh` và `check-dashboards.sh`: tổng pod 5563 Mi (`marketplace` 4414, `monitoring` 1100, `lgtm` 964), container node 7,321 GiB. `lgtm` tăng theo lượng telemetry đã nhận; các pod khác đổi dưới 15 Mi.

## Thời gian `k3d-up.sh`

Cùng điều kiện máy; đo bằng `time`, load trung bình 1 phút trước lần đầu: 2,11; trước lần chạy lại: 6,97.

| Lần | Điều kiện | Thời gian |
|---|---|---|
| Đầu | `k3d-down.sh` trước đó (cluster mới). Cache Maven `~/.m2` đã có; cache lớp Docker của lần build các commit trước còn trong Docker của máy, nhưng ảnh của tag `bbfa09dcb496` chưa có, nên 11 ảnh app được build lại (phần nào từ cache). Ảnh hạ tầng (postgres, kafka, keycloak, lgtm…) đã có trên máy, không phải kéo. | 3 phút 34,7 giây (`real`) |
| Chạy lại | Cluster đang chạy, không đổi code | 29,5 giây (`real`) |

Sau cả hai lần, mọi pod `Running`. Chưa đo lần dựng trên máy trống hoàn toàn (không có cache Maven, Docker, ảnh hạ tầng); thời gian đó dài hơn con số trên, chưa có số.
