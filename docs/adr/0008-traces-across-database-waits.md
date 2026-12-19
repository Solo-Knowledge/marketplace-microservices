# ADR-008: Trace đi qua những chỗ chờ trong database

- Ngày: 2026-12-19
- Trạng thái: chấp nhận
- Thiết kế chi tiết: mục 3.1–3.4 của [spec giai đoạn 6](../superpowers/specs/2026-12-19-giai-doan-6-observability-chiu-loi-design.md)
- Liên quan: [ADR-003](0003-transactional-outbox.md) (cột `tracingspancontext` của outbox), [journal giai đoạn 6](../journal/phase-6-observability-and-resilience.md)

## Context

Một đơn hàng không đi một mạch từ service này sang service khác. Nó **dừng lại trong database** nhiều lần:

- trong bảng `outbox` của bên gửi, tới khi `OutboxPublisher` quét tới (mặc định mỗi 200 ms, lâu hơn khi Kafka chết);
- trong `payment_attempts`, tới khi job của payment gọi ví (và gọi lại khi ví không trả lời);
- trong `shipments`, tới khi job của shipping chuyển vận đơn sang bước sau (mặc định 30 s rồi 60 s);
- trong `orders`, khi chờ người mua bấm thanh toán hay người bán xác nhận.

Tracing chuẩn (W3C `traceparent` trong header HTTP và header Kafka) chỉ nối được những chỗ có một lời gọi đang chạy. Khi việc được ghi vào một dòng rồi một job khác, ở một lúc khác, đọc dòng đó ra, ngữ cảnh trace bị mất: job chạy trong thread của scheduler, không có request nào mang `traceparent` tới. Kết quả là mỗi đơn rơi thành nhiều mảnh trace rời nhau, và đúng phần cần nhìn nhất (đơn chờ ở đâu, bao lâu) lại không hiện ra.

Hai câu hỏi của giai đoạn 6 là "một đơn đã đi qua đâu, chờ ở đâu?" và "hệ thống có khoẻ không?". Câu đầu cần trả lời được bằng cách mở **một** thứ.

## Decision

**Mỗi chỗ chờ trong database lưu ngữ cảnh trace của việc đang chờ, và job đọc dòng đó ra thì tiếp tục đúng trace ấy. Cả hành trình của một đơn, từ checkout tới `DELIVERED`, là một trace.** Code: [`TraceContexts`](../../common/src/main/java/com/marketplace/common/tracing/TraceContexts.java).

- Dạng lưu là JSON `{"traceparent":"00-…"}`, trong cột `VARCHAR(512)`: `outbox.tracingspancontext` (mọi service có outbox), `orders.trace_context`, `payment_attempts.trace_context`, `shipments.trace_context`. Chưa kiểm chứng: dạng này có khớp với dạng Debezium Outbox Event Router đọc từ cột `tracingspancontext` hay không (Debezium có thể đọc theo dạng văn bản `java.util.Properties`, `traceparent=00-…`). Khi chuyển sang CDC (mục 10 của thiết kế tổng) phải kiểm tra định dạng cột mà Debezium đọc.
- Đơn nhớ trace của checkout đã tạo ra nó. Lệnh và event về sau của đơn (`TraceContexts.continuing`) đi tiếp trong trace đó, kể cả khi chúng sinh ra từ một request khác.
- "Thanh toán" và "Xác nhận" là request riêng của người dùng, có trace riêng của chúng; span mang tag `order.id`, nên tìm được từ mã đơn. Phần việc chúng gây ra trên đơn vẫn nối vào trace của hành trình.
- Span của outbox (`outbox <type>`, kiểu `PRODUCER`) **bắt đầu lúc dòng được ghi**, không phải lúc được gửi, nên độ dài của nó chính là thời gian message chờ trong bảng. `traceparent` của span này đi trong header Kafka; consumer có `spring.kafka.listener.observation-enabled` nên tiếp tục từ đó. `spring.kafka.template.observation-enabled` giữ tắt vì nó sẽ ghi đè header mà outbox đã đặt.
- **Thiếu ngữ cảnh, hay ngữ cảnh hỏng, không bao giờ làm hỏng việc.** Dòng cũ có cột `NULL` (đơn tạo trước giai đoạn 6), JSON đọc không ra, `traceparent` sai định dạng: job vẫn chạy, chỉ không có span.

### Vì sao lưu ngữ cảnh trong database

Đó là chỗ duy nhất còn lại khi việc chờ. Thread đã kết thúc, request đã trả lời, process có thể đã khởi động lại (ngữ cảnh nằm trên dòng chứ không nằm trong bộ nhớ, nên về nguyên tắc process chạy lại vẫn tiếp tục được trace cũ; trường hợp `kill` rồi chạy lại chưa được kiểm tra riêng). Ghi cột trong **cùng transaction** với dòng dữ liệu nên ngữ cảnh và việc cần làm không bao giờ lệch nhau, đúng lý do outbox tồn tại (ADR-003).

### Vì sao một trace cho cả hành trình, không phải nhiều trace có liên kết

OpenTelemetry có span link: mỗi đoạn một trace riêng, trỏ về trace trước. Cách đó đúng hơn về ngữ nghĩa ("job này không phải con của request kia"), nhưng:

- Grafana và Tempo hiển thị một trace thành một biểu đồ thác nước; link chỉ là đường dẫn sang trace khác. Người trực phải nhảy qua năm, sáu trace để thấy một đơn, và khoảng chờ giữa hai trace không hiện trên trục thời gian nào.
- `scripts/trace-order.sh` kiểm tra tiêu chí 6a ("một trace chứa đủ tám service") bằng một lần đọc Tempo. Với link thì phải duyệt đồ thị.
- Câu hỏi cần trả lời là "chờ ở đâu, bao lâu". Một trục thời gian chung trả lời câu đó trực tiếp.

### Vì sao starter của Boot, không phải Java agent

`spring-boot-starter-opentelemetry` (Micrometer Tracing và Micrometer metrics, xuất OTLP) thay vì OpenTelemetry Java agent:

- Cùng phiên bản với Boot, cấu hình trong `application.yml`, viết được test (ví dụ `OrderTraceTests`, `WalletCallTests` kiểm tra lời gọi ví nằm trong trace của lệnh).
- Agent tự đo JDBC, Redis, Kafka, HTTP, nhưng thêm RAM cho mười container (các app đã sát `mem_limit`, xem journal), và **vẫn không nối được qua outbox**: phần nối qua database phải tự viết dù dùng cách nào.
- Cái mất: không có span cho từng câu SQL. Khoảng hở trong trace (thời gian không có span con) phải tự đọc.

Một công tắc: `TELEMETRY_ENABLED` (mặc định `false`) chỉ bật **export** OTLP (`management.tracing.export.otlp.enabled` và `management.otlp.metrics.export.enabled`). Span và ngữ cảnh vẫn được tạo và truyền khi tắt, nên `trace_context` luôn được ghi; dùng `management.tracing.export.enabled` thì tắt cả việc truyền ngữ cảnh, đã thử: hai test của `WalletCallTests` đỏ, và đơn tạo khi telemetry tắt có `trace_context` rỗng.

## Consequences

Được:

- Mở một trace là thấy đơn đi qua tám service và chờ ở đâu. Trên runner GitHub Actions (4 lõi, 15 GiB), `trace-order.sh` thấy một trace 49–56 span qua đủ tám service; chờ outbox lâu nhất 197–585 ms giữa các lần chạy.
- Chính cách này tìm ra một nguyên nhân bỏ ngỏ: request treo 10 s là JVM của order dừng trong Full GC, thấy được nhờ khoảng hở trước span server và span outbox đứng 10 s ([journal](../journal/phase-6-observability-and-resilience.md), Task 8).
- Collector chết không làm hỏng nghiệp vụ: `smoke.sh` xanh khi `lgtm` tắt (đo trên runner).

Mất, và giới hạn đã biết:

- **Trace dài.** Một trace kéo dài bằng thời gian đơn đi hết: tới 15 phút hạn thanh toán cộng thời gian giao hàng. Trace chỉ đủ khi đơn đã xong; đơn đang chờ cho một trace dở dang. Trace của `trace-order.sh` với độ trễ giao hàng mặc định dài khoảng 1 phút 33 giây.
- **Trace thay đổi khi đọc lại message.** K6 đưa offset về đầu và đọc lại toàn bộ; consumer tiếp tục từ `traceparent` trong header, nên trace của đơn cũ có thêm span của lần đọc lại. Trạng thái nghiệp vụ không đổi, chỉ trace đổi.
- Lấy mẫu 100% (`TRACING_SAMPLING=1.0`) để tìm được mọi đơn. Quyết định lấy mẫu nằm ở checkout; mọi đoạn sau theo cờ trong `traceparent` đã lưu. Chi phí đo trên runner: p95 checkout +8%, p50 +56%, throughput −24%, trên máy đã bão hoà CPU; chưa đo trên máy local.
- Mỗi chỗ chờ mới phải nhớ lưu `trace_context` (checklist ở [development.md](../guides/development.md)). Quên thì việc vẫn chạy, chỉ trace bị đứt; không test chung nào bắt được.
- Không có span cho SQL (xem trên).

## Đối chiếu với production

Nội dung này là cách phổ biến chứ không phải số liệu đo:

- Debezium Outbox Event Router đọc `traceparent` từ cột `tracingspancontext` và đặt vào header Kafka: cùng ý tưởng "ngữ cảnh đi theo dòng outbox".
- Với hàng đợi việc nằm trong database (job queue), nhiều thư viện lưu `traceparent` cùng job và tiếp tục khi chạy; đa số dùng span link thay vì cùng một trace, vì job có thể chạy rất lâu sau đó và trace quá dài làm khó lưu trữ, lấy mẫu theo đuôi (tail sampling).
- Production thường lấy mẫu thấp hơn nhiều và quyết định ở collector (tail sampling); ở đây lấy mẫu đầu 100% vì là demo cục bộ.

## Alternatives

| Hướng | Vì sao không chọn |
|---|---|
| Nhiều trace nối bằng span link | Phải nhảy qua nhiều trace; khoảng chờ giữa hai trace không hiện trên trục thời gian nào |
| Không nối qua database (chỉ HTTP, Kafka) | Đúng phần cần thấy (chờ trong outbox, payment, shipping) biến mất |
| OpenTelemetry Java agent | Thêm RAM cho mười container sát `mem_limit`; vẫn phải tự nối qua outbox |
| Chỉ correlation ID trong log | Không thấy thời gian chờ; không đạt tiêu chí của lộ trình |
| Bảng riêng lưu ngữ cảnh trace | Thêm một lần ghi và một chỗ có thể lệch; cột trên chính dòng đang chờ ghi cùng transaction |
