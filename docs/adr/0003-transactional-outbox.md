# ADR-003: Transactional Outbox tự viết

- Ngày: 2026-12-10
- Trạng thái: chấp nhận
- Thiết kế chi tiết: mục 6.3.4 của [thiết kế tổng](../superpowers/specs/2026-12-08-marketplace-microservices-design.md), mục 6.3 và 6.4 của [spec giai đoạn 4](../superpowers/specs/2026-12-09-giai-doan-4-event-driven-saga-design.md)

## Context

Giai đoạn 3 để lại bốn trường hợp mất nhất quán ([journal giai đoạn 3](../journal/phase-3-service-split.md#mất-nhất-quán-chưa-vá-chờ-giai-đoạn-4)):

| # | Tình huống ở giai đoạn 3 | Kết quả |
|---|---|---|
| M1 | Payment đã thu tiền nhưng trả lời sau timeout 2 s | Khách mất tiền, đơn bị huỷ |
| M2 | Thu tiền xong, commit hàng thất bại sau hết số lần retry | Đơn `PAID`, hàng kẹt ở `reserved` |
| M3 | Release thất bại sau khi huỷ đơn | Hàng kẹt ở `reserved` |
| M4 | Monolith chết giữa giữ hàng và thu tiền | Đơn kẹt `PENDING`/`RESERVED`, hàng kẹt |

Cả bốn có chung một gốc: **ghi hai nơi**. Monolith đổi trạng thái đơn trong database của mình, rồi gọi HTTP sang service khác. Hai việc này không nằm trong một transaction, nên lỗi ở giữa (timeout, retry hết lượt, process chết) để lại một bên đã đổi, một bên chưa.

Giai đoạn 4 chuyển Saga sang Kafka. Nếu chỉ thay lời gọi HTTP bằng `kafkaTemplate.send()` thì vẫn ghi hai nơi: commit database rồi gửi Kafka (process chết giữa hai việc thì mất lệnh), hoặc gửi Kafka rồi commit (rollback thì lệnh đã đi mà trạng thái chưa đổi). Cần một cách để thay đổi dữ liệu và message cần gửi được ghi **cùng một transaction**.

Ràng buộc: mỗi giai đoạn chỉ thêm một nhóm công nghệ chính, ở giai đoạn 4 là Kafka; máy khoảng 15 GB RAM; một người làm.

## Decision

**Transactional Outbox tự viết, đặt trong module `common`**, dùng ở mọi service phát message (4a: order, inventory, payment; 4c thêm shipping). Mã: [`Outbox`](../../common/src/main/java/com/marketplace/common/messaging/Outbox.java), [`OutboxPublisher`](../../common/src/main/java/com/marketplace/common/messaging/OutboxPublisher.java), [`OutboxCleanup`](../../common/src/main/java/com/marketplace/common/messaging/OutboxCleanup.java).

**Ghi.** `Outbox.append(topic, key, type, payload)` chèn một dòng vào bảng `outbox` của service, trong transaction đang mở. Gọi hàm này mà không có transaction thì ném `IllegalStateException` (test `append_outsideTransaction_throws`). Transaction rollback thì dòng outbox cũng mất (`append_rolledBack_leavesNoRow`). Bảng dùng tên cột của Outbox Event Router (Debezium), cộng hai cột riêng:

```
outbox(id UUID PK, seq BIGINT GENERATED ALWAYS AS IDENTITY, aggregatetype (= topic), aggregateid (= key = orderId),
       type, payload JSONB, tracingspancontext NULL, created_at, sent_at NULL)
```

- `seq` để gửi đúng thứ tự ghi: mọi dòng ghi trong cùng một transaction có cùng `created_at`, vì `now()` của PostgreSQL trả về lúc bắt đầu transaction.
- `sent_at` để đánh dấu đã gửi và để dọn.
- `tracingspancontext` để sẵn cho giai đoạn 6, hiện chưa ghi gì.
  *Đính chính 2026-12-19: từ giai đoạn 6 cột này được ghi (`{"traceparent":"00-…"}`) và `OutboxPublisher` tiếp tục trace từ đó; xem [ADR-008](0008-traces-across-database-waits.md).*

**Gửi.** `OutboxPublisher.publishBatch()` chạy mỗi `marketplace.outbox.poll-interval`; không đặt thuộc tính này thì lấy biến môi trường `OUTBOX_POLL_INTERVAL` (Compose truyền cho order, inventory và payment), mặc định 200 ms. Mỗi lượt:

1. Mở một transaction và gọi `pg_try_advisory_xact_lock(4815162342)`. Không lấy được khoá thì bỏ lượt.
2. Đọc tối đa 100 dòng chưa gửi theo `seq`.
3. Gửi lần lượt lên Kafka với key là `aggregateid`, header `message-id` (= `id` của dòng) và `message-type` (= `type`). Nếu `send()` báo lỗi ngay (chờ metadata của topic quá `max.block.ms`, message quá lớn) thì dừng, không gửi các dòng sau. Rồi đợi Kafka xác nhận từng message đã gửi theo thứ tự (`marketplace.outbox.ack-timeout`, 10 s), dừng ở message lỗi đầu tiên.
4. Đặt `sent_at` cho các dòng **liền nhau từ đầu lô** đã được xác nhận; dừng ở dòng lỗi đầu tiên. Dòng lỗi và các dòng sau nó được gửi lại ở lượt sau.

Producer bật `enable.idempotence` và `acks=all`. Mỗi topic 3 partition, key luôn là `orderId`, nên mọi message của một đơn nằm trên một partition và giữ thứ tự.

**Dọn.** `OutboxCleanup` chạy mỗi giờ, xoá dòng đã gửi quá `marketplace.outbox.retention` (mặc định 24 giờ).

**Bên nhận idempotent** ([`IdempotentConsumer`](../../common/src/main/java/com/marketplace/common/messaging/IdempotentConsumer.java)). Trong một transaction: ghi `message-id` vào `processed_messages` (đã có thì bỏ qua message), đổi dữ liệu nghiệp vụ, ghi outbox nếu cần, commit. Offset chỉ được commit sau đó. Mỗi service còn kiểm tra trạng thái (đơn không còn `PAYING` thì bỏ qua kết quả thanh toán), là lớp bảo vệ thứ hai cho bản trùng mang `message-id` khác. Lỗi chia ba loại (spec giai đoạn 4, mục 4.4): message hỏng vào `<topic>-dlt` ngay; lỗi tạm thời của hạ tầng được thử lại không giới hạn, giãn cách tới 30 s; lỗi khác thử lại 3 lần rồi vào `<topic>-dlt`.

### At-least-once: những chỗ có thể gửi trùng

Outbox chỉ hứa **ít nhất một lần**. Các chỗ một message có thể tới Kafka hai lần:

1. **Kafka đã nhận nhưng transaction đánh dấu `sent_at` không commit được** (database rớt, service chết ngay sau khi gửi). Lượt sau đọc lại đúng các dòng đó và gửi lại, với cùng `message-id`.
2. **Kafka nhận nhưng xác nhận không về kịp** (quá 10 s, mạng chập chờn). Publisher coi như lỗi, lượt sau gửi lại. Idempotence của producer chỉ chống trùng trong một phiên producer với các lần retry của chính nó, không chống được việc publisher tự gửi lại một bản ghi ở lượt sau.
3. **Lô lỗi giữa chừng.** Dòng thứ k lỗi thì các dòng sau nó, dù Kafka có thể đã nhận, vẫn bị gửi lại ở lượt sau.

Ở phía nhận, consumer xử lý xong rồi chết trước khi commit offset thì message được đọc lại. Cả bốn trường hợp mang cùng `message-id`, nên `processed_messages` chặn được. Kiểm tra trạng thái chặn trường hợp còn lại: hai message khác `message-id` nhưng cùng nghĩa. Script [`k6-duplicate-replay.sh`](../../scripts/k6-duplicate-replay.sh) đọc lại toàn bộ topic từ đầu cho mọi consumer group và so trạng thái trước, sau: y hệt ([journal giai đoạn 4](../journal/phase-4-event-driven-saga.md)).

Ngược lại, outbox **không bao giờ mất** message đã commit: dòng chỉ được đánh dấu sau khi Kafka xác nhận (`publishBatch_kafkaPaused_keepsRowsUnsent_thenSendsThemAfterResume`).

### Vì sao dùng `pg_try_advisory_xact_lock`

Khi chạy nhiều instance một service (HPA ở giai đoạn 8), hai publisher cùng đọc một lô sẽ gửi trùng, và có thể gửi sai thứ tự (instance A gửi dòng 1–100, instance B gửi dòng 50–150 xen vào). Cần một khoá để mỗi lúc chỉ một instance gửi.

- **Advisory lock thay cho `SELECT … FOR UPDATE SKIP LOCKED`:** `SKIP LOCKED` cho hai instance chia nhau các dòng, nhanh hơn nhưng phá thứ tự theo key, vì hai dòng của một đơn có thể nằm ở hai lô gửi song song.
- **Biến thể theo transaction (`_xact_`) thay cho `pg_try_advisory_lock` mà thiết kế tổng ghi:** kết nối lấy từ pool. Khoá theo session sống theo kết nối, nên một lần quên mở khoá (hay một exception trước dòng mở khoá) để khoá dính trên kết nối đó, trả về pool và chặn mọi lượt gửi sau. Khoá theo transaction tự nhả khi commit hoặc rollback.
- **`try` thay cho chờ:** instance không lấy được khoá thì bỏ lượt, không xếp hàng giữ kết nối.

Mỗi service có database riêng, nên khoá chỉ có nghĩa trong một service; hằng số khoá giống nhau ở mọi service không gây đụng nhau. Test `publishBatch_whileAnotherTransactionHoldsTheLock_sendsNothing` kiểm tra hành vi bỏ lượt.

Cái giá: transaction giữ khoá mở trong lúc chờ Kafka xác nhận, và giữ một kết nối database trong lúc đó. Khi Kafka chết, mỗi lượt giữ khoảng 10 s (đợi xác nhận message đầu tiên rồi dừng), cộng thêm tới `max.block.ms` khi `send()` phải chờ metadata của topic (metadata chưa có vì service khởi động lúc Kafka chết, hoặc topic không có traffic quá 5 phút). Mỗi service đặt `spring.kafka.producer.properties.max.block.ms: 5000` (mặc định của Kafka là 60 s), và lượt gửi dừng ngay ở `send()` lỗi đầu tiên, nên một lượt bị chặn tối đa khoảng 5 s ở bước này. Các job `@Scheduled` khác (hạn thanh toán, hết hạn giữ hàng, chạy lần thanh toán) không phải chờ publisher, vì mỗi service chạy job trên 4 luồng (`spring.task.scheduling.pool.size: 4`; mặc định của Boot là 1). Với một instance và một lô 100 dòng, chi phí này nhỏ; nó là một lý do để chuyển sang CDC ở mục dưới.

## Consequences

Được:

- **M2, M3, M4 không còn xảy ra** (test và script ở [journal giai đoạn 4](../journal/phase-4-event-driven-saga.md)): lệnh `CommitStock`, `ReleaseStock` được ghi cùng transaction với lúc đơn đổi trạng thái, nên không thể mất, chỉ có thể đến muộn. Kafka chết thì checkout vẫn trả `200` và dòng outbox dồn lại; Kafka sống lại thì gửi hết theo thứ tự.
- Người đọc repo thấy toàn bộ cơ chế trong package `com.marketplace.common.messaging` (dưới 500 dòng Java, gồm cả phần consumer): at-least-once, thứ tự theo key, chỗ có thể gửi trùng.
- Không thêm container nào ngoài Kafka.

Mất:

- **Độ trễ.** Mỗi chặng đi qua outbox chờ trung bình nửa chu kỳ quét. Từ `PENDING` tới `RESERVED` là hai chặng (`ReserveStock` đi, `StockReserved` về): lúc không tải p50 khoảng 220 ms, p95 khoảng 350–365 ms (số liệu ở journal).
- **Database bị quét** mỗi 200 ms ở mọi service phát message, kể cả khi không có gì để gửi (index một phần trên dòng chưa gửi giữ chi phí này nhỏ).
- **Bên nhận phải idempotent**, và bảng `processed_messages` lớn dần: giai đoạn 4 không dọn, vì K6 đọc lại `order-events` (giữ vô hạn) từ đầu. Ghi là nợ.
- Thêm mã phải tự bảo trì (publisher, cleanup, phân loại lỗi), thay vì cấu hình một connector.

## Khi nào chuyển sang Debezium

Bảng outbox đã dùng tên cột của Outbox Event Router (`id`, `aggregatetype`, `aggregateid`, `payload`, `tracingspancontext`), nên chuyển một service sang Debezium không phải đổi schema hay đổi bên nhận. Chuyển khi gặp một trong các dấu hiệu sau:

- **Cần độ trễ thấp hơn chu kỳ quét.** CDC đọc WAL, message đi gần như ngay khi commit. Hạ chu kỳ quét xuống dưới 200 ms thì tăng tải lên database theo tỉ lệ nghịch.
- **Việc quét thành gánh nặng cho database:** nhiều service, nhiều instance, bảng outbox lớn; hoặc transaction giữ khoá trong lúc chờ Kafka bắt đầu tranh kết nối với request thật.
- **Cần gửi song song nhiều luồng mà vẫn giữ thứ tự theo key.** Publisher tự viết gửi tuần tự một lô; làm song song mà giữ thứ tự là tự viết lại phần lớn những gì Debezium đã có.
- **Nhiều service cần chung một nền tảng CDC** (đồng bộ read model, search index), khi đó chi phí vận hành Kafka Connect được chia cho nhiều việc.

Chưa chuyển vì: Kafka Connect thêm một JVM (ước khoảng 0,7–1 GB, chưa đo) và một hệ phải theo dõi (replication slot, WAL giữ lại khi connector chết), trong khi độ trễ vài trăm mili giây không ảnh hưởng K1, K4, K6. Thử CDC thật nằm ở mục 10 của thiết kế tổng: chạy Debezium song song với job tự viết cho Order trong profile `cdc`, đo độ trễ, tải lên PostgreSQL và RAM, rồi cập nhật trạng thái ADR này.

## Alternatives

| Hướng | Vì sao không chọn |
|---|---|
| Debezium + Outbox Event Router ngay ở giai đoạn 4 | Thêm Kafka Connect (một nhóm công nghệ thứ hai trong cùng giai đoạn), thêm RAM, che mất cơ chế mà dự án muốn trình bày. Để ở mục 10 |
| Gửi Kafka trực tiếp sau khi commit (`@TransactionalEventListener(AFTER_COMMIT)`) | Process chết giữa commit và gửi thì mất message: đúng M4 |
| Transaction của Kafka cùng transaction database (chained/"best effort 1PC") | Không phải transaction phân tán thật; vẫn có cửa sổ commit một bên. Kafka transactions chỉ bảo đảm exactly-once giữa các topic, không bao gồm PostgreSQL |
| Spring Modulith event publication registry, có externalization sang Kafka (đã dùng registry ở giai đoạn 2) | Chỉ monolith dùng Modulith; kéo nó vào mọi service chỉ để gửi message là thêm một framework. Cơ chế gửi, thứ tự và chỗ trùng nằm trong framework, đúng phần dự án muốn trình bày |
| `SELECT … FOR UPDATE SKIP LOCKED` cho nhiều instance gửi song song | Phá thứ tự theo `orderId` (xem trên) |
