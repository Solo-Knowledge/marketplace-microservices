# Gỡ lỗi

Chạy mọi lệnh từ thư mục gốc của repo, với stack đang chạy. Bắt đầu bằng hai lệnh này:

```bash
docker compose ps -a                      # service nào thoát hoặc đang khởi động lại?
docker compose logs --tail 100 order      # thay bằng tên service trong Compose
```

## Tra theo triệu chứng

| Triệu chứng | Nguyên nhân thường gặp | Cách xử lý |
|---|---|---|
| `port is already allocated` | Cổng đã bị chiếm | Tắt app đang giữ cổng; danh sách cổng ở [README](../../README.md#chạy-nhanh) |
| Container thoát với mã 137 | Hết bộ nhớ | Cấp thêm RAM cho Docker, hoặc tăng `mem_limit` của service |
| `database "…" does not exist`, hoặc sai mật khẩu sau khi sửa `.env` | Script khởi tạo chỉ chạy khi volume PostgreSQL còn mới | [Làm mới stack](#làm-mới-stack) |
| `401` khi service lấy token, sau khi đổi nhánh hoặc sửa realm | Keycloak chỉ nạp realm khi container được tạo | `docker compose up -d --force-recreate keycloak` |
| `WRONGPASS` hoặc `NOPERM` từ Redis | `users.acl` đã đổi nhưng Redis chỉ đọc lúc khởi động, hoặc khoá sai tiền tố | `docker compose restart redis`; kiểm tra tiền tố khoá |
| Flyway báo checksum không khớp | Một migration đã chạy bị sửa | Trả file về như cũ, viết migration mới |
| `403` ở endpoint vừa thêm | Chưa khai báo trong `SecurityConfig` | Xem [Thêm endpoint](development.md#thêm-endpoint) |
| `404` khi gọi `/internal/**` qua gateway | Đúng thiết kế | Để debug, gọi thẳng cổng của service bằng token có vai trò `service` |
| `429` ở checkout, "Mua ngay" hay thanh toán | Rate limit, mặc định 5 request/giây mỗi người | Đợi theo `Retry-After`; khi đo tải, đặt `GATEWAY_RATE_LIMIT_ENABLED=false` và tạo lại gateway |
| `503` dù service phía sau đã sống lại | Circuit breaker còn mở (10 s) | Đợi, hoặc xem [trạng thái breaker](#circuit-breaker) |
| Grafana không có trace hay metrics | Thiếu `TELEMETRY_ENABLED=true`, hoặc `lgtm` vừa được tạo lại (không có volume) | Lệnh bật ở [README](../../README.md#quan-sát-hệ-thống); log của exporter đã bị hạ mức nên không báo lỗi |
| `check-dashboards.sh` báo `no series` | Không có traffic trong phút vừa qua | Chạy `smoke.sh` hay `trace-order.sh` rồi chạy lại |
| Đơn đã đặt mà xem thì `404`, hoặc danh sách thiếu đơn | Order Query chưa nhận event của đơn | Bình thường trong chốc lát; kéo dài thì xem [đơn đã đặt mà xem thì 404](#đơn-đã-đặt-mà-xem-thì-404) |
| Tổng quan của shop lệch với danh sách đơn | Tổng quan tính doanh thu theo **ngày trả tiền** (`paid_at`), danh sách lọc theo **ngày đặt**; một đơn đặt hôm qua, trả hôm nay nằm ở hai ngày khác nhau. Số đơn theo trạng thái thì không theo ngày | Đối chiếu cùng một ngày theo đúng loại ngày; đơn huỷ sau `paid_at` (bất thường) vẫn nằm trong doanh thu |
| Dòng `Đã huỷ` chưa hiện ở trang đơn sau khi người mua huỷ | Huỷ xong thì trang ngừng hỏi trạng thái | Tải lại trang |
| Nhận `200` nhưng giỏ chưa rỗng | Giỏ được xoá sau, qua Kafka | Bình thường trong chốc lát; nếu kéo dài, xem [đơn bị kẹt](#đơn-bị-kẹt) |
| Không có email | Email đi sau event, hoặc message lỗi | Xem `http://localhost:8025`, rồi log `notification` |
| Đổi email trên Keycloak nhưng thư vẫn tới địa chỉ cũ | Notification nhớ địa chỉ tới khi khởi động lại | `docker compose restart notification` |
| Test báo không tìm thấy Docker | Testcontainers cần Docker | Bật Docker rồi chạy lại |
| `cannot find symbol` với class của `common` | Bản `common` trong `~/.m2` đã cũ | Thêm `-am`, hoặc `./mvnw install -DskipTests` |

## Đơn bị kẹt

**Bắt đầu bằng trace của đơn**, nếu stack chạy với telemetry ([Quan sát hệ thống](../../README.md#quan-sát-hệ-thống)). Mọi việc của một đơn nằm trong một trace, kể cả lúc đơn chờ trong outbox, trong lần thử thanh toán hay vận đơn:

```bash
bash scripts/trace-order.sh <orderId>   # in link Grafana; trượt thì in các service còn thiếu trong trace
```

Hoặc lấy `trace_context` của đơn (`SELECT trace_context FROM orders WHERE id = '…'` trong database `orders`) rồi dán trace id vào Explore, datasource Tempo, ở `http://localhost:3000`. Đọc trace:

- Service cuối cùng có span là nơi đơn dừng; service thiếu hẳn là chưa nhận được gì.
- Span `outbox <type>` dài nghĩa là message nằm lâu trong bảng `outbox` (Kafka chết, hoặc publisher đứng).
- Khoảng hở trước một span server (bên gọi đã gửi, bên nhận chưa bắt đầu) là chờ thread, chờ CPU, hoặc cả JVM đứng. Khoảng hở chừng 10 s ở một service mà không có log nào: xem `jvm_gc_pause_max_seconds{gc="MarkSweepCompact"}` trong Prometheus (`http://localhost:9090`); trên runner đó là Full GC khi container sát `mem_limit` ([journal giai đoạn 6](../journal/phase-6-observability-and-resilience.md)).
- `docker compose logs | grep <traceId>` cho log của đơn đó trên mọi service.

Đơn tạo trước giai đoạn 6 hay khi `lgtm` không chạy thì không có trace trong Tempo; đi thẳng tới phần SQL dưới đây.

Trạng thái đơn cho biết đang chờ ai:

| Đơn dừng ở | Đang chờ | Xem log |
|---|---|---|
| `PENDING` | Inventory trả lời `ReserveStock` | `order`, `inventory` |
| `RESERVED` | Người mua thanh toán; quá hạn thì tự huỷ | không phải lỗi |
| `PAYING` | Ví trả lời | `payment`, `wallet-provider` |
| `PAID` | Người bán xác nhận | không phải lỗi |
| `SELLER_CONFIRMED`, `SHIPPING` | Shipping; mặc định 30 s rồi 60 s | `shipping`, `order` |

Rồi lần theo message, từ bên gửi tới bên nhận.

**1. Message đã rời bên gửi chưa?** Trong Compose, tên user trùng tên database:

```bash
docker compose exec postgres psql -U orders -d orders -c \
  "SELECT seq, aggregatetype, type, created_at FROM outbox WHERE sent_at IS NULL ORDER BY seq LIMIT 10"
```

Thường thì kết quả rỗng. Nếu có dòng nằm mãi ở đầu, Kafka đang chết hoặc từ chối dòng đó; mọi dòng phía sau phải chờ nó để giữ thứ tự. Lỗi nằm trong log của bên gửi (`Outbox row … was not acknowledged`).

**2. Bên nhận có theo kịp không?** Nhìn cột `LAG`:

```bash
docker compose exec kafka /opt/kafka/bin/kafka-consumer-groups.sh \
  --bootstrap-server localhost:9092 --describe --group inventory-service
```

`LAG` tăng mãi nghĩa là bên nhận đã chết hoặc đang thử lại một lỗi hạ tầng. Tên group là tên module, ví dụ `order-service`.

**3. Message có vào dead-letter topic không?** Lệnh xem ở [README](../../README.md#kịch-bản-lỗi); exception nằm trong header của message. Chưa có công cụ gửi lại, phải xử lý tay.

**4. Riêng `PAYING`:** xem lần thử thanh toán.

```bash
docker compose exec postgres psql -U payment -d payment -c \
  "SELECT * FROM payment_attempts ORDER BY created_at DESC LIMIT 5"
```

`NEEDS_REVIEW` nghĩa là ví trả lời theo cách Payment không hiểu. Nó không tự thử lại, phải xử lý tay. Đừng huỷ đơn `PAYING` bằng cách sửa database: ví có thể đã trừ tiền.

## Đơn đã đặt mà xem thì 404

Mọi truy vấn đơn do `order-query-service` trả lời từ read model, dựng từ `order-events`; Order không bao giờ trả lời `GET`. Đơn vừa đặt chưa có ở đó trong chốc lát là đúng thiết kế (trang web hiện "Đang ghi nhận đơn…"). Nếu kéo dài:

**1. Order đã gửi event chưa?** Bước 1 ở [Đơn bị kẹt](#đơn-bị-kẹt): dòng của đơn còn nằm trong `outbox` của database `orders` nghĩa là Kafka chết hoặc publisher đứng.

**2. Order Query có theo kịp không?**

```bash
docker compose exec kafka /opt/kafka/bin/kafka-consumer-groups.sh \
  --bootstrap-server localhost:9092 --describe --group order-query-service
docker compose logs --tail 100 order-query
```

`LAG` khác 0 mà không giảm: service chết, hoặc đang thử lại một lỗi hạ tầng (database `order_query` không kết nối được).

**3. Event của đơn có vào dead-letter topic không?** Event thiếu field bắt buộc bị đưa vào `order-events-dlt`, các đơn khác vẫn được cập nhật. Topic này chung cho mọi bên nghe `order-events` (cart, shipping, notification, order-query); đọc header để biết exception:

```bash
docker compose exec kafka /opt/kafka/bin/kafka-console-consumer.sh --bootstrap-server localhost:9092 \
  --topic order-events-dlt --from-beginning --property print.headers=true --timeout-ms 10000
```

**4. Dựng lại read model.** Khi read model nghi là sai (ví dụ sau khi sửa code projection), xoá và đọc lại từ đầu `order-events`:

```bash
bash scripts/rebuild-order-query.sh   # in REBUILD OK; trong lúc chạy, xem đơn bị gián đoạn
```

Script in `REBUILD FAILED: no order to compare` khi read model trống trước lúc chạy (không có gì để so); chạy lại một lần nữa. Đừng sửa tay database `order_query` để "vá" đơn: lần dựng lại sau sẽ xoá thay đổi đó, và không ai được quyết định nghiệp vụ dựa trên read model.

## Circuit breaker

```bash
curl -s localhost:8080/actuator/circuitbreakers | jq   # gateway: năm route order, order-query, inventory, catalog, cart
curl -s localhost:8084/actuator/circuitbreakers | jq   # order gọi catalog, cart, inventory
```

`OPEN` nghĩa là gần đây quá nhiều lời gọi lỗi hoặc chậm, nên lời gọi mới bị từ chối ngay. Sau 10 s nó cho vài lời gọi thử đi qua. Hãy tìm lý do service đích chậm thay vì nới ngưỡng.

Ở gateway, Catalog hay Cart không phản hồi thì trả `503` ("The catalog is not responding…", "The cart is not responding…"); breaker của mỗi route độc lập, nên Catalog mở không chặn Cart và ngược lại. Breaker của Cart không tính `503` của cart-service (cart trả `503` khi chính Catalog chết). Breaker `order-query` (chỉ `GET` xem đơn) tách khỏi breaker `order` (lệnh), nên phần đọc hỏng không chặn checkout hay thanh toán. Dashboard "Service" (`http://localhost:3000/d/services`) vẽ trạng thái mọi breaker theo thời gian.

## Sau khi chạy script chaos

Nếu script bị ngắt giữa chừng, gateway hay payment có thể vẫn gọi qua Toxiproxy và tiếp tục chậm hoặc lỗi. Đưa về bình thường:

```bash
docker compose up -d --force-recreate gateway payment
```

## Trên k3d

Dựng và gỡ: [Chạy trên Kubernetes (k3d)](../../README.md#chạy-trên-kubernetes-k3d). Xem pod: `kubectl -n marketplace get pods`, `kubectl -n monitoring get pods`.

- **`k3d-up.sh` báo `port … is in use`**: Compose (hay thứ khác) đang giữ cổng. `docker compose --profile observability --profile chaos stop` (không `down -v`; không có `--profile` thì `lgtm` và `toxiproxy` vẫn chạy), rồi chạy lại. Không dừng bằng `--profile` thì Toxiproxy giữ `8474` và `lgtm` giữ `3000`, `3200`, `9090`, `4318`; `docker ps` để thấy, `docker stop` chúng.
- **`postgres-0` lỗi ở lần đầu vì `postgres/init`**: script khởi tạo chỉ chạy khi thư mục dữ liệu còn trống, nên sửa script xong phải xoá volume rồi chạy lại: `kubectl -n marketplace delete statefulset postgres`, `kubectl -n marketplace delete pvc data-postgres-0`, rồi `bash scripts/k3d-up.sh --skip-build`. Mất dữ liệu trong PostgreSQL của cluster.
- **Pod `Pending`**: `kubectl -n marketplace describe pod <tên>` ở mục Events. `Insufficient memory` thì node thiếu RAM; `Insufficient cpu` thì CPU `requests` đã cấp gần hết (stack mặc định chiếm 98% trên máy 4 CPU; xem journal giai đoạn 8): giảm `appCpuRequest` hay replica. Một pod `Pending` làm `helm upgrade --wait` quá hạn và bản phát hành thành `failed`; `helm rollback` về revision trước.
- **`kubectl get hpa` báo `<unknown>`**: metrics-server chưa có mẫu (chờ khoảng một phút sau khi pod chạy), hoặc container không có CPU `requests` (HPA tính phần trăm trên `requests`). Kiểm tra `kubectl top pods`.
- **Pod bị `OOMKilled` (`RESTARTS` tăng) hay `smoke.sh` gặp `503` ở flash sale**: giới hạn RAM của app quá chặt khi telemetry bật; tăng `requests` và `limits` của app đó trong values. Dashboard "Hệ thống" có panel "OOM kill gần đây".
- **Script báo "STACK=k3d" không hỗ trợ**: `smoke`, `seed-demo`, `top-up`, `measure-read-lag`, `trace-order`, `check-dashboards`, `check-monitor-k3d`, `k4`, `k6` chạy trên k3d; chín script còn lại (K1, K2, K3, K5, `demo-*`, `measure-order-search`, `pending-to-reserved`, `rebuild-order-query`) cần Compose.
- **Benchmark (`scripts/bench/bench.sh`, `prepare.sh`)**, xem mục "Benchmark" của [README](../../README.md#benchmark):
  - **`prepare.sh` treo ở `helm uninstall`**: thường là một pod kẹt `Terminating` hay finalizer. Ngắt script, rồi xoá release bằng tay: `helm uninstall marketplace -n marketplace --no-hooks` (vẫn treo thì `kubectl -n marketplace delete pod --all --force --grace-period=0`), sau đó xoá PVC: `kubectl -n marketplace delete pvc --all`. Chạy lại `bench.sh`; nó cài lại từ đầu.
  - **k6 nhận `429`**: rate limit của gateway tính theo người dùng (5 request/s, burst 10). Hoặc có VU dùng chung token (số người mua `prepare.sh` tạo ít hơn số VU lớn nhất của profile), hoặc một request thiếu token và bị tính theo IP, mà mọi VU chung một IP. Xem `name` của request bị `429` trên dashboard "Benchmark" hay trong Prometheus (`http_reqs_total{run_id="<run_id>",status="429"}`).
  - **`judge` báo `no-data`**: Prometheus không có số liệu của k6 trong bậc. Kiểm tra biến `K6_OTEL_*` của container k6 (`docker inspect bench-k6-<run_id>` khi nó còn chạy; `bench.sh` đặt `K6_OTEL_HTTP_EXPORTER_ENDPOINT=localhost:4318`, protocol `http/protobuf`) và cổng 4318: `k3d-up.sh` mở cổng này cho `lgtm`; Compose hay một `lgtm` khác giữ cổng thì số liệu đi nơi khác. `curl -s 'localhost:9090/api/v1/query?query=count(http_reqs_total{job="k6"})'` cho biết k6 có ghi được không.
  - **Một lần chạy thất bại kiểm tra độ đúng, report cả ngày mất con số**: có chủ đích. Report gộp mọi lần chạy cùng ngày, kịch bản, lớp và profile, và chỉ cần một lần sai là không công bố sức chịu tải, kể cả trung vị của những lần còn lại. Muốn đo lại sau khi đã tìm ra nguyên nhân, chạy loạt thay thế với `BENCH_OUT` khác (một thư mục mới), hoặc chấp nhận report của ngày đó không có con số. Đừng xoá file số thô của lần thất bại để report "sạch" lại.
  - **Pod `Pending` ở lớp 2**: HPA thêm replica của `inventory` mà node hết CPU `requests` (`Insufficient cpu` trong `kubectl -n marketplace describe pod`). Giảm `BENCH_CPU_REQUEST` (trên runner 4 CPU dùng `100m`) rồi chạy lại; ghi giá trị đã dùng, vì nó nằm trong điều kiện đo.
- **Script bị ngắt giữa chừng, replica hay values lạ**: `helm history marketplace -n marketplace`, `helm get values marketplace -n marketplace`; K4 và `trace-order.sh` trả lại revision ban đầu khi thoát, nếu không kịp thì `helm rollback marketplace <revision> -n marketplace --wait`.

## Làm mới stack

```bash
docker compose down -v --remove-orphans   # XOÁ mọi dữ liệu cục bộ: đơn, giỏ, số dư ví
docker compose up -d --build
bash scripts/seed-demo.sh
```

Cần làm khi đổi sang nhánh có database mới. `--remove-orphans` dọn cả container của service không còn trong `compose.yaml` (ví dụ `monolith` sau mốc 5c); thiếu nó, container cũ vẫn chạy và giữ cổng. Nếu chỉ muốn dừng và giữ dữ liệu thì bỏ `-v`.

## Vẫn chưa ra

Xem "Giới hạn đã biết" trong journal [giai đoạn 4](../journal/phase-4-event-driven-saga.md), [giai đoạn 5](../journal/phase-5-concurrency-and-load.md), [giai đoạn 6](../journal/phase-6-observability-and-resilience.md) và [giai đoạn 7](../journal/phase-7-cqrs-read-model.md): một số hành vi lạ đã được ghi lại, kể cả vài cái chưa rõ nguyên nhân.
