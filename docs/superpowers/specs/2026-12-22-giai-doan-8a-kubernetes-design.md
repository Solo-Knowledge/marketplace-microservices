# Thiết kế: Mốc 8a — Hệ thống chạy trên Kubernetes (k3d, Helm)

- Ngày: 2026-12-22
- Trạng thái: đã triển khai (2026-12-22); dashboard "Hệ thống" xem bằng mắt và giao diện web trên k3d chờ người kiểm tra, xem [journal](../../journal/phase-8-kubernetes-and-benchmark.md)
- Liên quan: [thiết kế tổng](2026-12-08-marketplace-microservices-design.md) (4, 6.6, 7 "Giai đoạn 8"), [thiết kế monitor và benchmark](2026-12-22-giai-doan-8-monitor-va-benchmark-design.md) (mục 6 là yêu cầu lên tài liệu này; mục 7 là phần monitor của 8a)

Tài liệu này thiết kế phần Kubernetes của mốc 8a. Phần monitor của 8a (LGTM trên k3d, `kube-state-metrics`, dashboard "Hệ thống") đã có ở mục 7 của thiết kế monitor và benchmark, và chỉ được nhắc lại ở đây khi hai phần chạm nhau. **Kế hoạch của 8a gồm cả hai phần**; cổng cuối là `check-dashboards.sh` xanh trên k3d *(quyết định của người viết)*. Monitor là một release Helm thứ hai từ chart `deploy/helm/monitor`, trong namespace riêng, do cùng `k3d-up.sh` cài.

## 1. Mục đích

- **Portfolio**: thấy được toàn bộ hệ thống, hạ tầng lẫn app, chạy trên Kubernetes bằng một lệnh; thấy Kubernetes tự dựng lại pod và đơn hàng vẫn đi tiếp.
- **Nền cho benchmark (8b)**: mỗi pod có giới hạn CPU/RAM khai báo, đổi được số replica và HPA, monitor nhìn thấy mọi container kể cả PostgreSQL và Kafka.

## 2. Mục tiêu, phi mục tiêu, phản mục tiêu

**Mục tiêu**

- Một lệnh dựng toàn bộ hệ thống trên k3d: mười app, `web`, PostgreSQL, Kafka, Redis, Keycloak, Mailpit, và phần monitor.
- Một Helm chart, đổi được `requests`/`limits`, replica và HPA của từng app bằng values.
- `smoke.sh`, `trace-order.sh`, `check-dashboards.sh` chạy được trên cả Compose và k3d.
- **K4 và K6 chạy trên k3d bằng thao tác của Kubernetes** *(người làm dự án chọn, 2026-12-22)*: dừng một service bằng scale về 0, xoá pod để Kubernetes tự dựng lại.

**Phi mục tiêu**

- Cluster nhiều node, cloud, Ingress controller, TLS, cert-manager.
- Kafka, PostgreSQL hay Redis nhiều replica, operator cho chúng.
- K1, K2, K3, K5 và các script demo khác trên k3d: chúng vẫn chỉ chạy trên Compose. Phần chuẩn bị dữ liệu mà S2 của 8b cần lấy từ K2 thuộc 8b.
- Thay Compose: Compose giữ nguyên cho phát triển và CI.
- CI dựng k3d, đẩy image lên registry (8c).
- Đổi công cụ build image (mục 3.5).

**Phản mục tiêu**

- Trên k3d hệ thống chạy khác Compose mà không ghi lại: cấu hình, migration hay seed lệch nhau, rồi số đo của 8b không so được với số đã có.
- "Một lệnh" nhưng phải sửa tay hay chạy lại vài lần mới lên.
- Secret thật trong repo.

## 3. Quyết định

### 3.1 Mọi thứ trong k3d *(người làm dự án chọn, 2026-12-22)*

Hạ tầng dùng chung chạy trong cluster cạnh app, thay vì ở lại Compose. Được: một lệnh; cAdvisor thấy CPU/RAM của PostgreSQL và Kafka, nên report của 8b gọi tên được chúng khi chúng nghẽn. Mất: phải tự viết manifest có volume cho năm thành phần và tự lo thứ tự khởi động.

Hạ tầng dùng image và cấu hình giống Compose, viết thành template trong chart. Không dùng chart của Bitnami: theo người viết nhớ, chính sách image miễn phí của Bitnami đã đổi từ 2025 (**chưa kiểm chứng**); dù sao chart tự viết cũng giữ được cấu hình giống Compose.

| Thành phần | Dạng | Giữ từ Compose |
|---|---|---|
| PostgreSQL | StatefulSet, 1 replica, PVC | Image `postgres:18-alpine`, `postgres/init` (database và user riêng cho từng service) |
| Kafka | StatefulSet, 1 replica, PVC | Image `apache/kafka:4.4.0`, KRaft một node, topic do service tự tạo |
| Redis | StatefulSet, 1 replica, PVC | Image, `redis/users.acl`, AOF |
| Keycloak | Deployment | Image, `start-dev --import-realm` từ `keycloak/marketplace-realm.json`, `KC_HOSTNAME=http://localhost:8180`, `KC_HOSTNAME_BACKCHANNEL_DYNAMIC=true` |
| Mailpit | Deployment | Image |

File cấu hình (`postgres/init`, `redis/users.acl`, realm) được đưa vào chart bằng ConfigMap tạo từ chính các file đó, không chép nội dung, để Compose và k3d không lệch nhau.

### 3.2 Một chart, một template dùng chung cho app *(người làm dự án chọn, 2026-12-22)*

Chart ở `deploy/helm/marketplace`. Một template `app` lặp qua danh sách app trong `values.yaml`; mỗi app khai báo cổng, biến môi trường, `requests`/`limits`, replica, HPA (bật/tắt, min, max, ngưỡng CPU), và có mở ra máy host hay không. Hạ tầng có template riêng cho từng thành phần.

| Cách | Được | Mất |
|---|---|---|
| **Một chart, template dùng chung (chọn)** | Mười một app một khuôn; đổi probe, init container, nhãn OTLP ở một chỗ; benchmark đổi tham số bằng một file values | Template chung khó đọc hơn manifest viết tay; app khác khuôn cần tuỳ chọn trong values |
| Mỗi service một chart con, cộng chart umbrella | Mỗi chart đọc riêng được | Khoảng mười một bộ template gần giống nhau; một người làm, phần lặp không đổi lại gì |
| Manifest thuần cộng Kustomize | Không có template | Ngược lộ trình (Helm); đổi tham số cho benchmark kém linh hoạt |

Benchmark của 8b dùng file values riêng đặt cạnh chart (ví dụ cho lớp 1 và lớp 2), không sửa template.

### 3.3 Cluster và đường vào *(quyết định của người viết)*

- k3d, một node server, không node agent: tiết kiệm RAM, và một máy thì nhiều node không thêm gì cho phép đo.
- Tắt Traefik của k3s. **k3d mở ra máy host đúng bộ cổng mà `compose.yaml` mở** *(quyết định của người viết)*, qua port mapping của k3d và Service kiểu `LoadBalancer` (servicelb của k3s) hoặc `NodePort`, người làm chọn: gateway `8080`, web `8081`, Keycloak `8180`, cổng gỡ lỗi của từng service (`8082`–`8090`), PostgreSQL `5432`, Redis `6379`, Kafka `9094`, Mailpit `8025` và `1025`, Grafana `3000`, Tempo `3200`, Prometheus `9090`, OTLP `4318`. Script, k6, IDE và trình duyệt gọi vào như cũ; chỉ những chỗ dùng `docker compose` phải đổi (3.7). Mỗi lần Compose thêm hay bớt một cổng thì chart đổi theo.
- **Keycloak phải ở `localhost:8180`**: token ghi issuer là địa chỉ đó, service kiểm tra `issuer-uri` với nó, còn service gọi Keycloak qua địa chỉ nội bộ (`KEYCLOAK_JWKS`, `KEYCLOAK_TOKEN_URI`). Cách này đã chạy trên Compose và được giữ nguyên.
- Kafka giữ hai listener như Compose: listener nội bộ quảng bá tên Service cho pod, listener `9094` quảng bá `localhost:9094` cho IDE.
- Compose và k3d không chạy cùng lúc, vì dùng chung các cổng này; `k3d-up.sh` báo lỗi nếu cổng đã bị chiếm.
- Mọi thứ trong một namespace `marketplace`, monitor trong namespace riêng (thiết kế monitor, 7.1).

### 3.4 Một lệnh

`scripts/k3d-up.sh` *(tên là đề xuất)*:

1. Kiểm tra `k3d`, `kubectl`, `helm`, Docker có mặt; thiếu thì báo cách cài và dừng (máy hiện chưa cài cả ba).
2. Tạo cluster nếu chưa có (cùng port mapping ở 3.3).
3. Build image của mười một app bằng Dockerfile hiện có, rồi `k3d image import`. Không cần registry.
4. `helm upgrade --install` chart, chờ mọi pod sẵn sàng.
5. In các địa chỉ.

Chạy lại lệnh này trên cluster đã có phải an toàn (build lại, import lại, nâng cấp release). Kèm `scripts/k3d-down.sh` xoá cluster.

Image được gắn tag riêng cho mỗi lần build (ví dụ theo commit cộng trạng thái chưa commit), không dùng `latest`, để `helm upgrade` thật sự thay pod khi code đổi *(quyết định của người viết; cách tạo tag để người làm)*.

### 3.5 Giữ Dockerfile, không chuyển sang Buildpacks hay Jib *(quyết định của người viết)*

Lộ trình ghi "build image bằng Buildpacks hoặc Jib". Repo đã có một `Dockerfile` chung cho mọi app (chọn bằng `MODULE`), có cache Maven và các chỉnh JVM về DNS. Đổi công cụ build không thêm gì cho mục tiêu của 8a, nên giữ nguyên. Ghi lý do này vào mục 7 của thiết kế tổng khi cập nhật. CI đẩy image ở 8c cũng dùng Dockerfile này.

### 3.6 Khởi động, probe, cấu hình

- **Thứ tự khởi động**: mỗi app có init container chờ những phụ thuộc mà Compose ghi trong `depends_on: service_healthy` của nó (PostgreSQL nhận kết nối, Kafka nhận request, Keycloak sẵn sàng, Redis trả `PONG`). Cùng thứ tự như Compose để hai bên khởi động giống nhau.
- **Probe**: liveness và readiness của actuator (`/actuator/health/liveness`, `/actuator/health/readiness`). Spring Boot tự bật hai nhóm này khi phát hiện chạy trên Kubernetes (**chưa kiểm chứng** với Boot 4.1; người làm xác nhận hoặc bật bằng cấu hình). Thêm startup probe để JVM khởi động chậm dưới giới hạn CPU không bị liveness giết.
- **Cấu hình**: biến môi trường của từng app lấy từ `compose.yaml`, đổi tên host sang tên Service. Một script so **tên** biến môi trường của từng app giữa `compose.yaml` và chart đã render (`helm template`), chạy trong CI, không cần k3d *(quyết định của người viết)*: thêm biến ở một bên mà quên bên kia thì CI đỏ. Giá trị không so, vì tên host khác nhau có chủ đích. Giá trị không bí mật vào ConfigMap hoặc thẳng vào values; mật khẩu database, Redis, Keycloak, API key của ví vào Secret.
- **Secret**: tạo từ values với giá trị dev mặc định giống Compose (`${X:-default}`). Repo công khai, nên chúng chỉ dùng cục bộ, như hiện nay; values cho phép ghi đè.
- **Telemetry**: giống Compose, sau công tắc `TELEMETRY_ENABLED`; mặc định trên k3d là **bật**, vì monitor là một phần của 8a *(quyết định của người viết)*. Mỗi pod gửi kèm tên pod (thiết kế monitor, mục 6).
- **JVM**: giữ cách giới hạn heap theo tỉ lệ RAM của container như Compose.

### 3.7 Script chạy trên cả hai

`scripts/lib.sh` đã gom việc chạm vào stack vào vài hàm (`psql`, lệnh Kafka, bật telemetry). Thêm một biến chọn nền *(đề xuất: `STACK=compose|k3d`, mặc định `compose`)*, và các hàm đó gọi `docker compose exec` hay `kubectl exec` tuỳ nền. Thêm các hàm dừng/chạy lại một service:

| Việc | Compose | k3d |
|---|---|---|
| Chạy lệnh trong PostgreSQL, Kafka | `docker compose exec` | `kubectl exec` vào pod của StatefulSet |
| Dừng một service | `docker compose stop` | scale Deployment về 0 |
| Chạy lại | `docker compose start` | scale về số replica cũ |
| Giết đột ngột | `docker compose kill` | xoá pod (Kubernetes tạo pod mới) |
| Đổi cấu hình rồi khởi động lại | `docker compose up -d` với biến môi trường | `helm upgrade --set` |

- `smoke.sh`, `trace-order.sh`, `check-dashboards.sh` chạy được trên k3d chỉ bằng cách đặt biến nền.
- **K4** (`k4-payment-outage.sh`) và **K6** (`k6-duplicate-replay.sh`) chạy trên k3d qua các hàm trên. K4 trên k3d thêm một biến thể: xoá pod của payment giữa lúc thanh toán thay vì dừng, để thấy pod mới lên và đơn vẫn `PAID`, số dư giảm một lần. Kết quả mong đợi của K4, K6 không đổi so với Compose.
- **Toxiproxy vào chart, sau cờ `chaos.enabled`** (tắt mặc định) *(quyết định của người viết)*. K4 trên Compose cắt đường tới ví giữa chừng qua Toxiproxy và chờ Payment gửi lại cùng `merchantTxnId`; scale `wallet-provider` về 0 cho lỗi khác (từ chối kết nối, không phải kết nối bị treo), nên không cho cùng kết quả. Bật cờ thì gateway và payment đi qua Toxiproxy như `chaos_up` của `lib.sh`.
- **Ai giữ cấu hình**: Helm giữ replica và cấu hình. Script đổi cấu hình (K4 đặt `ORDER_PAYMENT_DEADLINE=30s` và bật chaos; K6 đặt `SHIPPING_*_DELAY=2s`) bằng `helm upgrade` với giá trị thêm, và khi thoát (kể cả khi lỗi) trả về bằng `helm rollback` về revision trước đó. Script dừng service bằng scale về 0 thì ghi lại số replica trước và trả đúng số đó khi thoát. K4 và K6 từ chối chạy khi HPA đang bật cho một service chúng dừng, vì HPA sẽ giành quyền đặt replica.
- **Script nào chạy trên k3d**: `smoke.sh`, `trace-order.sh`, `check-dashboards.sh`, K4, K6, và các script không dùng `docker compose` (ví dụ `top-up.sh`, nhờ cùng bộ cổng). Mười script còn lại có dùng `docker compose` (K1, K2, K3, K5, các demo, `measure-*`, `pending-to-reserved.sh`, `rebuild-order-query.sh`) dừng ngay với thông báo rõ khi `STACK=k3d`.

### 3.8 Phân bổ tài nguyên

- Mỗi container có `requests` và `limits` RAM. Giá trị khởi đầu lấy từ `mem_limit` của Compose; PostgreSQL và Redis không có `mem_limit` ở Compose nên người làm đặt sau khi đo.
- CPU: đặt `requests` cho mọi container; `limits` CPU để 8b chọn sau lần chạy dò (thiết kế monitor, 8.4). Mặc định của 8a không đặt limit CPU, để hệ thống trên k3d chạy gần với Compose.
- Ngân sách RAM đo được của cả cluster (gồm k3s, app, hạ tầng, monitor) ghi vào journal. Tham khảo: các `mem_limit` của Compose cộng lại khoảng 6,5 GB, cộng 2 GB cho LGTM; máy có khoảng 15 GB.
- HPA tắt mặc định; Inventory có sẵn cấu hình HPA trong values để 8b bật. Ngưỡng CPU của HPA chỉ có nghĩa khi có `requests` CPU.
- Kafka có 3 partition: values ghi chú rằng hơn 3 replica của một consumer không xử lý message nhanh hơn.

### 3.9 State

- PVC cho PostgreSQL, Kafka, Redis, dùng `local-path` có sẵn của k3s. Gỡ release không xoá PVC; `k3d-down.sh` xoá cả cluster nên xoá luôn dữ liệu.
- Đưa về trạng thái ban đầu cho benchmark là yêu cầu của 8b; 8a chỉ cần cho làm được (ví dụ gỡ release, xoá PVC, cài lại), không cần nhanh.
- `postgres/init` chỉ chạy khi volume rỗng, như Compose. Lần đầu lỗi giữa chừng thì cách gỡ là xoá PVC của PostgreSQL rồi chạy lại `k3d-up.sh`; ghi vào `troubleshooting.md`, không tự động hoá.

## 4. Tiêu chí hoàn thành (phần Kubernetes của 8a)

1. Trên máy đã có `k3d`, `kubectl`, `helm` và Docker, `scripts/k3d-up.sh` từ không có cluster tới mọi pod sẵn sàng, không sửa tay. Thời gian lần đầu và lần chạy lại được đo và ghi.
2. `STACK=k3d scripts/smoke.sh` xanh: đơn đi tới `DELIVERED`, email tới Mailpit.
3. `STACK=k3d scripts/trace-order.sh` và `check-dashboards.sh` xanh (nối với phần monitor).
4. `STACK=k3d` K4 (có Toxiproxy) và K6 cho cùng kết quả như trên Compose; K4 có thêm lần xoá pod payment giữa lúc thanh toán, đơn `PAID`, ví trừ một lần. Sau khi script thoát, `helm get values` và số replica như trước khi chạy.
5. `helm upgrade` với một file values đổi `requests`/`limits`, replica và bật HPA cho Inventory mà không sửa template; HPA đọc được CPU (`kubectl get hpa` không báo `unknown`).
6. Script so tên biến môi trường giữa `compose.yaml` và chart xanh trong CI.
7. Compose và CI không đổi hành vi: `docker compose up` và `smoke.sh` trên Compose vẫn xanh.
8. README có mục chạy trên k3d (cài công cụ, một lệnh, địa chỉ, cách gỡ); `docs/guides/development.md` có checklist thêm biến môi trường hay service mới cho cả Compose và chart; `docs/guides/troubleshooting.md` có các lỗi thường gặp trên k3d; RAM đo được trong journal.

## 5. Để lại cho người làm

- `LoadBalancer` (servicelb) hay `NodePort` cho các cổng mở ra ngoài.
- Cách tạo tag image.
- Cách init container chờ phụ thuộc (image nhỏ nào, lệnh gì).
- Chia values thành một file hay nhiều file, và tên file values cho benchmark.
- Giá trị RAM cho PostgreSQL, Redis; `requests` CPU khởi đầu.
- Kubernetes Secret tạo từ values hay từ một lệnh trong `k3d-up.sh`, miễn là mặc định chạy được không cần bước tay.
- Có cần `web` có replica hay probe khác các app còn lại không.

## 6. Giới hạn chấp nhận trước

- Một node: không thấy lập lịch qua nhiều node, mất node là mất cả cluster.
- Hạ tầng một replica: Kubernetes dựng lại pod của PostgreSQL hay Kafka khi chết, nhưng trong lúc đó hệ thống dừng như trên Compose.
- Keycloak chạy `start-dev` như Compose: không dùng cho production.
- Secret dev trong values như hiện có trong `compose.yaml`; Kafka vẫn PLAINTEXT.
