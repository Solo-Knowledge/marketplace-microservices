# Giai đoạn 4 — Event-driven và Saga

Giai đoạn 4 chia ba mốc (4a, 4b, 4c), mỗi mốc một phần trong journal này. Thiết kế: [spec giai đoạn 4](../superpowers/specs/2026-12-09-giai-doan-4-event-driven-saga-design.md). Lý do các quyết định: [ADR-003](../adr/0003-transactional-outbox.md) (outbox tự viết), [ADR-004](../adr/0004-split-order-in-phase-4.md) (tách Order), [ADR-005](../adr/0005-orchestration-and-choreography.md) (orchestration và choreography).

## 4a — Xương sống Saga

### Đã xây

- **Kafka** (`apache/kafka:4.4.0`, KRaft, một broker), hai listener: `kafka:9092` trong Compose, `localhost:9094` cho máy host. Broker tắt tự tạo topic; service phát message tự khai báo topic của mình, service đọc tự khai báo `<topic>-dlt`. Mỗi topic 3 partition, key luôn là `orderId`.
- **Module `common`**: Transactional Outbox (ghi cùng transaction, job gửi mỗi 200 ms có advisory lock, dọn sau 24 giờ) và consumer idempotent (`processed_messages`, ba loại lỗi, dead-letter topic). Chi tiết ở [ADR-003](../adr/0003-transactional-outbox.md).
- **`order-service`** (cổng 8084, database `orders`): checkout, Saga với Inventory và Payment, bước người mua bấm thanh toán, hạn chót thanh toán (mặc định 15 phút), người mua huỷ đơn. Monolith mất package `order`; nó chỉ còn catalog và cart, cộng hai endpoint nội bộ cho Order và một consumer xoá giỏ khi nhận `OrderPlaced`.
- **`inventory-service`** nhận `ReserveStock`, `CommitStock`, `ReleaseStock` qua Kafka; có TTL lưới an toàn 24 giờ. Endpoint REST `/internal/reservations/**` bị xoá.
- **`payment-service`** nhận `ChargePayment` qua Kafka, ghi lần thử (`payment_attempts`), một job gọi "ví". Ở 4a, ví là một class giả trong cùng process: trên 10.000 thì `INSUFFICIENT_FUNDS`. 4b thay bằng `wallet-provider`.
- **Gateway** có route Order (timeout 10 s, circuit breaker không đếm `503`); route monolith hạ timeout từ 30 s xuống 10 s.
- **Web**: nhãn trạng thái mới, nút "Thanh toán" và "Huỷ đơn", đồng hồ đếm ngược tới hạn chót.
- **Script**: `smoke.sh` viết lại cho luồng bất đồng bộ, [`demo-outage-recovery.sh`](../../scripts/demo-outage-recovery.sh), [`k6-duplicate-replay.sh`](../../scripts/k6-duplicate-replay.sh), [`pending-to-reserved.sh`](../../scripts/pending-to-reserved.sh) (đo thời gian `PENDING` → `RESERVED`).

Luồng của một đơn (mỗi mũi tên qua Kafka là một chặng outbox):

```
checkout ──► PENDING ──ReserveStock──► inventory
                │   ◄──StockReserved────┘          (hoặc StockReservationFailed → CANCELLED(OUT_OF_STOCK))
                ▼
            RESERVED ── người mua bấm thanh toán ──► PAYING ──ChargePayment──► payment
                │                                     │   ◄──PaymentSucceeded──┘  → PAID ──CommitStock──► inventory
                │                                     │   ◄──PaymentFailed────┘  → RESERVED (còn hạn) / CANCELLED(PAYMENT_EXPIRED) + ReleaseStock
                ├─ quá hạn (job mỗi 5 s) ──► CANCELLED(PAYMENT_EXPIRED) ──ReleaseStock──► inventory
                └─ người mua huỷ ─────────► CANCELLED(BUYER_CANCELLED) ──ReleaseStock──► inventory
PAID ── người bán xác nhận ──► SELLER_CONFIRMED
Mọi lần đổi trạng thái phát một event lên order-events; monolith nghe OrderPlaced để xoá giỏ.
```

### Quyết định trong lúc làm

Những chỗ spec để ngỏ hoặc phải điều chỉnh khi làm, mỗi chỗ chi phí đổi lại nhỏ:

- **Image Kafka `apache/kafka:4.4.0`**, cùng tag trong Compose và Testcontainers.
- **Payment giữ một `SecurityConfig` tối thiểu**: chỉ `/actuator/health/**` mở, mọi thứ khác bị từ chối. Spec 7.4 nói Payment "chỉ còn actuator", nhưng `common` kéo Spring Security vào classpath; không có filter chain riêng thì cấu hình mặc định của Boot trả `401` cho cả health check của Compose.
- **Thử lại khi gọi monolith lúc checkout**: `max-attempts: 2`, tức tối đa hai lần gọi (một lần thử lại).
- **`inProgress` trên web chỉ gồm `PENDING`, `RESERVED`, `PAYING`**, không có `SELLER_CONFIRMED` như spec 7.9: ở 4a chưa có Shipping, nên `SELLER_CONFIRMED` là trạng thái cuối và trang không cần tự hỏi lại. 4c thêm `SELLER_CONFIRMED`, `SHIPPING`.
- **Chưa có `trackingCode`** (cột và field): 4c thêm, vì message chỉ được thêm field.
- **order-service mở `/actuator/circuitbreakers` không cần token**, như monolith ở giai đoạn 3, để K5 lấy được trạng thái breaker của nó. Đây là dữ liệu demo chỉ chạy cục bộ; các endpoint actuator khác vẫn `401`.
- **Biến demo của outbox và Inventory tới được container**: `OUTBOX_POLL_INTERVAL` là giá trị dự phòng của `marketplace.outbox.poll-interval` ngay trong `OutboxPublisher` (một chỗ cho mọi service), Compose truyền nó cho order, inventory và payment, và truyền `INVENTORY_RESERVATION_TTL` cho inventory. Trước review cuối hai biến này không có tác dụng.
- **Job định kỳ chạy trên 4 luồng, producer chặn tối đa 5 s** (`spring.task.scheduling.pool.size: 4`, `max.block.ms: 5000` ở order, inventory và payment), và publisher dừng gửi ở `send()` lỗi đầu tiên. Nhờ vậy khi Kafka chết, publisher không giữ chân job hạn thanh toán, job trả hàng quá hạn và job thanh toán (ADR-003).
- **Cổng host của Toxiproxy cấu hình được** (`TOXIPROXY_API_PORT`, mặc định 8474), vì trên máy đo cổng 8474 đã bị một container khác chiếm. K5 chạy với `TOXIPROXY_API_PORT=8475`.

### Sửa sau review cuối

- **Trang đơn trên web không còn cần monolith.** Danh sách đơn của người mua lấy tên shop từ chính đơn (order-service đã trả `shopName`), không gọi `/api/shops`. Trang đơn của người bán vẫn hỏi catalog (monolith) để biết shop có phải của mình không: shop id không có trong token và order-service không biết shop. Khi catalog trả 5xx, trang vẫn liệt kê đơn và nút "Đã chuẩn bị hàng", tiêu đề lấy tên shop từ đơn (hoặc shop id nếu chưa có đơn) kèm một dòng báo. Không lộ đơn của ai khác, vì order-service chỉ trả đơn của chính người bán; catalog trả 4xx (shop không phải của mình) thì vẫn là trang lỗi như trước.
- **Inventory khoá dòng giữ hàng trước dòng tồn kho.** `CommitStock` và lần trả hàng của TTL cho cùng một đơn từng có thể cùng áp dụng (`reserved` bị trừ hai lần). Giờ cả hai đọc dòng `reservations` bằng `FOR UPDATE` trước khi khoá `stock_items`; bên đến sau không còn gì để chốt. Test: `ReservationServiceTests.commitWaitingOnAConcurrentRelease_ofTheSameOrder_changesNothing`.
- **Monolith đưa `OrderPlaced` thiếu `buyerId` hoặc `lines` vào `order-events-dlt` ngay**, như các listener khác (trước đó: thiếu `lines` thì thử lại 3 lần, thiếu `buyerId` thì bị đánh dấu đã xử lý mà không làm gì).
- **order-service V3**: index một phần `orders (payment_deadline) WHERE status = 'RESERVED'` cho job hạn thanh toán. Migration `trackingCode` của 4c vì vậy là V4.

### Vấn đề gặp phải

- **`docker compose start` ngay sau `kill` không làm gì.** Ở lần chạy đầu của `demo-outage-recovery.sh`, phần 2 (kill order-service ngay sau checkout) bật lại service quá sớm: Compose chưa thấy container đã dừng, nên `start` coi như không có việc, và order-service nằm chết. Script giờ chờ tới khi Compose thấy container không chạy rồi mới `start`.
- **Kịch bản K6 ban đầu có thể "đạt" mà không đọc lại gì.** Bản đầu của `k6-duplicate-replay.sh` bỏ output của lệnh đặt lại offset và không kiểm tra gì sau đó, nên "Snapshots are identical" có thể đúng chỉ vì consumer không đọc lại message nào. Review bắt được; script giờ kiểm tra trước khi đặt lại (lag 0), ngay sau khi đặt lại (offset 0, lag bằng số message đã có), và sau khi chạy lại (lag 0, offset ít nhất bằng số cũ).
- **Ngưỡng của baseline quá lỏng.** `checkout-baseline.js` chỉ có `checks rate>0.99` gộp mọi kiểm tra, nên tới 1% đơn không ở `PENDING` vẫn qua. Thêm hai metric `orders_pending` và `carts_emptied_within_5s`, mỗi metric ngưỡng `rate==1`.
- **Script baseline phải đổi** (spec 9.3): giỏ chỉ được xoá sau khoảng trễ của outbox, nên lặp "thêm sản phẩm, checkout" liên tục sẽ checkout lại sản phẩm cũ và tạo đơn trùng. Mỗi vòng giờ chờ giỏ rỗng (tối đa 5 s, không tính vào độ trễ checkout) rồi mới lặp. Hệ quả: throughput không so được với giai đoạn 3 (xem số liệu).

### M1–M4: trước và sau

Trước: bảng ở [journal giai đoạn 3](phase-3-service-split.md#mất-nhất-quán-chưa-vá-chờ-giai-đoạn-4). Sau 4a, lệnh và kết quả đi qua outbox cùng transaction với lúc đổi trạng thái, và bên nhận thử lại tới khi xong. Lệnh không thể mất, chỉ có thể đến muộn.

| # | Giai đoạn 3 | Sau 4a | Test chứng minh | Script |
|---|---|---|---|---|
| M1 | Payment thu tiền nhưng trả lời quá hạn: đơn huỷ, khách mất tiền | **Một phần ở 4a.** Order không bao giờ huỷ đơn `PAYING`, kể cả khi đã quá hạn; kết quả về lúc nào cũng được tính. Phần "ví trả lời chậm, gửi lại cùng mã, chỉ trừ một lần" thuộc 4b | `PaymentDeadlineTests.paying_pastDeadline_isNeverCancelled_thenPaid`, `deadlineJob_racingWithPay_neverCancelsAPayingOrder` | `demo-payment-timeout.sh` chờ 4b |
| M2 | Thu tiền xong, commit thất bại: đơn `PAID`, hàng kẹt `reserved` | `PAID` và `CommitStock` ghi trong cùng transaction; Inventory chết hay database chết thì lệnh được thử lại tới khi commit | `PaymentSagaTests.paymentSucceeded_movesToPaid_andWritesCommitStockInTheSameTransaction`; `InventoryCommandTests.commitStock_databaseDown_isRetriedUntilCommitted` | `smoke.sh` (đơn `PAID`, tồn kho đã chốt); `k6-duplicate-replay.sh` (3 đơn `COMMITTED`) |
| M3 | Release thất bại sau khi huỷ: hàng kẹt | Huỷ (người mua, quá hạn, thanh toán thất bại sau hạn) và `ReleaseStock` ghi cùng transaction; release được thử lại tới khi xong | `BuyerCancelTests.cancel_reserved_cancelsAsBuyerCancelled_andWritesReleaseStock`; `PaymentDeadlineTests.overdueReservedOrder_isCancelledAsPaymentExpired_andReleaseStockWritten`; `PaymentSagaTests.paymentFailed_afterDeadline_cancelsAsExpired_andWritesReleaseStock`; `InventoryCommandTests.releaseStock_databaseDown_isRetriedUntilReleased` | `smoke.sh` (huỷ đơn, tồn kho trở lại) |
| M4 | Monolith chết giữa chừng: đơn kẹt `PENDING`/`RESERVED`, hàng kẹt | Kafka chết: dòng outbox dồn lại, gửi hết theo thứ tự khi Kafka sống lại. Order chết: kết quả chờ trong Kafka, xử lý khi Order bật lại. Checkout ghi mọi đơn của mọi shop trong một transaction | `OutboxTests.publishBatch_kafkaPaused_keepsRowsUnsent_thenSendsThemAfterResume`; `ReservationSagaTests.repliesPublishedWhileListenerStopped_areProcessedAfterRestart`; `CheckoutTests.checkout_secondOrderFailsToSave_createsNoOrderAndNoOutboxRow` | `demo-outage-recovery.sh` phần 1 và 2 |

Lưới an toàn cho trường hợp Order mất dấu một đơn: Inventory trả về kho reservation còn `RESERVED` quá 24 giờ, và một `CommitStock` đến sau đó không đổi tồn kho mà ghi ERROR để đối soát tay (`ReservationServiceTests.releaseExpired_releasesOnlyReservationsOlderThanTtl`, `commitAfterTtlRelease_changesNothing`).

Khe hở "reserve và release của cùng đơn chạy đồng thời" mà giai đoạn 3 để lại cũng hết: mọi lệnh của một đơn nằm trên cùng partition và được xử lý tuần tự.

### K6: message trùng và sai thứ tự

**Test.** Mỗi consumer có test nhận cùng message hai lần:

| Consumer | Test |
|---|---|
| Khung chung (`common`) | `ConsumerTests.sameMessageIdTwice_isProcessedOnce`, `workThrows_rollsBackTheProcessedMark` |
| inventory | `InventoryCommandTests.reserveStock_sameMessageTwice_reservesOnceAndRepliesOnce`, `reserveStock_sameOrderWithNewMessageId_reservesOnce`, `releaseStock_returnsStockAndIsIdempotent` |
| order | `ReservationSagaTests.stockReserved_sameMessageTwice_appliedOnce`, `stockReserved_newMessageIdForReservedOrder_leavesDeadlineUnchanged`; `PaymentSagaTests.paymentSucceeded_twice_writesOneCommitStock` |
| payment | `PaymentAttemptTests.sameMessageTwice_recordsOnce` |
| monolith (xoá giỏ) | `OrderPlacedListenerTests.orderPlaced_sameMessageAgain_afterBuyerReAdded_keepsTheNewLine` |

Sai thứ tự: kết quả của một lần thử thanh toán cũ bị bỏ qua (`PaymentSagaTests.stalePaymentResult_isIgnored`), `StockReserved` đến khi đơn đã huỷ bị bỏ qua (`ReservationSagaTests.stockReserved_forCancelledOrder_isIgnored`). Trường hợp `ShipmentDelivered` đến trước `ShipmentDispatched` thuộc 4c.

Dead-letter topic: message hỏng vào `-dlt` ngay, không thử lại (`ConsumerTests.malformedPayload_goesToDltWithoutRetry`, `missingMessageIdHeader_goesToDlt`, `InventoryCommandTests.malformedCommand_goesToDlt`); database chết thì thử lại, không vào `-dlt` (`databaseDown_isRetriedNotDeadLettered`); lỗi khác thử 3 lần rồi vào `-dlt` (`unexpectedFailure_isRetriedThreeTimesThenDeadLettered`).

**Script** [`k6-duplicate-replay.sh`](../../scripts/k6-duplicate-replay.sh): chạy 3 đơn tới `SELLER_CONFIRMED`, 1 đơn `CANCELLED(BUYER_CANCELLED)`, 1 đơn `CANCELLED(OUT_OF_STOCK)`; chụp trạng thái (đơn, tồn kho, reservation, lần thử thanh toán, số dòng outbox mỗi service); dừng order, inventory, payment, monolith; đưa offset của cả bốn consumer group về đầu; bật lại, chờ lag 0, chụp lại. Lần chạy ngày 2026-12-10 (sau khi đã chạy baseline, nên topic đã có nhiều message):

```
After the reset: payment-service at offset 0, 18 messages to read again
After the reset: inventory-service at offset 0, 37198 messages to read again
After the reset: order-service at offset 0, 19520 messages to read again
After the reset: monolith at offset 0, 56736 messages to read again
...
Replay finished 80s into the script, 44s after the start
Snapshots are identical
K6 OK
```

Hơn 113 nghìn message được đọc lại mà không đổi một đơn, một dòng tồn kho, một lần thử thanh toán hay thêm một dòng outbox nào.

### Số liệu

Máy và cách đo như [giai đoạn 3](phase-3-service-split.md#so-với-baseline-giai-đoạn-2) (WSL2, khoảng 15 GB RAM, mọi container trên một máy). Đo ngày 2026-12-10, sau `docker compose up -d --build`, không `down -v` trước khi đo (volume còn dữ liệu của các lần chạy trước). Kết quả gốc: [checkout-baseline-phase-4.json](../../scripts/k6/results/checkout-baseline-phase-4.json), [k5-level-3-phase-4.json](../../scripts/k6/results/k5-level-3-phase-4.json), [k5-level-3-phase-4-rate-80.json](../../scripts/k6/results/k5-level-3-phase-4-rate-80.json).

**Độ trễ checkout qua gateway** ([checkout-baseline.js](../../scripts/k6/checkout-baseline.js): 20 người mua, 30 s tăng tải, 2 phút giữ, 30 s giảm):

| `POST /api/checkout` | Giai đoạn 3 | Giai đoạn 4a |
|---|---|---|
| p50 | 66,7 ms | 13,3 ms |
| p95 | 120,8 ms | 25,0 ms |
| p99 | 174,3 ms | 51,1 ms |
| Max | 1,59 s | 360 ms |
| Request HTTP lỗi | 0 / 66.158 | 0 / 64.506 |
| Đơn ở `PENDING` khi checkout trả lời | (không áp dụng) | 13.056 / 13.056 |

Checkout giờ chỉ đọc giỏ và tra sản phẩm ở monolith rồi ghi một transaction; giữ hàng và thanh toán chạy sau, nên nó nhanh hơn giai đoạn 3 khoảng 5 lần, dù vẫn đi qua gateway và kiểm tra JWT. Lần chạy đầu (trước khi thêm hai ngưỡng mới, xem "Vấn đề gặp phải") cho 12,5 / 19,5 / 26,8 ms; độ chênh giữa hai lần, nhất là ở p99, là nhiễu của máy, chưa phân tích.

**Throughput: ghi lại, không so được.** 10.194 checkout trong 120 s giữ tải, tức ≈ 85 checkout/giây (lần chạy đầu ≈ 92/giây); giai đoạn 3 là ≈ 204/giây. Con số thấp hơn **không** có nghĩa checkout chậm hơn: mỗi vòng lặp giờ còn chờ giỏ được xoá (trung bình một vòng 230 ms), nên mỗi người mua gửi ít checkout hơn. Chỉ so độ trễ.

**Thời gian từ `PENDING` tới `RESERVED`**: `updatedAt − createdAt` của `OrderReserved`, đọc từ outbox của Order (chính các dòng được gửi lên `order-events`) bằng [`pending-to-reserved.sh`](../../scripts/pending-to-reserved.sh). Đây là chi phí của hai chặng outbox (`ReserveStock` đi, `StockReserved` về), mỗi chặng chờ tới lượt quét kế tiếp (200 ms) cộng thời gian consumer nhận.

| Lúc đo | Số đơn | p50 | p95 | p99 | Max |
|---|---|---|---|---|---|
| Không tải, lần 1 (`pending-to-reserved.sh 50`) | 50 | 221,7 ms | 351,2 ms | 377,7 ms | 395,1 ms |
| Không tải, lần 2 | 50 | 219,6 ms | 365,2 ms | 375,9 ms | 377,6 ms |
| Trong lần chạy baseline | 13.056 | 271,5 ms | 344,5 ms | 1.930,2 ms | 2.954,2 ms |
| Baseline, lần chạy đầu | 13.909 | 276,2 ms | 374,6 ms | 525,8 ms | 2.197,5 ms |

p50 và p95 dưới tải gần như bằng lúc không tải: job quét không bị dồn. p99 thì khác hẳn giữa hai lần chạy baseline (526 ms và 1.930 ms) và **chưa được điều tra**; nghi vấn là các lượt quét bị chặn khi Kafka hay PostgreSQL chậm trong vài giây (trong lần chạy thứ hai có một quãng throughput tụt từ khoảng 100 xuống 70 vòng/giây), nhưng chưa có số liệu để khẳng định. Cần tracing ở giai đoạn 6.

**Thời gian phục hồi** ([`demo-outage-recovery.sh`](../../scripts/demo-outage-recovery.sh), lần chạy ngày 2026-12-10):

```
Recovery times:
  1 Kafka down: RESERVED 49s after Kafka start
  2 order service killed: RESERVED 43s after start
  3 monolith down: paid and confirmed, checkout 503, monolith healthy 9s after start
  4 order service down: catalog and cart 200, order service healthy 9s after start
DEMO OK
```

Phần 1 và 2 gồm thời gian JVM khởi động, broker bầu lại leader và consumer vào lại group; phần 1 dao động 5–49 s giữa các lần chạy. Đơn trong cả hai phần **không bị huỷ và không cần làm gì bằng tay**: chúng chờ ở `PENDING` rồi đi tiếp. Phần 3 và 4 cho thấy cô lập lỗi: monolith chết thì đơn đã có vẫn được thanh toán và xác nhận, checkout trả `503` (trên web cũng vậy, sau review cuối: xem "Sửa sau review cuối"); Order chết thì vẫn xem sản phẩm và sửa giỏ.

**K5 mức 3 (Inventory chậm 5 s mỗi chiều, pha 2):** checkout giờ không gọi Inventory, nên không bị ảnh hưởng.

| Checkout, pha 2 (Inventory chậm) | Giai đoạn 3, 80 request/giây | Giai đoạn 4a, 80 request/giây | Giai đoạn 4a, 50 request/giây |
|---|---|---|---|
| Trung vị | 15 ms | 8 ms | 12 ms |
| p95 | **2.117 ms** | **11 ms** | **17 ms** |
| Lỗi HTTP | 0% | 0% | 0,2% (1 / 618) |
| Kết quả | mọi đơn trong pha 2 bị huỷ `INVENTORY_UNAVAILABLE` (0% `PAID`) | 100% đơn `PENDING`, đi tiếp khi Inventory nhanh lại | 100% đơn `PENDING` |

Giai đoạn 3 đo ở 80 request/giây. Lần chạy đầu của 4a dùng mặc định mới của script là 50 request/giây; để so cùng tải, mức 3 được chạy lại ở 80 request/giây (`RATE=80 PRE_VUS=200 MAX_VUS=2000`). Hai mức tải cho cùng kết luận. Xem sản phẩm p95 pha 2: 4 ms (giai đoạn 3: 7 ms). Xem tồn kho trực tiếp vẫn hỏng nhanh trong pha 2 (breaker `inventory` của gateway ở `OPEN`/`HALF_OPEN` từ khoảng giây 65 tới 130 ở 50 request/giây, và 65 tới 125 ở 80 request/giây, theo mẫu 5 s trong hai file kết quả), đúng như giai đoạn 3. Breaker `monolith` của Order đóng suốt lần chạy. Lỗi duy nhất (1 trên 618 checkout ở 50 request/giây) **chưa giải thích được**: log của Order và gateway không có WARN hay ERROR, k6 không ghi mã trạng thái. Nghi vấn là hai vòng lặp cùng lúc dùng chung giỏ của một người mua (người mua được chọn theo số vòng lặp, như giai đoạn 3); không phải do Inventory chậm.

### Giới hạn đã biết

- **Đơn trùng trong khoảng trễ của outbox.** Giỏ chỉ được xoá khi monolith nhận `OrderPlaced`. Checkout lại trong khoảng đó tạo đơn trùng (một dạng K3). Test `CheckoutTests.checkoutTwiceAtOnce_createsOrdersOnce` đang tắt, chờ idempotency key ở giai đoạn 5.
- **Dòng giỏ vừa thêm lại có thể bị xoá.** Người mua thêm lại đúng sản phẩm đó vào giỏ trước khi `OrderPlaced` tới thì dòng mới cũng bị xoá.
- **`processed_messages` không được dọn**, vì K6 đọc lại `order-events` (giữ vô hạn) từ đầu. Bảng lớn dần; giải khi nó thành vấn đề.
- **Một dòng outbox mà Kafka luôn từ chối (ví dụ message quá 1 MB) chặn outbox của service đó**: publisher dừng ở dòng lỗi đầu tiên để giữ thứ tự, nên các dòng sau chờ tới khi dòng đó được sửa hay xoá bằng tay. Chưa có message nào gần giới hạn này.
- **Trang đơn của người bán lúc monolith chết** chỉ có tên shop từ đơn (hoặc shop id), và không kiểm tra được shop có phải của người bán hay không; order-service vẫn chỉ trả đơn của chính người bán, nên shop của người khác chỉ hiện trang rỗng.
- **Message trong dead-letter topic phải xử lý tay.** Chưa có công cụ gửi lại; cách xem ở dưới.
- **TTL 24 giờ của Inventory** có thể trả hàng về kho trước khi một `CommitStock` rất muộn tới; khi đó phải đối soát tay (log ERROR).
- **K5 không lấy mẫu breaker của Inventory**: inventory-service không có circuit breaker nào (lời gọi sang Catalog khi đặt tồn kho lần đầu không có breaker), nên chỉ lấy mẫu gateway và Order.
- **`/actuator/circuitbreakers` của order-service mở không cần token**, như monolith ở giai đoạn 3. Chỉ hợp với demo cục bộ.
- **Kafka dùng PLAINTEXT**, không TLS, SASL hay ACL; cổng 9094 mở ra máy host để chạy app từ IDE. Secret trong repo (Keycloak, mật khẩu database mặc định) chỉ dùng cục bộ.
- **Outbox tối đa khoảng 500 dòng/giây mỗi service** (100 dòng mỗi 200 ms, không lặp lại khi batch đầy); baseline đã ghi khoảng 260 dòng/giây. Có thể là nguyên nhân p99 `PENDING` → `RESERVED` 1.930 ms bên dưới, chưa kiểm chứng.
- **Chưa giải thích được**: 1 lỗi checkout trong K5 (1/618) và độ chênh p99 của `PENDING` → `RESERVED` giữa hai lần chạy (526 ms và 1.930 ms).
- **Giao diện web của 4a chưa được kiểm tra bằng tay trên trình duyệt** (đếm ngược, nút "Thanh toán"/"Huỷ đơn" khi trang tự hỏi lại); test của `web` chạy ở mức HTML.

### Xem dead-letter topic

Message lỗi nằm ở `<topic>-dlt` (ví dụ `inventory-commands-dlt`, `order-events-dlt`), kèm header của Spring Kafka cho biết topic, partition, offset gốc và exception:

```bash
docker compose exec kafka /opt/kafka/bin/kafka-console-consumer.sh --bootstrap-server localhost:9092 \
  --topic inventory-commands-dlt --from-beginning --property print.headers=true --timeout-ms 10000
docker compose exec kafka /opt/kafka/bin/kafka-topics.sh --bootstrap-server localhost:9092 --list   # mọi topic, kể cả -dlt
```

### Chạy lại

```bash
docker compose down -v && docker compose up -d --build     # từ giai đoạn 3 lên phải down -v
bash scripts/seed-demo.sh && bash scripts/smoke.sh
bash scripts/k6/run-baseline.sh                            # baseline; ngay sau đó:
bash scripts/pending-to-reserved.sh --shop 'Load test'     # PENDING → RESERVED của lần chạy baseline
bash scripts/pending-to-reserved.sh 50                     # PENDING → RESERVED lúc không tải
bash scripts/demo-outage-recovery.sh                       # M4, cô lập lỗi, thời gian phục hồi
bash scripts/k6-duplicate-replay.sh                        # K6
bash scripts/k5-slow-inventory.sh 3                         # K5 mức 3, 50 req/s → k5-level-3-phase-4.json
RATE=80 PRE_VUS=200 MAX_VUS=2000 bash scripts/k5-slow-inventory.sh 3   # cùng tải giai đoạn 3 → k5-level-3-phase-4-rate-80.json
docker compose up -d --force-recreate gateway               # sau K5: về chế độ thường
```

## 4b — Ví và thanh toán đúng một lần

### Đã làm

- **`wallet-provider`** (cổng 8085, database `wallet`): ví giả lập bên ngoài sàn. Trừ tiền idempotent theo `merchantTxnId` (ràng buộc `UNIQUE`; hai lời gọi đồng thời cùng mã chỉ trừ một lần, test `sameTxnConcurrently_debitsOnce`), nạp tiền, tra số dư (chỉ cho script), API key `X-Api-Key`. Không phụ thuộc `common`, không có Keycloak hay Kafka.
- **Payment gọi ví**: client HTTP gửi lại **cùng `merchantTxnId`** tới khi ví trả lời, cộng một job quét các lần thử còn `PENDING`. Giãn cách giữa các lần gửi tính từ `tries`. Kết quả được ghi có điều kiện `status = 'PENDING'` nên mỗi lần thử chỉ phát một kết quả (test `settle_twice_publishesOnce`). Quy tắc "trên 10.000 thì thất bại" đã bị xoá.
- **Hạ tầng và script**: wallet-provider chạy trong Compose; proxy `wallet` trong Toxiproxy; `seed-demo.sh` nạp 1000.00 cho `buyer1` và `buyer2`; `scripts/top-up.sh`; `smoke.sh` trả tiền bằng ví thật và nạp tiền sau khi bị từ chối; `k1-payment-retry.sh`, `k4-payment-outage.sh`, `demo-payment-timeout.sh` (M1).

### M1: trước và sau

| | Giai đoạn 3 | Mốc 4b |
|---|---|---|
| Ví thu tiền nhưng trả lời quá timeout | Payment `SUCCEEDED`, đơn `CANCELLED(PAYMENT_UNAVAILABLE)`: khách mất tiền, không có hàng | Payment gửi lại cùng `merchantTxnId`, ví trả kết quả đã lưu, đơn thành `PAID` |
| Số liệu của `demo-payment-timeout.sh` | (xem bảng M1 của journal giai đoạn 3) | `wallet debited once, payment still waiting: tries=2` |

### Thời gian phục hồi (lần chạy trên stack Compose khi làm Task 4)

| Kịch bản | Kết quả đo |
|---|---|
| K4 (a): dừng payment-service giữa lúc thanh toán | `recovered 17 s after payment started` |
| K4 (b): cắt proxy `wallet` | 3 lần thử trong lúc ví chết; `recovered 3 s after the wallet came back` |
| K1: đơn không trả tiền quá hạn | `RESERVED` sang `CANCELLED` trong 30 s, tồn kho về 5 |
| K1: ví từ chối | `declined: balance 0.00, order 10.00`; nạp tiền rồi thử lại thì thành công |

Mỗi con số là một lần chạy, chưa lặp lại nhiều lần nên chưa có độ dao động. Không đo ở mốc này: p50/p95 của thanh toán qua ví và baseline checkout (checkout không đổi so với 4a).

### Giới hạn đã biết (4b)

- **Ví chết lâu hơn TTL 24 giờ của Inventory**: hàng đã được trả về kho trong lúc Payment vẫn đang thử, nên `CommitStock` tới muộn phải đối soát tay.
- **`NEEDS_REVIEW` phải xử lý tay.** Lần thử mà ví trả `409`, `200` với `status` lạ, hay 4xx khác `401` thì dừng ở `NEEDS_REVIEW`; chưa có công cụ xem hay xử lý.
- **API key của ví là giá trị tĩnh trong repo** (`wallet-dev-key`), chỉ dùng cục bộ.
- Sau K4 và M1, gateway từng còn trỏ `GATEWAY_INVENTORY_URL` vào Toxiproxy. Đã sửa: hai script tạo lại cả gateway khi kết thúc. Lỗi này làm lần K4 thứ hai liên tiếp có thể nhận 503 ở checkout. Gateway không được tạo lại nên vẫn giữ địa chỉ cũ của `order`, trong khi order và payment tạo lại cùng lúc có thể đổi IP cho nhau (tái hiện 2/3 lần, 503 kéo dài 1–6 s). Image giờ đặt `networkaddress.cache.ttl=5` và `networkaddress.cache.negative.ttl=1` (JVM mặc định khoảng 30 s và 10 s). K1, K4 và M1 cũng chờ tới khi gateway gọi được order (`wait_order_routed`), không chỉ chờ health của order.
- K1 chỉ kiểm tra gián tiếp việc hai lần thanh toán dùng `merchantTxnId` khác nhau (khẳng định ví bị trừ thêm 2 lần), không so sánh trực tiếp hai mã.

Hai khoản nợ của 4a đã trả: "ví giả tạm thời" (thay bằng `wallet-provider`) và "`PaymentAttempt.record()` đọc rồi mới ghi" (sửa bằng ghi có điều kiện, test `settle_twice_publishesOnce`).

## 4c — Giao hàng, email và hoàn thiện giai đoạn

### Đã làm

- **`shipping-service`** (cổng 8086, database `shipping`): nghe `OrderSellerConfirmed` trên `order-events`, tạo vận đơn (khoá chính `order_id`, nên tạo vận đơn cũng idempotent), một job mỗi giây chuyển vận đơn sang `IN_TRANSIT` sau `SHIPPING_DISPATCH_DELAY` (mặc định 30 s) và `DELIVERED` sau thêm `SHIPPING_DELIVERY_DELAY` (mặc định 60 s), cả hai gửi qua outbox lên `shipping-events`. Không có API HTTP.
- **Order nghe `shipping-events`**: `SHIPPING`, `DELIVERED`; web có nhãn giao hàng và hiện mã vận đơn. `trackingCode` có trong cả `ShipmentDispatched` lẫn `ShipmentDelivered`, nên `ShipmentDelivered` đến trước vẫn cho đơn `DELIVERED` kèm mã ([ADR-005](../adr/0005-orchestration-and-choreography.md)).
- **`notification-service`** (cổng 8087, database `notification`): nghe `order-events`, gửi email tiếng Việt qua SMTP tới Mailpit (cổng 8025); chống trùng bằng `processed_messages`; email người nhận lấy từ Admin API của Keycloak bằng service account của client `marketplace-notification`, có cache.
- **Hạ tầng**: Dockerfile, init Postgres, Compose (shipping, notification, `mailpit:v1.27.10`), CI đặt `SHIPPING_DISPATCH_DELAY` và `SHIPPING_DELIVERY_DELAY` 2 s; `lib.sh` thêm `MAILPIT_URL`, `mail_subjects`, `wait_mail`; `smoke.sh` đi tới `DELIVERED` và kiểm tra 3 email; `k6-duplicate-replay.sh` thêm shipping và notification vào snapshot (số vận đơn, số email theo đơn) và vào danh sách service bị dừng rồi bật lại.

### Phát hiện khi chạy trên stack thật: `401` từ Admin API của Keycloak

Lần chạy đầu trên Compose, notification-service nhận `401` ("Expected audience not available in the token") khi gọi Admin API của Keycloak 26.8, nên không tra được email và message cứ bị thử lại. Nguyên nhân: token của service account phải có audience của Admin API, mà audience đó đến từ client scope `kc-admin-api`; client `marketplace-notification` chưa có scope này. Không phải do hostname (thử `KC_HOSTNAME_ADMIN` và các biến thể backchannel đều không đổi gì; lấy token qua `keycloak:8080` chạy đúng khi đã có scope).

Sửa: thêm `kc-admin-api` vào `defaultClientScopes` của client `marketplace-notification` trong `keycloak/marketplace-realm.json`. **Test đơn vị không bắt được lỗi này vì chúng giả lập (stub) Keycloak**; chỉ chạy trên stack thật mới thấy. Hệ quả vận hành: Keycloak chỉ import realm khi volume còn mới, nên stack đã có volume phải chạy `docker compose down -v` để nạp lại realm.

### Đã kiểm tra trên stack thật (khi làm Task 5, `down -v`, độ trễ giao hàng 2 s)

- `./mvnw -B verify` BUILD SUCCESS (trên cây đã gộp, trước khi sửa Keycloak).
- `smoke.sh`: `SMOKE OK`, đơn tới `DELIVERED`, đủ 3 email trong Mailpit (đã thanh toán gửi người mua, đơn mới đã thanh toán gửi người bán, đã giao thành công gửi người mua). Tiêu đề có dấu tiếng Việt đọc đúng qua API của Mailpit.
- `k6-duplicate-replay.sh`: `K6 OK`, hai snapshot y hệt, kể cả số vận đơn và số email.
- `demo-outage-recovery.sh`: `DEMO OK`. `k1-payment-retry.sh`: thoát 0.

**CI:** `test`, `plan-runner` và `compose-smoke` xanh trên PR của 4c (2026-12-12).

**Chưa kiểm tra** (chờ người kiểm tra): xem nội dung email bằng mắt ở `http://localhost:8025`; giao diện web (nhãn giao hàng, mã vận đơn) trên trình duyệt; chạy lại `k4-payment-outage.sh`, `demo-payment-timeout.sh` (M1) sau khi thêm shipping và notification vào Compose.

### Giới hạn đã biết (4c)

- **Email có thể trùng.** Notification ghi `processed_messages`, gửi SMTP, rồi commit. Service chết sau khi SMTP đã nhận thư nhưng trước khi commit thì message được xử lý lại và người nhận có hai thư. Chọn "có thể trùng" hơn "có thể mất" ([ADR-005](../adr/0005-orchestration-and-choreography.md)). Không có test tái hiện tình huống này.
- **Email người nhận được nhớ mãi.** Cache của Notification là `ConcurrentHashMap` không hết hạn: đổi email trên Keycloak thì phải khởi động lại notification-service mới có hiệu lực.
- **Email đầu tiên có thể chậm khi Keycloak chết.** Người nhận chưa có trong cache mà Keycloak chết thì message được thử lại tới khi Keycloak sống lại (không mất, nhưng đến muộn). Người nhận đã có trong cache thì không bị ảnh hưởng.
- **Vận đơn không bao giờ thất bại.** Shipping là giả lập: không có giao thất bại, trả hàng hay huỷ vận đơn, nên Saga không có bù trừ cho giao hàng. Đơn đã `SHIPPING` thì chỉ đi tới `DELIVERED`.
- `processed_messages` của hai service mới cũng không được dọn (như các service khác); message hỏng ở `shipping-events-dlt` hay `order-events-dlt` phải xử lý tay.

## Tổng kết giai đoạn 4

### M1–M4: trước và sau

| # | Giai đoạn 3 | Sau giai đoạn 4 | Mốc |
|---|---|---|---|
| M1 | Ví thu tiền nhưng trả lời quá hạn: đơn huỷ, khách mất tiền | Payment gửi lại cùng `merchantTxnId`, ví trả kết quả đã lưu, đơn `PAID`, ví chỉ trừ một lần (`tries=2`); Order không huỷ đơn `PAYING` | 4a (không huỷ `PAYING`), 4b (gửi lại cùng mã) |
| M2 | Thu tiền xong, commit thất bại: hàng kẹt `reserved` | `PAID` và `CommitStock` cùng transaction, thử lại tới khi xong | 4a |
| M3 | Release thất bại sau khi huỷ: hàng kẹt | Huỷ và `ReleaseStock` cùng transaction, thử lại tới khi xong | 4a |
| M4 | Monolith chết giữa chừng: đơn và hàng kẹt | Outbox giữ message khi Kafka chết; Order chết thì kết quả chờ trong Kafka; checkout ghi mọi đơn trong một transaction | 4a |

Chi tiết test và script ở các bảng của 4a và 4b phía trên.

### K1, K3, K4, K6

| # | Kết quả | Bằng chứng |
|---|---|---|
| K1 | Đạt | `declined: balance 0.00, order 10.00`; nạp tiền rồi thanh toán lại thành công; đơn quá hạn `RESERVED` sang `CANCELLED` trong 30 s, tồn kho về 5 (`k1-payment-retry.sh`) |
| K3 | Một phần | Thanh toán hai lần chỉ tạo một lần thử; ví trừ tối đa một lần mỗi lần thử. Checkout trùng còn tạo đơn trùng, chờ idempotency key ở giai đoạn 5 |
| K4 | Đạt | Payment dừng: `PAID` 17 s sau khi bật lại; ví bị cắt: 3 lần thử, `PAID` 3 s sau khi ví về; Kafka, Order, monolith chết: `demo-outage-recovery.sh` |
| K6 | Đạt | Đọc lại hơn 113 nghìn message từ đầu (4a) cho order, inventory, payment, monolith; 4c thêm shipping và notification, trạng thái y hệt, không vận đơn hay email mới |

### Số liệu đã có

- Checkout qua gateway: p50 / p95 / p99 13,3 / 25,0 / 51,1 ms (giai đoạn 3: 66,7 / 120,8 / 174,3 ms).
- `PENDING` → `RESERVED` lúc không tải: p50 khoảng 220 ms, p95 351–365 ms.
- K5 mức 3: checkout p95 11 ms trong pha chậm ở 80 request/giây (giai đoạn 3: 2.117 ms).
- Phục hồi: Kafka tắt, đơn sang `RESERVED` 49 s sau khi bật lại; Order bị `kill`, 43 s; K4 (a) 17 s, (b) 3 s.
- Mỗi con số là một lần chạy, chưa lặp nhiều lần. Chưa đo ở 4c: thời gian từ `SELLER_CONFIRMED` tới `DELIVERED` ngoài các độ trễ cấu hình, độ trễ email.

### Lý do kiến trúc

Thanh toán dùng orchestration (Order quyết định hạn chót và trạng thái, có bù trừ); giao hàng, email và xoá giỏ dùng choreography (chỉ là phản ứng, không bù trừ): [ADR-005](../adr/0005-orchestration-and-choreography.md). Cùng [ADR-003](../adr/0003-transactional-outbox.md) và [ADR-004](../adr/0004-split-order-in-phase-4.md).
