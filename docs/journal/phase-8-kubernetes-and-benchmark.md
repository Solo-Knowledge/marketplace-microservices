# Giai đoạn 8 — Kubernetes và benchmark

Journal này mới có phần 8a (Kubernetes, Helm, monitor). Phần benchmark (8b) và hoàn thiện (8c) chưa làm.

*Đính chính (8b-1): mốc 8b-1 (công cụ benchmark) đã xong, xem [Mốc 8b-1](#mốc-8b-1-công-cụ-benchmark) ở cuối. 8b-2 (đo thật, report, kết luận) và 8c chưa làm.*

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
  - *Đính chính (8b-1): đã giải; xem đính chính ở mục "Quyết định trong lúc làm" và [Mốc 8b-1](#mốc-8b-1-công-cụ-benchmark).*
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

## Mốc 8b-1: công cụ benchmark

Plan: [2026-12-22-giai-doan-8b1-cong-cu-benchmark.md](../superpowers/plans/2026-12-22-giai-doan-8b1-cong-cu-benchmark.md). Mốc này làm công cụ, chưa đo: **mọi con số dưới đây là của các lần chạy thử trên runner GitHub Actions (4 CPU, 15 GB, k6 và cluster chung máy, `BENCH_CPU_REQUEST=100m`, profile `probe`), không phải số sức chịu tải**. Số đo thật đến từ plan 8b-2, trên máy của người làm dự án.

### Đã làm gì

- **Một lệnh:** `scripts/bench/bench.sh s1|s2 layer1|layer2 [--profile probe|full] [--runs N]`, chỉ trên k3d. Mỗi lần chạy: chờ máy rảnh, đặt lại state (`prepare.sh`), chạy k6 trong Docker ngoài cluster (ghi OTLP vào `lgtm` qua cổng 4318, mọi số liệu gắn `run_id`), chấm từng bậc của S1 lúc bậc vừa xong và dừng ở bậc vỡ đầu tiên, kiểm tra độ đúng bằng SQL, lấy số từ Prometheus (`benchctl.py collect`) và sinh report Markdown (`benchctl.py report`).
- **Hai kịch bản:** S1 (`scripts/k6/s1-mixed-journey.js`, hành trình trộn 70/20/10, VU tăng theo bậc) và S2 (`scripts/k6/s2-flash-sale.js`, nhiều đợt flash sale nối nhau, người mua tăng theo đợt). Profile ở `scripts/bench/profiles.json`.
- **Hai lớp** (`values-bench-layer1.yaml`, `values-bench-layer2.yaml`): CPU `requests` 500m, `limits` 1000m cho app; lớp 2 thêm HPA cho Inventory (1–3, CPU 70%). Template có `limits.cpu` (`appCpuLimit`, `apps.<x>.resources.cpuLimit`).
- **Client Keycloak `marketplace-bench`**, hạn access token 14400 s, để token sống hết một lần đo; realm và `marketplace-cli` không đổi.
- **Dashboard "Benchmark"** (`observability/dashboards-k8s/benchmark.json`, biến `run_id`); `check-dashboards.sh` nhận `RUN_ID` và `CHECK_AT`.
- **CI:** job `chart` chạy thêm `scripts/bench/tests/chart_test.sh`; job mới `bench-tools` chạy unittest của `benchctl.py` và shellcheck cho `scripts/bench/*.sh`. Cluster và lần đo không chạy trong CI.

### Quyết định

- **Đã kiểm chứng khi lập kế hoạch** (máy local, 2026-12-22): `grafana/k6:2.4.0` với `-o opentelemetry` ghi được vào `grafana/otel-lgtm:0.44.0`. Tên metric không có tiền tố (`http_reqs_total`, `http_req_duration_milliseconds_bucket`, `vus`...); tag của k6 thành nhãn (`run_id`, `action`, `name`, `status`, `expected_response`...). Bucket mặc định có biên 250 ms, nên tỉ lệ "dưới 250 ms" chính xác còn p95 từ Prometheus thì thô; vì vậy p95 phía client theo bậc lấy từ `--summary-export` của k6. Chưa kiểm chứng: `K6_OTEL_*` có đổi được biên bucket không.
- **Đặt lại state:** mỗi lần chạy gỡ release `marketplace`, xoá mọi PVC của namespace rồi cài lại, nên Kafka, PostgreSQL, Redis và Keycloak bắt đầu rỗng; release `monitor` giữ nguyên để Prometheus còn số liệu của các lần trước. Sau đó tạo người mua `bench-buyer-NNNNN` (ví 1000000.00), 200 sản phẩm (tồn kho 1000000 mỗi cái) và token. Lần kiểm tra (Task 2): đặt một đơn trước, chạy lại `prepare.sh`, thì bảng `orders` về 0, số dư về 1000000.00, và consumer group không còn offset cũ.
- **Luật ứng viên chỗ nghẽn** ở một bậc, xếp theo thứ tự luật rồi theo mức vượt: CPU trung bình ≥ 90% `limits.cpu`; tỉ lệ throttle ≥ 25%; HikariCP pending trung bình > 1; consumer lag cuối bậc > 100 và lớn hơn đầu bậc; với hạ tầng (không có limit) CPU trung bình ≥ 1,0 nhân và tăng ≥ 50% so với bậc trước. Không service nào thoả thì "chưa xác định được". Đây là đề xuất của script; kết luận chỗ nghẽn phải ghi ở journal kèm bằng chứng.
- **CPU từng service theo bậc là bảng, không vẽ biểu đồ**: `mermaid` `xychart-beta` không có chú thích cho nhiều đường, nên mười mấy đường không phân biệt được. Biểu đồ chỉ dùng cho VU, RPS và p95 checkout (kèm đường 250 ms).
- **Một lần chạy có độ đúng thất bại thì report không có con số sức chịu tải**, kể cả trung vị của những lần còn lại. Lần chạy vỡ ngay bậc 1 xếp dưới mọi con số ("dưới mức bắt đầu") khi lấy trung vị.
- **`404` khi hỏi đơn vừa đặt là đúng** (read model chưa có đơn); request đó khai báo `expectedStatuses(200, 404)`. Không có nó, tỉ lệ lỗi HTTP là 2,5–5,2% ở mọi bậc của lần chạy thử và S1 không bao giờ qua bậc 1.

### Kết quả của Task 1 (Step 5 và 6)

Runner 4 CPU, k3d v5.9.0, k3s v1.35.5, `appCpuRequest=100m`, limit 1000m, mỗi app 1 replica.

- **Thời hạn token:** token của `marketplace-bench` cho `buyer1` có `exp - iat` = 14400; của `marketplace-cli` = 1800. Cả hai gọi `GET /api/cart` qua gateway được `200`; `aud` của cả hai là null, không cần đổi client scope.
- **Metric CFS có trên k3d này:** với lớp 1 áp vào, Prometheus có `container_cpu_cfs_throttled_periods_total` và `container_cpu_cfs_periods_total` cho namespace `marketplace`, 11 series mỗi metric (mỗi container app có limit một series). Đo ngay sau `smoke.sh`, chưa có tải, nên tỉ lệ throttle đọc được là 0; chưa thấy throttle thật. Panel "CPU bị throttle" của dashboard "Hệ thống" đổi sang tỉ lệ của hai metric này (đính chính ở mục "Quyết định trong lúc làm" phía trên).

### Thời gian trên runner (không phải số sức chịu tải)

Runner GitHub Actions 4 CPU, 15 GB, giờ UTC 2026-12-22, `BENCH_CPU_REQUEST=100m`, ảnh đã có trong Docker của máy:

| Việc | Thời gian | Điều kiện |
|---|---|---|
| `prepare.sh layer1 50` lần đầu (chưa có cluster) | 178 s | Task 2 |
| `prepare.sh layer1 50` chạy lại (gỡ release, xoá PVC, cài lại) | 176 s | Task 2 |
| `prepare.sh` bên trong `bench.sh` (S1 lớp 1, S2 lớp 2) | 172–175 s | Task 5, 6; load 1 phút lúc k6 bắt đầu 11,7–12,6 |
| k6 của một lần S1 `probe` | 304 s (profile 300 s) | Task 6 |
| Cả một lần S1 `probe` (`--runs 2`, từ đầu run 1 tới đầu run 2) | khoảng 8 phút | Task 6: run id `…180615…run3` và `…181413…run4` |
| k6 của một lần S2 `probe` lớp 2 | 121 s | Task 5 |
| Lần kiểm tra cuối (Task 8): cả `bench.sh s1 layer1 --profile probe` trên cluster vừa dựng lại (`k3d-down.sh`, `k3d-up.sh`, `smoke.sh`) | 485 s (8 phút 5 giây), trong đó `prepare.sh` 177 s, k6 304,5 s | Task 8; load 1 phút lúc k6 bắt đầu 10,83; in `BENCH OK` |

Ở lần kiểm tra cuối, pod cart bị `OOMKilled` (mã 137) lúc 19:05:26 UTC, khoảng 90 s sau khi k6 dừng, nên không nằm trong cửa sổ đo; đây là lần thứ ba cart chạm limit 320Mi trên lớp 1 (xem "Giới hạn đã biết").

Kiểm tra cuối của mốc (Task 8, cùng runner): unittest của `benchctl.py` 41 test xanh; `chart_test.sh` 78 kiểm tra xanh; `helm lint` hai chart và `check-chart-env.sh` xanh; cluster dựng lại từ đầu bằng `k3d-down.sh` rồi `k3d-up.sh` (162 s), `STACK=k3d smoke.sh` in `SMOKE OK`, rồi `bench.sh` ở trên in `BENCH OK`; `./mvnw -B verify` `BUILD SUCCESS`; `smoke.sh` trên Compose in `SMOKE OK`.

Các lần S1 `probe` lớp 1 của Task 6 có sức chịu tải 15, 15 và 10 VU; con số đó chỉ cho thấy report tính đúng, không nói gì về hệ thống, vì profile `probe` dừng ở 15 VU và máy đã bão hoà.

### Giới hạn đã biết

- **Cart bị `OOMKilled` ở 15 VU trên lớp 1** (limit RAM 320Mi, `BENCH_CPU_REQUEST=100m`, runner 4 CPU): gặp ở Task 3 và ở một lần của Task 6, làm `503` ở `cart_put`, `cart_get` và checkout; lần đó chỉ còn 10 VU. Lần kiểm tra cuối (Task 8) cart cũng bị `OOMKilled`, nhưng sau khi k6 đã dừng. 8b-2 cần xem lại RAM của cart trước khi đo `full`.
- **PostgreSQL `max_connections` = 100 cạn ở lớp 2** khi Inventory lên 3 replica (106 phiên, 27 của database inventory): app không kết nối được thêm. Kiểm tra độ đúng của `bench.sh` vì vậy chạy bằng user `postgres` (có chỗ dành riêng). Trước khi đo `full`: kích thước pool × số replica tối đa × số service phải nằm dưới `max_connections`. Chưa chứng minh đây là nguyên nhân của mục kế tiếp.
- **S2 trên lớp 2 vừa cài xong mất suất flash sale ở đợt 1**: Task 5 (15 × `503` ở "Mua ngay", 5 `PAID` trên quota 10) và Task 6 (11 × `503`, 9 `PAID` trên quota 10), trong lúc HPA đưa Inventory từ 1 lên 3. Suất đã bị trừ (`remaining` = 0) mà không có đơn. `bench.sh` báo `BENCH FAILED` (`sale_1_paid_equals_quota`), đúng như thiết kế. Đây là hành vi của hệ thống (Inventory/flash sale lúc khởi động nguội), chưa tìm nguyên nhân.
- **Chờ máy rảnh chạy trước `prepare.sh`**, nên gần như vô tác dụng: cài lại 11 JVM đẩy load 1 phút lên 10,8–12,6 lúc k6 bắt đầu ở mọi lần chạy thử (Task 5, 6, 8). Chờ sau `prepare.sh` thì tốn thêm tới 300 s mỗi lần; để 8b-2 quyết định.
- **Lần chạy bị ngắt vẫn vào trung vị** với hạng "dưới mức bắt đầu", nên kéo trung vị xuống (Task 6: một lần bị ngắt đưa trung vị của bốn lần về 12,5 VU). Có thể nên loại nó ra; chưa sửa.
- **Bậc cuối của S1 không được chấm lúc chạy** (k6 đã dừng trước khi tới lúc chấm); `collect` vẫn chấm nó trong số thô.
- **Container k6 cần `--user "$(id -u):$(id -g)"`**: thư mục làm việc có quyền 700 và user mặc định của ảnh không đọc được token. `bench.sh` đã đặt; chạy k6 bằng tay thì phải nhớ.
- **`check-dashboards.sh` với `RUN_ID` của một lần S2** trượt ở "Checkout mỗi giây" của `orders.json`, vì S2 không gọi `/api/checkout`; chỉ `benchmark.json` (với `system.json`) qua (32 truy vấn). Với S1: `DASHBOARDS OK: 64 queries` (`CHECK_AT` giữa bậc 3); không `RUN_ID`: 50. `CHECK_AT` phải nằm trong lúc có traffic (với S2: trong một đợt sale).
- **Khởi động lại `lgtm` (khi dashboard đổi) xoá số liệu Prometheus của các lần đo trước**, vì `lgtm` không có volume. Số thô đã ghi vẫn còn, nhưng không vẽ lại được trên dashboard.
- **K2 trên Compose sau khi chuyển `ensure_buyers` vào `lib.sh`** (runner 4 CPU): số đếm đúng (10 `PAID`, không bán vượt) nhưng in `K2 FAILED` vì trượt ngưỡng độ trễ (p95 người thắng 489 ms so với 100, người thua 7441 ms so với 50), như các giai đoạn trước trên runner. Chưa chạy bản trước thay đổi để so.
- **Phép đo trên runner là một lần mỗi việc**, máy 4 CPU bão hoà; không dùng làm kết luận.

### Cần người kiểm tra

Chưa ai xác nhận các việc dưới đây; không coi là đã đạt.

- **Dashboard "Benchmark" bằng mắt trong một lần chạy** (`http://localhost:3000/d/benchmark`, chọn `run_id`): bố cục, đơn vị, chú thích. Máy chỉ kiểm tra rằng mọi truy vấn có dữ liệu.
- **Panel "CPU bị throttle" của dashboard "Hệ thống"** sau khi đổi sang tỉ lệ CFS: chưa ai xem nó vẽ ra sao.
- **K2 trên máy thật** (`bash scripts/k2-flash-sale.sh redis`) in `K2 OK` sau khi `ensure_buyers` chuyển vào `lib.sh`.
