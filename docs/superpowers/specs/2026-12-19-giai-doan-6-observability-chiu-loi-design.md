# Thiết kế: Giai đoạn 6 — Observability và chịu lỗi

- Ngày: 2026-12-19
- Trạng thái: đã triển khai; đã xây xong, chờ đo trên máy local (2026-12-19). Mọi số đo tới nay chỉ có trên runner GitHub Actions (4 lõi, 15 GiB); xem mục 9 của [thiết kế tổng](2026-12-08-marketplace-microservices-design.md) và [journal giai đoạn 6](../../journal/phase-6-observability-and-resilience.md)
- Liên quan: [thiết kế tổng](2026-12-08-marketplace-microservices-design.md) (6.5, 7 "Giai đoạn 6", 9), [ADR-003](../../adr/0003-transactional-outbox.md) (cột `tracingspancontext`), [journal giai đoạn 5](../../journal/phase-5-concurrency-and-load.md) (giới hạn đã biết)
- Mốc xuất phát: `main` tại `4c8603a`, cộng phần làm dở chưa commit trên nhánh `phase-6` (mục 4)

## 1. Mục đích

Đến hết giai đoạn 5, hệ thống đúng khi có lỗi và khi có tải, nhưng không ai nhìn thấy bên trong nó. Bốn số liệu trong journal vẫn ghi "chưa giải thích được". Giai đoạn 6 trả lời hai câu:

- **Một đơn hàng đã đi qua đâu, chờ ở đâu?** Mở một trace là thấy.
- **Hệ thống có đang khoẻ không, và nếu không thì hỏng ở đâu?** Nhìn dashboard là thấy.

Thước đo thật của giai đoạn là dùng chính công cụ này để tìm nguyên nhân của bốn số liệu đó.

## 2. Mục tiêu, phi mục tiêu, phản mục tiêu

**Mục tiêu**

- Một trace chứa toàn bộ hành trình của một đơn, từ checkout qua gateway tới `DELIVERED`, kể cả các đoạn chờ trong database.
- Hai dashboard được nạp sẵn. K4 và K5 hiện rõ trên đó khi đang xảy ra.
- SLO cơ bản cho checkout và cho bước giữ hàng (mục 3.6).
- Circuit breaker cho route Catalog và route Cart ở gateway.
- K1–K6 chạy lại khi telemetry bật, có ảnh chụp.
- Bốn số liệu bỏ ngỏ (mục 3.8) được điều tra, mỗi cái có kết luận kèm bằng chứng.

**Phi mục tiêu**

- Cảnh báo (alert), trực ca, lưu trữ dài hạn.
- Đưa log vào Loki (mục 3.5).
- Công cụ gửi lại dead-letter và xử lý `NEEDS_REVIEW`: dashboard chỉ đếm.
- Đạt mục tiêu độ trễ K2. Giai đoạn này tìm nguyên nhân, và chỉ sửa khi cách sửa nhỏ.
- CQRS (giai đoạn 7), Kubernetes (giai đoạn 8).

**Phản mục tiêu**

- Telemetry làm hỏng nghiệp vụ: collector chết mà checkout lỗi hay chậm theo.
- Dashboard đẹp nhưng không giúp trả lời câu hỏi nào.
- Ghi kết luận không có bằng chứng. "Vẫn chưa giải thích được" là kết quả chấp nhận được.

## 3. Quyết định

### 3.1 Micrometer và OTLP, không dùng Java agent

`spring-boot-starter-opentelemetry` trong mọi app, gửi OTLP tới collector.

| Cách | Được | Mất |
|---|---|---|
| **Starter của Boot (chọn)** | Cùng phiên bản với Boot, cấu hình trong `application.yml`, viết được test | Không tự có span cho câu SQL |
| OpenTelemetry Java agent | Tự đo JDBC, Redis, Kafka, HTTP | Thêm RAM cho mười container; vẫn phải tự viết phần nối qua outbox |
| Chỉ correlation ID trong log | Rẻ nhất | Không thấy thời gian chờ, không đạt tiêu chí của lộ trình |

### 3.2 Một hành trình, một trace

Đơn hàng chờ trong database nhiều lần: trong outbox, trong `payment_attempts`, trong `shipments`, và khi chờ người mua bấm thanh toán. Mỗi chỗ chờ lưu ngữ cảnh dạng `{"traceparent":"00-…"}`, rồi job hay request sau đó tiếp tục trace đó.

- Đơn nhớ trace của checkout đã tạo ra nó (`orders.trace_context`). Mọi lệnh và event về sau thuộc trace này.
- Thao tác "Thanh toán" và "Xác nhận" là request riêng, có trace riêng. Span của chúng mang tag `order.id`, nên tìm được từ mã đơn.
- Span của outbox bắt đầu lúc dòng được **ghi**, không phải lúc được gửi, để thấy thời gian message chờ.
- Thiếu ngữ cảnh hoặc ngữ cảnh hỏng thì công việc vẫn chạy, chỉ là không có trace.

`spring.kafka.listener.observation-enabled` bật. `spring.kafka.template.observation-enabled` giữ tắt, vì nó sẽ ghi đè `traceparent` mà outbox đã đặt.

### 3.3 Nhiễu phải tắt

Outbox quét mỗi 200 ms, nên span của job theo lịch sẽ lấn át mọi thứ khác. Tắt observation của `tasks.scheduled.execution` và `spring.security`.

### 3.4 Một công tắc, mặc định tắt

- `grafana/otel-lgtm:0.44.0` trong Compose, profile `observability`, `mem_limit: 2g`. Đây là image cho demo, không phải cho production.
- Biến `TELEMETRY_ENABLED` (mặc định `false`) bật gửi trace và metrics ở cả mười app. `docker compose up` như cũ không tốn thêm RAM và CI không đổi.
- Lấy mẫu 100% (`TRACING_SAMPLING`, mặc định `1.0`): demo cần tìm được mọi đơn. Chi phí được đo, không đoán (mục 3.7).

### 3.5 Log: có trace id, chưa đưa vào Loki

Boot tự thêm trace id vào log khi có tracing, nên `docker compose logs | grep <traceId>` cho log của một đơn trên mọi service. Đưa log vào Loki cần thêm thư viện appender ngoài BOM của Boot và `logback-spring.xml` ở mười app. Để lại vì chưa kịch bản nào cần tới.

### 3.6 Metrics, dashboard và SLO

Metrics của hạ tầng (HTTP, HikariCP, Tomcat, JVM, Kafka client, Resilience4j) lấy từ Boot. Metrics nghiệp vụ tự viết:

| Tên Micrometer | Loại | Ý nghĩa |
|---|---|---|
| `marketplace.outbox.unsent`, `marketplace.outbox.oldest.age` | gauge | Message chờ Kafka, và chờ bao lâu |
| `marketplace.dead.letters{topic}` | counter | Message vào dead-letter topic |
| `marketplace.order.events{type}` | counter | Đơn đổi trạng thái |
| `marketplace.orders.waiting{status}` | gauge | Đơn đang chờ Inventory (`PENDING`) hay chờ Payment (`PAYING`) |
| `marketplace.order.reservation` | histogram | Từ lúc đặt đơn tới lúc giữ được hàng |
| `marketplace.payments.open{status}` | gauge | Lần thử `PENDING`, `NEEDS_REVIEW` |

Gauge đọc database mỗi lần xuất (10 s), nên mỗi câu truy vấn phải có index một phần.

Hai dashboard: **"Đơn hàng và Saga"** (nghiệp vụ) và **"Service"** (RED cho từng service, rồi pool, thread và breaker).

SLO *(đề xuất của người viết, dựa trên baseline trước giai đoạn 6: checkout p95 87 ms, p99 419 ms)*:

| SLO | Mục tiêu |
|---|---|
| Checkout thành công (không phải `5xx`) | 99,5% |
| Checkout trả lời dưới 250 ms | 95% |
| Đơn giữ được hàng trong 1 s | 95% |

### 3.7 Chi phí phải được đo

So cùng một bản build, cùng máy, `TELEMETRY_ENABLED` tắt và bật, mỗi bên ba lần, lấy trung vị. Nếu p95 checkout tăng quá 20% thì hạ `TRACING_SAMPLING` mặc định và ghi lý do.

### 3.8 Bốn số liệu phải điều tra

| # | Hiện tượng | Nghi vấn ban đầu | Cách kiểm chứng |
|---|---|---|---|
| D1 | `GET /api/cart` thỉnh thoảng treo 10 s | Lời gọi lấy token từ Keycloak không có timeout | Test với endpoint token bị treo; span của lời gọi lấy token |
| D2 | K2: người thua p95 1,4 s, người thắng 278 ms | Chờ thread Tomcat hoặc kết nối HikariCP | `hikaricp.connections.pending`, `tomcat.threads.busy`, trace của người thua |
| D3 | p99 `PENDING` → `RESERVED` dao động 526–1.930 ms | Outbox gửi tối đa 100 dòng mỗi 200 ms rồi nghỉ, kể cả khi còn việc | `marketplace.outbox.unsent` vượt 100 dưới tải baseline |
| D4 | Order bị `kill`: đơn đi tiếp sau 43 s, lần khác 89 s | Group Kafka chờ hết session timeout (mặc định 45 s) của consumer đã chết | Đo năm lần, đối chiếu log rebalance |

### 3.9 Breaker cho Catalog và Cart

| Route | Timeout | Mã tính là lỗi | Vì sao |
|---|---|---|---|
| Catalog | 2 s (`GATEWAY_CATALOG_TIMEOUT`) | 500, 502, 503, 504 | Chỉ đọc database của chính nó, như Inventory |
| Cart | 5 s (`GATEWAY_CART_TIMEOUT`) | 502, 504 | Cart trả `503` khi **Catalog** chết; mở breaker vì lý do đó sẽ chặn cả việc xem giỏ |

Breaker không trộn lẫn hai route. Khi breaker từ chối hoặc lời gọi lỗi kết nối, người gọi nhận `503` ProblemDetail. Trước đây Catalog không kết nối được thì trả `502`: đây là thay đổi hành vi, ghi vào README. Không thêm proxy Toxiproxy; Catalog treo được giả lập bằng `docker compose pause catalog`.

## 4. Phần làm dở có sẵn

Trên nhánh `phase-6` đã có khoảng 26 file chưa commit. Đã chạy thử trên bản chép tạm ngày 2026-12-19:

- Đã có: lưu và nối trace qua outbox, `TraceContexts`, trace của đơn, `OutboxMetrics`, `OrderMetrics`, bộ đếm dead-letter, `ServiceToken` (gom bốn đoạn code trùng, thêm timeout), ba migration.
- **Không biên dịch được:** `TraceContexts` dùng `Span.Kind.INTERNAL`, Micrometer Tracing không có hằng số này.
- Sửa chỗ đó thì cả repo biên dịch. `OutboxTests` và `ConsumerTests` (13 test) vẫn lỗi vì context test thiếu bean `TraceContexts`. Test của gateway xanh, và các test được chọn ở cart, payment, shipping, order cũng xanh. Chưa chạy toàn bộ `verify`.
- Payment và Shipping mới có cột trong database, chưa có code dùng. Chưa có test mới nào, chưa có cấu hình, Compose hay dashboard.

Kế hoạch giữ thiết kế của phần này và làm tiếp.

`checkout-baseline-phase-6-before.json` có 20 trong 12.348 giỏ không rỗng trong 5 s, nên ngưỡng của nó trượt. Suy từ mốc thời gian: container được tạo lúc 01:03:29, file ghi lúc 01:07:28 sau khoảng ba phút chạy, nên phép đo bắt đầu khi stack mới lên chưa đầy một phút. Vì vậy file này chỉ để tham khảo, không làm mốc so sánh.

## 5. Tiêu chí hoàn thành

**6a — Trace**
1. `scripts/trace-order.sh` đưa một đơn tới `DELIVERED` rồi xác nhận một trace chứa đủ tám service: gateway, order, inventory, payment, wallet-provider, shipping, cart, notification.
2. `smoke.sh` xanh trong ba trường hợp: telemetry tắt; telemetry bật; telemetry bật nhưng collector không chạy.

**6b — Dashboard và breaker**
3. `scripts/check-dashboards.sh` xác nhận mọi truy vấn trên hai dashboard đều trả dữ liệu.
4. Catalog treo thì `/api/products` trả `503` nhanh sau khi breaker mở, và breaker của Cart vẫn đóng khi Cart trả `503`.

**6c — Dùng nó**
5. Số liệu chi phí telemetry trong journal.
6. K1–K6 chạy lại; ảnh K4, K5 và một trace trong README.
7. D1–D4 có kết luận và bằng chứng trong journal.
8. ADR-008 (trace qua những chỗ chờ trong database), README, hướng dẫn và mục 9 của thiết kế tổng được cập nhật.

## 6. Giới hạn chấp nhận trước

- K6 đọc lại toàn bộ message, nên trace của đơn cũ có thêm span của lần đọc lại. Trạng thái nghiệp vụ không đổi.
- Trace của một đơn có thể dài bằng hạn chót thanh toán cộng thời gian giao hàng. Trace chỉ đủ khi đơn đã đi hết.
- Grafana mở không cần đăng nhập. Chỉ dùng cục bộ.
