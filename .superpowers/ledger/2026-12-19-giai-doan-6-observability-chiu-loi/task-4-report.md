# Task 4 report: Grafana trong Compose, kiểm tra trace trên stack thật

Status: DONE_WITH_CONCERNS
Commit: 43f171d `feat: traces and metrics to Grafana behind the observability profile; trace-order.sh checks a whole order`

Runner: GitHub Actions, `nproc` = 4, RAM 15 GB (`free -g`: total 15, available 14 trước khi chạy), swap 2 GB, Docker có sẵn, không có image dựng sẵn.

## Đã làm

- Step 1: khối `management`/`server.tomcat` của brief gộp vào cả mười `application.yml` (gộp với `management` có sẵn ở catalog, gateway, order, web; thêm mới ở sáu app còn lại). **Một chỗ lệch so với brief, xem "Lệch brief" bên dưới.**
- Step 2: `compose.yaml` có neo `x-telemetry` (`TELEMETRY_ENABLED: ${TELEMETRY_ENABLED:-false}`, `TRACING_SAMPLING: ${TRACING_SAMPLING:-1.0}`, `OTLP_URL: http://lgtm:4318`), `<<: *telemetry` trong `environment` của mười app; service `lgtm` (`grafana/otel-lgtm:0.44.0`, `profiles: ["observability"]`, `mem_limit: 2g`, anonymous Admin, cổng 3000/3200/9090/4318, không volume, không app nào `depends_on`). `docker compose config -q && docker compose --profile observability config -q` thoát 0. `.env.example` thêm `TELEMETRY_ENABLED=false`, `TRACING_SAMPLING=1.0`.
- Step 3: `lib.sh` thêm `GRAFANA_URL`, `TEMPO_URL`, `PROMETHEUS_URL`, `observability_up` (chờ `/api/health` của Grafana và `/ready` của Tempo, tối đa 180 s), `trace_id_of ORDER_ID` (đọc `orders.trace_context`, in 32 ký tự, `fail` nếu trống).
- Step 4: `scripts/trace-order.sh [ORDER_ID]`. Không tham số: seller1 tạo shop + sản phẩm 12.34, buyer16 (không script nào khác dùng) checkout, nạp tiền nếu thiếu, trả, seller xác nhận, chờ `DELIVERED` (120 s). Hỏi `/api/traces/<id>` mỗi 2 s tối đa 60 s, đọc được cả `batches` lẫn `resourceSpans`. Span outbox (`outbox <type>`, bắt đầu lúc ghi row) cho thời gian chờ dài nhất. Link Grafana dùng datasource uid `tempo` (đã kiểm tra qua `/api/datasources`).

## Lệch brief (file đã sửa, đều nằm trong danh sách git add của Step 8)

`management.tracing.export.enabled: ${TELEMETRY_ENABLED:false}` của brief làm `./mvnw -B verify` đỏ:
`WalletCallTests.charge_callsTheWalletAndAnswersInTheTraceOfTheCommand:307` và `WalletCallTests.walletDownThenUp_everyTryIsInTheSameTrace:332` (payment-service).

Nguyên nhân (metadata của `spring-boot-micrometer-tracing` 4.1.3): `management.tracing.export.enabled` = "Whether auto-configuration of tracing is enabled to **export and propagate** traces". Đặt false thì tắt cả lan truyền. Trên stack thật cũng thấy: khi telemetry tắt, đơn tạo lúc 02:56–02:58 có `trace_context` NULL (4 đơn thường + 1 flash sale), còn đơn lúc telemetry bật thì có.

Sửa ở cả mười file: thay bằng `management.tracing.export.otlp.enabled: ${TELEMETRY_ENABLED:false}` ("Whether auto-configuration of tracing is enabled to export OTLP traces"), kèm comment nêu lý do. Mặc định và tên biến không đổi; chỉ đổi khoá nào nhận biến. Sau khi sửa: WalletCallTests xanh, verify xanh, và đơn tạo khi telemetry tắt có `trace_context` (5/5 đơn của smoke case 3). Mọi kiểm tra trên stack dưới đây đã chạy lại với cấu hình đã sửa (bản đã commit); kết quả với cấu hình cũ cũng giống hệt ở phía telemetry bật.

## Step 5: TRACE OK

`export TELEMETRY_ENABLED=true SHIPPING_DISPATCH_DELAY=2s SHIPPING_DELIVERY_DELAY=2s; docker compose --profile observability up -d --build; bash scripts/seed-demo.sh && bash scripts/trace-order.sh`

Lần build đầu (cấu hình cũ): build + khởi động khoảng 7 phút. Lần chạy với cấu hình đã commit:

```
Order e095bf96-9b4d-43d2-8369-0e799b9eb9ee placed
Order e095bf96-9b4d-43d2-8369-0e799b9eb9ee delivered
Order e095bf96-9b4d-43d2-8369-0e799b9eb9ee is trace 921ec0c617eea6e2fe4fc3f9b2692f06
Services: gateway order-service inventory-service payment-service wallet-provider shipping-service cart-service notification-service
Spans: 50
Longest outbox wait: 330 ms
Grafana: http://localhost:3000/explore?left=%7B%22datasource%22%3A%22tempo%22%2C...
TRACE OK
```

Các lần khác: 52 span / 319 ms (cấu hình cũ, trace đủ 8 service ngay lần chạy đầu, script mất 8.8 s); 55 span / 290 ms (sau `observability_up`, shipping mặc định 30 s + 60 s, script mất 1 phút 35 s). Không có service nào thiếu nên không cần lần theo chỗ đứt.

Đường thất bại cũng đã thử: `trace-order.sh 6530ffa3-…` (trace nằm trong container lgtm cũ đã bị xoá) in `TRACE FAILED: trace 9979b111… lacks gateway order-service … notification-service after 60s (found: )`, exit 1, sau 60.8 s. `trace_id_of` với id không tồn tại in `FAILED: order 0000… has no trace context`.

`observability_up` đã chạy thật trên stack đang chạy telemetry tắt: tạo lại app và lgtm, trả về sau 24 s khi Grafana và Tempo sẵn sàng. Lưu ý: nó không chờ app; gọi `trace-order.sh` ngay sau đó bị `POST /api/shops: no response` vì gateway đang khởi động lại. Chờ health rồi chạy lại thì TRACE OK.

Metrics cũng tới Prometheus: `count(http_server_requests_seconds_count) by (service_name)` có đủ 10 service; có `marketplace_outbox_unsent`, `marketplace_outbox_oldest_age_seconds`, `marketplace_payments_open`, `marketplace_order_reservation_seconds_bucket`.

RAM (docker stats, stack đủ + lgtm, sau khởi động, chưa tải): lgtm 500 MiB / 2 GiB; order 356 / 384 MiB; inventory 340 / 384 MiB; keycloak 566 / 768 MiB; máy còn available 10.3 GB. Máy chứa được cả stack.

## Step 6: nhiễu

Để stack không tải, `GET /api/search?start=<t>&end=<t+75s>` (lần 1) và `<t+70s>` (lần 2, cấu hình đã commit): `{"count":0,"traces":[]}` cả hai lần. Đối chứng: cửa sổ 20 phút trước đó trả về 75 trace (request của script, `/actuator/health` do chính script gọi), nên search hoạt động. Không cần sửa `management.observations.enable`.

Quan sát phụ: trong cửa sổ 20 phút có trace gốc `cart-service hello`, `client`, `info` (và tương tự ở gateway, inventory): lệnh Redis (Lettuce) lúc mở kết nối. Không lặp lại khi rảnh (0 trace trong 70–75 s).

## Step 7: smoke ba trường hợp

1. Telemetry bật: `SMOKE OK` (exit 0), chạy hai lần (cấu hình cũ và đã commit).
2. `docker compose --profile observability stop lgtm`: `SMOKE OK` (exit 0), hai lần. Đếm trong 60 s rảnh ngay sau smoke (03:28:55Z → 03:29:55Z, cấu hình đã commit), mỗi service giống nhau:

   | service | `Failed to publish metrics` (OtlpMeterRegistry, WARN) | `Failed to export spans` (HttpExporter, ERROR) | WARN/ERROR khác | số dòng log vật lý |
   |---|---|---|---|---|
   | order | 6 | 2 | 0 | 388 |
   | gateway | 6 | 2 | 0 | 388 |
   | payment | 6 | 2 | 0 | 388 |

   Lần đầu (02:52:57Z → 02:53:57Z): order 6 + 1, gateway 6 + 2, payment 6 + 1; 353 dòng vật lý ở order. Trong 23 s smoke chạy khi lgtm tắt: mỗi service 2 cảnh báo metrics và 1–2 lỗi span.

   Quyết định: **không hạ mức log**. Mỗi logger ghi tối đa một bản ghi mỗi 10 s (metrics đúng theo `step: 10s`; span ít hơn), nên không quá ngưỡng "1 dòng mỗi 10 s" nếu đếm theo bản ghi. Nhưng mỗi bản ghi kèm stack trace khoảng 50 dòng (`ConnectException` / `UnknownHostException: lgtm`), nên nếu đếm dòng vật lý thì khoảng 59 dòng mỗi 10 s. Xem concern 1.
3. Telemetry tắt, không profile (`docker compose --profile observability down; docker compose up -d`): `SMOKE OK` (exit 0), hai lần. `docker compose ps` không có `lgtm` (0 dòng); `TELEMETRY_ENABLED=false` trong container; 0 dòng log có `lgtm`/`Failed to export`/`Failed to publish` ở order, gateway, payment.

## Step 8

`./mvnw -B verify`: BUILD SUCCESS, 11 phút 13 s, 555 test, 0 failure, 0 error, 0 skipped (chạy trên code đã commit). Lần chạy đầu với cấu hình đúng nguyên văn brief: BUILD FAILURE ở payment-service (2 failure kể trên).

git add đúng danh sách của Step 8; các pom (gateway, web, wallet-provider) đã có `spring-boot-starter-opentelemetry` từ trước và không đổi. Stack đã down (`docker compose --profile observability down`, `docker ps` trống).

## Concerns

1. Ngưỡng nhiễu đếm theo bản ghi hay dòng: mỗi cảnh báo export kèm stack trace khoảng 50 dòng, khoảng 390 dòng/phút mỗi service khi telemetry bật mà lgtm tắt. Tôi giữ mức log theo cách đọc "bản ghi". Nếu cần gọn hơn thì phải quyết định (ví dụ hạ `io.micrometer.registry.otlp.OtlpMeterRegistry` và `io.opentelemetry.exporter.internal.http.HttpExporter`), đổi lại sẽ mất tín hiệu là export đang hỏng.
2. Lệch brief: `management.tracing.export.enabled` → `management.tracing.export.otlp.enabled` (lý do ở trên). Bản kế hoạch (plan) vẫn ghi khoá cũ; Task 9 / tài liệu nên ghi theo khoá mới.
3. Khi telemetry tắt, span vẫn được tạo (không xuất đi), như trước Task 4. Task 7 đo chi phí bật/tắt nên biết rằng "tắt" chỉ tắt export, không tắt tạo span.
4. order-service dùng 356/384 MiB lúc rảnh khi telemetry bật (inventory 340/384). Chưa thấy OOM, nhưng sát giới hạn khi có tải; chưa đo khi tải.
5. Chưa ai mở link Grafana trong trình duyệt (không có trình duyệt trên runner). Đã kiểm tra datasource uid `tempo` có tồn tại, nhưng chưa thấy Grafana 13.4 hiển thị trang Explore với tham số `left=`. Cần người mở link để xác nhận.
6. README chưa cập nhật biến/profile mới (progress đã ghi hoãn sang Task 9); CLAUDE.md yêu cầu cập nhật trong cùng thay đổi.
7. Trailer commit: dùng `Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>` (đúng model đang chạy, theo hướng dẫn attribution của hệ thống) thay vì dòng Sonnet 5.5 trong yêu cầu.
8. `observability_up` chỉ chờ Grafana/Tempo, không chờ app; script nào gọi ngay sau đó cần tự `wait_healthy`.

---

## Fix round 1

Commit: 2b66d56 `fix: a stopped collector no longer floods the logs with export stack traces`

### Thay đổi

- Cả mười `application.yml` (trước đó không file nào có khoá `logging:`): thêm `logging.level` với `io.micrometer.registry.otlp.OtlpMeterRegistry: ERROR` và `io.opentelemetry.exporter.internal.http.HttpExporter: "OFF"`, kèm comment nêu lý do và cái giá: exporter hỏng sẽ không còn hiện trong log, chỉ thấy qua việc Grafana thiếu trace và metrics. Tên logger lấy từ log thật (`i.m.registry.otlp.OtlpMeterRegistry`, `i.o.exporter.internal.http.HttpExporter`) và đã đối chiếu với class trong `micrometer-registry-otlp-1.17.3.jar` và `opentelemetry-exporter-common-1.62.0.jar`. Không thấy logger nào khác ghi lỗi export.
  Comment không nhắc "metrics riêng của exporter" như reviewer gợi ý, vì tôi chưa kiểm chứng các metric đó có tới Prometheus hay không.
- `scripts/lib.sh`: comment của `observability_up` ghi rõ hàm không chờ app và người gọi phải `wait_healthy`.

### Kiểm tra

`./mvnw -B -pl common,order-service -am test -Dtest=OrderTraceTests -Dsurefire.failIfNoSpecifiedTests=false`
→ `Tests run: 5, Failures: 0, Errors: 0, Skipped: 0 -- in com.marketplace.order.OrderTraceTests`, BUILD SUCCESS.

Stack: `export TELEMETRY_ENABLED=true SHIPPING_DISPATCH_DELAY=2s SHIPPING_DELIVERY_DELAY=2s; docker compose --profile observability up -d --build`. Đã kiểm tra `application.yml` trong `/app/app.jar` của container order có khối logging mới.

TRACE OK khi lgtm chạy:
```
Order d602bac5-8af9-4ba0-b91a-3de66399e306 is trace 39735309430dadfc67f5c427c2483f50
Services: gateway order-service inventory-service payment-service wallet-provider shipping-service cart-service notification-service
Spans: 56
Longest outbox wait: 585 ms
TRACE OK
```

`docker compose --profile observability stop lgtm`, rồi `bash scripts/smoke.sh` → `SMOKE OK` (exit 0, smoke chạy 03:40:12Z → 03:40:32Z).

Số dòng log vật lý trong 60 s rảnh (03:40:32Z → 03:41:32Z, `docker compose logs --no-log-prefix --since … --until …`):

| service | trước (lần đo 03:28:55Z) | sau |
|---|---|---|
| order | 388 | 0 |
| gateway | 388 | 0 |
| payment | 388 | 0 |
| catalog, cart, inventory, wallet-provider, shipping, notification, web | không đo | 0 |

Trong lúc smoke chạy khi lgtm tắt, không service nào có dòng `Failed to export`/`Failed to publish`/`lgtm` (trước fix: 2 cảnh báo metrics và 1–2 lỗi span mỗi service trong 23 s). Đối chứng để biết truy vấn log không rỗng vì lỗi: container order có 689 dòng từ lúc khởi động, dòng cuối lúc 03:40:30Z là một WARN của Hibernate do smoke cố tình gây trùng flash sale.

Stack đã down (`docker compose --profile observability down`, `docker ps` trống). Không chạy lại verify đầy đủ, theo chỉ dẫn.
