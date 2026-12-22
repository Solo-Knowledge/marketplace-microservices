# Giai đoạn 8 — Kubernetes và benchmark

Journal này mới có phần 8a (Kubernetes, Helm, monitor). Phần benchmark (8b) và hoàn thiện (8c) chưa làm.

## Mốc 8a đã làm gì

- **Hai chart Helm.** `deploy/helm/marketplace` dựng hạ tầng (PostgreSQL, Redis, Keycloak, Kafka, Mailpit, Toxiproxy khi `chaos.enabled`) và mười một app từ một template (`templates/app.yaml`, các app khai báo trong `apps` của `values.yaml`). `deploy/helm/monitor` dựng `lgtm`, `kube-state-metrics` và một collector. `scripts/k3d-up.sh` dựng cluster k3d một node, tạo ConfigMap dùng chung, build và nạp ảnh `marketplace/<module>:<tag>`, rồi cài monitor trước, marketplace sau.
- **Compose không đổi.** `STACK` không đặt thì mọi script chạy như trước; `STACK=k3d` chạy `smoke.sh`, `trace-order.sh`, `check-dashboards.sh`, `check-monitor-k3d.sh`, K4 và K6. Chín script còn lại gọi `require_compose` và thoát có thông báo.
- **Dashboard "Hệ thống"** (`observability/dashboards-k8s/system.json`, làm mới 5 s) cho thấy pod, CPU, RAM so với `limits`, restart, OOM kill, replica và HPA; `check-dashboards.sh` kiểm tra thêm nó khi `STACK=k3d`, và `check-monitor-k3d.sh` kiểm tra rằng một pod bị xoá và một container bị OOM hiện ra trong vài giây (lần chạy cuối, runner 4 CPU, 15 GB, giờ UTC 2026-12-22, một lần, chưa lặp: pod trong 12 s, OOM trong 10 s).
- **CI** có thêm job `chart`: `helm lint` hai chart và `scripts/check-chart-env.sh` (so tên biến môi trường của `compose.yaml` với chart). Cluster không chạy trong CI.

Công cụ và phiên bản đã dùng: k3d v5.9.0, `kubectl` v1.37.4, Helm v4.3.3, k3s `rancher/k3s:v1.35.5-k3s1`. `scripts/lib.sh` dùng `helm upgrade --reset-then-reuse-values`, nên cần Helm từ 3.14 trở lên (chưa thử bản Helm 3).

## Quyết định trong lúc làm

- **Service link tắt, hai Service cho cổng trùng.** Mọi pod đặt `enableServiceLinks: false` vì Kubernetes chèn `REDIS_PORT=tcp://…` làm hỏng gateway và `KAFKA_PORT` làm hỏng image `apache/kafka` (kiểm tra: `REDIS_PORT` và `KAFKA_PORT` đều có 0 lần xuất hiện; `KUBERNETES_PORT*` luôn có, không phải service link). Kafka và Keycloak mỗi cái có một Service `ClusterIP` cho cổng trong cluster và một Service `LoadBalancer` riêng (`kafka-external` 9094, `keycloak-external` 8180 tới 8080), vì hai LoadBalancer cùng cổng host 8080 với gateway sẽ đụng nhau trong servicelb.
- **Kiểm tra sẵn sàng của PostgreSQL qua TCP** (`pg_isready -h 127.0.0.1`), vì server tạm của entrypoint chỉ nghe trên socket nên kiểm tra bằng socket có thể xanh trước khi khởi tạo xong.
- **`wallet-provider` mở hai đường probe.** `ApiKeyFilter` trả 401 cho `/actuator/health/liveness` và `/readiness` (chỉ `/actuator/health` được mở), nên probe thất bại; filter nay mở đúng hai đường đó.
- **`order` và `inventory` 512Mi trên k3d**, Compose vẫn 384Mi. Với telemetry bật, hai service này bị `OOMKilled` ở 384Mi trong `smoke.sh` (gateway trả 503 ở flash sale). Chưa xem lại vì sao k3d cần nhiều hơn Compose.
- **Chiến lược rollout `maxSurge: 0`, `maxUnavailable: 1` mặc định**, là giá trị trong `values.yaml` (`rollout.*`), không phải số cố định trong template. Node đã cấp 98% CPU requests, nên rolling update có surge thì pod mới `Pending`; đổi thành `25%`/`25%` khi chạy nơi rộng hơn.
- **Toxiproxy `chaos.cpuRequest` 25m**: node còn khoảng 50m CPU, 250m làm pod `Pending`.
- **`k3d_upgrade` dùng `--reset-then-reuse-values`**, vì `--reuse-values` không nhận giá trị mặc định mới của chart (`chaos.*` thành nil).
- **Panel "CPU bị throttle" vẽ mức dùng chia `requests`.** cAdvisor ở đây không xuất metric throttle của CFS và chart không đặt `limits.cpu`; mô tả của panel nói rõ. Khoá `limits.cpu` trong `values-bench-example.yaml` chưa có tác dụng cho tới khi 8b thêm vào template.
  - **Đính chính (8b-1):** template đã hỗ trợ `limits.cpu` (`appCpuLimit`, `apps.<x>.resources.cpuLimit`); với limit đặt, Prometheus có `container_cpu_cfs_throttled_periods_total` và `container_cpu_cfs_periods_total` cho pod `marketplace`, và panel dùng tỉ lệ của hai metric đó. `values-bench-example.yaml` đã bị xoá, thay bằng `values-bench-layer1.yaml` và `values-bench-layer2.yaml`.
- **"Tỉ lệ 5xx" bị chặn ở 1** (`clamp_max`, trục 0–100%). Trục từng hiện tới 10000% là Grafana tự co giãn một trục toàn số 0 (truy vấn riêng tử số và mẫu số trong 40 phút không cho tỉ lệ nào khác 0 hay NaN), không phải giá trị thật.
- **Collector** nhận cấu hình từ ConfigMap riêng để checksum của nó khởi động lại pod; `k3d-up.sh` chỉ khởi động lại `lgtm` khi ConfigMap dashboard đổi, vì dữ liệu của `lgtm` nằm trong pod.
- **Ảnh `docs/images/phase-8-system.png` do một agent chụp** bằng Chrome không giao diện (Grafana chế độ kiosk, 10 phút gần nhất) trong lúc `smoke.sh` chạy trên k3d, không phải người.

## Kết quả K4 (c) trên k3d

K4 trên k3d có thêm phần (c): xoá pod payment giữa lúc thanh toán. Lần chạy kiểm tra (runner 4 CPU, 15 GB, giờ UTC 2026-12-22): (a) 4 s, (b) 5 s, (c) "recovered 11 s after the pod was deleted", script báo OK. K6 OK (một lần chạy). Sau K4, K6 và cả lần chạy bị ngắt (`timeout -s INT 45` giữa phần (a)), `helm get values` và số replica y như trước, Toxiproxy đã bị gỡ, payment còn 1 replica. Trên Compose, K4 (a 11 s, b 4 s) và K6 vẫn đạt sau thay đổi. Mỗi con số là một lần chạy, chưa lặp.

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

File mẫu: `deploy/helm/marketplace/values-bench-example.yaml` (không sửa template). *Đính chính (8b-1): file này đã bị xoá, hai file `values-bench-layer1.yaml` và `values-bench-layer2.yaml` thay nó.* Nó bật `hpa` cho `inventory` (1–3 replica, CPU 70%), đặt `replicas: 2` cho `catalog` và `appCpuRequest: 150m`.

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

## Giới hạn đã biết

Những giới hạn đã chấp nhận ở thiết kế 8a, cộng với những gì thấy khi làm:

- **Một node.** Không thấy lập lịch qua nhiều node; mất node là mất cả cluster.
- **Hạ tầng một replica.** Kubernetes dựng lại pod PostgreSQL hay Kafka khi chết, nhưng trong lúc đó hệ thống dừng như trên Compose.
- **Keycloak chạy `start-dev`** như Compose, không dùng cho production.
- **Secret dev nằm trong values** như `compose.yaml`; Kafka vẫn PLAINTEXT.
- **CPU requests gần hết.** Stack mặc định chiếm 3950m trên 4000m CPU requests của node 4 CPU (98%), nên không còn chỗ cho replica thêm hay rolling update có surge; `appCpuRequest: 150m` ở file mẫu là cách chữa trên máy này.
- **Chưa có `limits.cpu`**: không có throttle để quan sát, panel "CPU bị throttle" chỉ vẽ mức dùng so với `requests`, và khoá `limits.cpu` trong file mẫu bị template bỏ qua. Việc của 8b.
- **Dữ liệu của `lgtm` nằm trong pod** (không có volume): mất khi pod tạo lại, và `k3d-up.sh` khởi động lại nó khi dashboard đổi.
- **Panel HPA trống khi không có HPA**; `check-dashboards.sh` chấp nhận (`OOM kill gần đây` cũng vậy khi chưa có sự cố).
- **`k3d-up.sh` với cây làm việc có thay đổi chưa commit** tạo tag `-dirty-…` mới nên build lại mọi ảnh; muốn dùng ảnh đang chạy thì `HELM_EXTRA_ARGS="--set imageTag=<tag>"` cùng `--skip-build`.
- **Lần dựng trên máy trống hoàn toàn chưa đo** (không có cache Maven, Docker, ảnh hạ tầng).
- **Mọi số đo trên một runner GitHub Actions 4 lõi, 15 GB, mỗi số một lần đo**; chưa đo trên máy local.
- **`helm` chỉ thử với Helm v4.3.3.**

## Cần người kiểm tra

Chưa ai xác nhận hai việc dưới đây; không coi là đã đạt.

- **Dashboard "Hệ thống" bằng mắt.** Truy vấn của mọi panel đã được máy kiểm tra (`check-dashboards.sh`: 50 truy vấn; `check-monitor-k3d.sh`), và có một ảnh do agent chụp, nhưng chưa ai mở `http://localhost:3000/d/system` để xem bố cục, đơn vị, màu và việc làm mới 5 s có đọc được không.
- **Giao diện web trên k3d** (`http://localhost:8081`: đăng nhập, xem sản phẩm, checkout, "Mua ngay"). Chỉ `smoke.sh` (API) đã chạy trên k3d; trình duyệt chưa. Đây cũng là phần chờ người kiểm tra từ các giai đoạn trước.
