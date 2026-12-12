# Thiết kế: Giai đoạn 4 — Event-driven và Saga

- Ngày: 2026-12-09
- Trạng thái: đã duyệt (2026-12-09)
- Liên quan: [thiết kế tổng](2026-12-08-marketplace-microservices-design.md) (mục 6.2.1, 6.3–6.3.4, 6.8, 7 "Giai đoạn 4", 9), [thiết kế giai đoạn 3](2026-12-08-giai-doan-3-tach-service-design.md), [journal giai đoạn 3](../../journal/phase-3-service-split.md) (M1–M4). Mốc xuất phát: `main` tại commit `3f8e329`

## 1. Mục đích và lý do

Giai đoạn 3 kết thúc với checkout **đồng bộ qua REST**. Monolith giữ hàng, thu tiền rồi chốt hoặc trả hàng, mỗi bước là một transaction riêng ([OrderPlacer](../../../monolith/src/main/java/com/marketplace/order/OrderPlacer.java)). Lỗi giữa các bước để lại dữ liệu lệch, gồm 4 trường hợp M1–M4 mà journal giai đoạn 3 đã ghi lại. Trường hợp nặng nhất là M1: tiền đã bị trừ mà đơn bị huỷ.

Giai đoạn 4 thay luồng đó bằng một **Saga qua Kafka**. Message được phát bằng Transactional Outbox, consumer xử lý idempotent, có hạn chót thanh toán, có ví giả lập ở ngoài sàn, và Order được tách thành service riêng. Câu chuyện portfolio của giai đoạn: "không có transaction chung thì làm sao vẫn đúng, và chứng minh bằng gì".

Tài liệu này **không nhắc lại** các quyết định đã có trong thiết kế tổng: nghiệp vụ thanh toán ở 6.3.1, ví giả lập ở 6.3.3, outbox ở 6.3.4, việc tách Order ở 6.2.1. Nó chỉ trỏ tới các mục đó. Nội dung riêng của tài liệu gồm ba phần:
- chi tiết để lập kế hoạch: topic, message, bảng, endpoint, cấu hình;
- các quyết định thiết kế tổng chưa có, mỗi quyết định ghi rõ ai chọn;
- những chỗ chi tiết hơn hoặc khác thiết kế tổng, gom lại ở mục 4.8.

## 2. Mục tiêu, phi mục tiêu, phản mục tiêu

**Mục tiêu** (theo mục 7 của thiết kế tổng)
- Checkout tạo đơn rồi trả lời ngay. Giữ hàng, thanh toán và giao hàng chạy bất đồng bộ qua Kafka.
- `order-service` là service riêng với database riêng. Catalog và Cart ở lại monolith.
- Outbox tự viết trong Order, Inventory, Payment và Shipping. Mọi consumer idempotent. Message hỏng đi vào dead-letter topic.
- `wallet-provider` giả lập nhà cung cấp ví bên ngoài. Payment trừ tiền **đúng một lần** cho mỗi lần thử.
- `shipping-service` và `notification-service` nghe event. Email xem được trong Mailpit.
- K1, K4, K6 chạy được bằng script. M1–M4 có test chứng minh không còn xảy ra.
- Một lệnh `docker compose up --build` chạy toàn bộ hệ thống. `smoke.sh` xanh trong CI.

**Phi mục tiêu** (để giai đoạn sau hoặc không làm)
- Idempotency key cho checkout: checkout trùng vẫn tạo đơn trùng. Flash sale, Redis, rate limit, tách Cart và Catalog: giai đoạn 5.
- Tracing nối qua Kafka: giai đoạn 6. Giai đoạn 4 chỉ để sẵn cột `tracingspancontext`, và chưa ghi gì vào đó.
- Order Query (CQRS): giai đoạn 7. Event của Order đã mang đủ trạng thái để giai đoạn 7 dựng read model.
- Debezium, hoàn tiền, người bán từ chối đơn: mục 10 của thiết kế tổng.
- Bảo mật Kafka (TLS, SASL, ACL): chỉ chạy cục bộ nên không làm.
- Công cụ tự xử lý lại message trong dead-letter topic: giai đoạn 4 chỉ ghi lại cách xem các message đó.
- Chuyển dữ liệu đơn và thanh toán cũ sang database mới: không làm, như giai đoạn 3 *(theo tiền lệ của giai đoạn 3)*. Muốn chạy giai đoạn 4 thì phải `docker compose down -v` rồi `seed-demo.sh` lại.
- Circuit breaker cho các route monolith còn lại ở gateway.

**Phản mục tiêu**
- Có module DTO hay event dùng chung, buộc các service phải deploy cùng lúc (distributed monolith, ADR-002).
- Che lỗi bằng cách tự động huỷ đơn khi không chắc: Order huỷ đơn đang `PAYING` là phạm quy tắc M1.
- Message hợp lệ bị đẩy vào dead-letter topic chỉ vì một service hay database đang chết. Khi đó phải chờ chứ không bỏ.
- Hạ tầng mới chiếm phần lớn thời gian của giai đoạn. Phần cần đầu tư là các kịch bản lỗi.
- Test "chứng minh" M1–M4 mà không thật sự tái hiện điều kiện lỗi (độ trễ, chết giữa chừng, message trùng).

## 3. Ràng buộc

- Giữ các ràng buộc của thiết kế tổng (mục 4):
  - một container PostgreSQL, mỗi service một database và một user;
  - chạy bằng Docker Compose;
  - vừa RAM của máy khoảng 15 GB: mỗi container mới đặt `mem_limit`, xem ước tính ở 7.11.
- Mỗi giai đoạn chỉ thêm **một nhóm công nghệ chính**, ở đây là Kafka. Mailpit chỉ là công cụ demo nhỏ. wallet-provider dùng lại stack Spring đã có.
- Repo công khai: chỉ dùng secret dev (secret Keycloak, API key của ví), ghi rõ là chỉ dùng cục bộ.
- Không đổi các URL `/api/**` mà `web`, script và file `.http` đang dùng. Chỉ được thêm endpoint mới.
- Phải xác minh khi lập kế hoạch (dùng Context7): image và phiên bản Kafka, Spring for Apache Kafka đi kèm Spring Boot 4.1.3, module Kafka của Testcontainers, image Mailpit, starter mail.
- Mỗi mốc 4a, 4b, 4c kết thúc ở trạng thái **chạy được, có test, có tài liệu** (mục 3 của thiết kế tổng).

## 4. Các hướng đã cân nhắc

### 4.1 Một spec hay nhiều spec *(người làm dự án chọn A)*

| Hướng | Đánh đổi |
|---|---|
| **A. Một spec cho cả giai đoạn, chia 3 mốc; mỗi mốc một plan, viết khi bắt đầu mốc đó** | Quyết định dùng chung (topic, message, máy trạng thái) nằm một chỗ, nhất quán. Mỗi plan cỡ bằng plan giai đoạn 3. Spec dài |
| B. Ba spec riêng 4a, 4b, 4c | Mỗi spec nhỏ, nhưng quyết định dùng chung bị dồn vào 4a. Khi 4b, 4c lộ ra nhu cầu mới thì phải quay lại sửa |
| C. Một spec khung cộng ba spec chi tiết | Bốn tài liệu, nội dung trùng nhau, tốn công giữ cho khớp |

Bài học từ mốc trước được cập nhật ngược vào spec này, giống cách thiết kế tổng được cập nhật ngày 2026-12-09.

### 4.2 Chỗ cắt giữa các mốc *(quyết định của người viết)*

Mốc nào kết thúc cũng phải chạy được: người mua đặt hàng, thanh toán và người bán xác nhận được. Chỗ khó là 4a chưa có wallet-provider.

| Hướng | Đánh đổi |
|---|---|
| **Ở 4a, Payment đã nhận lệnh qua Kafka và đã có bảng lần thử. Việc trừ tiền tạm giao cho một ví giả trong cùng process, giữ quy tắc cũ "trên 10.000 thì thất bại". 4b thay ví giả đó bằng lời gọi HTTP sang wallet-provider, cộng việc gửi lại khi không có câu trả lời** *(chọn)* | Phần Kafka và outbox của Payment viết một lần. 4b chỉ thay phần gọi ví. Quy tắc giả tồn tại thêm một mốc |
| 4a không có bước thanh toán, đơn dừng ở `RESERVED` | `smoke.sh` không đi được tới `PAID`, mốc 4a không chạy end-to-end |
| 4a làm luôn wallet-provider | 4a quá lớn, mất ý nghĩa của việc chia mốc |

### 4.3 Commit và release có cần trả lời không *(quyết định của người viết)*

**Không cần.** Order phát `CommitStock` hoặc `ReleaseStock` qua outbox, cùng transaction với lúc đổi trạng thái đơn. Outbox bảo đảm lệnh tới Kafka. Inventory xử lý idempotent và thử lại cho tới khi xong (6.4). Order không có gì để làm với câu trả lời, nên không cần câu trả lời. Đây là cách giải M2 và M3: lệnh không thể mất, chỉ có thể đến muộn.

### 4.4 Lỗi tạm thời và dead-letter topic *(quyết định của người viết, chi tiết hơn thiết kế tổng 6.3.4)*

Thiết kế tổng ghi: "không xử lý được sau vài lần thử thì sang dead-letter topic". Áp nguyên câu đó thì khi database của Inventory chết vài phút, mọi lệnh hợp lệ trong lúc đó sẽ rơi vào dead-letter topic. Như vậy là phạm phản mục tiêu ở mục 2. Vì vậy lỗi được chia làm ba loại:

| Loại lỗi | Ví dụ | Xử lý |
|---|---|---|
| Message hỏng | không đọc được JSON, thiếu field bắt buộc, sai kiểu dữ liệu | Vào dead-letter topic ngay, không thử lại |
| Lỗi tạm thời của hạ tầng | mất kết nối database, khoá dòng quá hạn, SMTP hoặc Keycloak không trả lời | Thử lại **không giới hạn**, giãn cách tăng dần tới 30 s. Partition bị chặn trong lúc chờ, nên thứ tự được giữ |
| Lỗi khác (thường là bug) | NPE, vi phạm bất biến | Thử lại 3 lần trong khoảng 10 s, rồi vào dead-letter topic |

Message **không áp dụng được**, như bản trùng hay kết quả của một lần thử cũ, không phải lỗi: consumer ghi log rồi bỏ qua.

### 4.5 Hợp đồng message

Theo ADR-002, **không có module DTO dùng chung**. Bên phát định nghĩa record của mình. Bên nhận tự định nghĩa record chỉ gồm các field nó đọc, và bỏ qua field lạ (tolerant reader). Hợp đồng được ghi ở 6.2 của spec này. Contract test để giai đoạn 8.

### 4.6 Event của Order: một topic, mỗi event mang đủ trạng thái *(quyết định của người viết)*

Mọi lần đơn đổi trạng thái đều phát một event lên topic `order-events`. Event mang **toàn bộ trạng thái của đơn** kèm `version`, theo 6.3.2 của thiết kế tổng. Shipping, Notification, phần giỏ hàng trong monolith và Order Query sau này cùng đọc topic này, lọc theo loại event. Topic giữ message **vô hạn** chứ không dùng compaction: giữ cả lịch sử để giai đoạn 7 có thể dựng dòng thời gian của từng đơn. Dữ liệu demo nhỏ nên không tốn đáng kể.

### 4.7 Notification lấy email người nhận ở đâu *(quyết định của người viết)*

Event chỉ mang `buyerId` và `sellerId`, tức `sub` của Keycloak. Email nằm ở Keycloak: các user demo đều có email `<username>@example.test`.

| Hướng | Đánh đổi |
|---|---|
| **Notification tra email qua Admin REST API của Keycloak, dùng service account có quyền `view-users`, có cache** *(chọn)* | Bên giữ thông tin liên lạc trả lời; Order không phải mang email đi khắp nơi. Thêm một client Keycloak. Keycloak chết thì email đến muộn, không bị mất |
| Order chụp email người mua từ token lúc checkout | Không có email người bán, vì người bán không tham gia checkout |
| Gửi tới địa chỉ giả `<sub>@...` | Hộp thư Mailpit khó đọc khi demo |

### 4.8 Những chỗ chi tiết hơn hoặc khác thiết kế tổng

| Thiết kế tổng | Spec này | Lý do |
|---|---|---|
| 6.3.4: "vài lần thử rồi vào dead-letter topic" | Chia ba loại lỗi (4.4) | Hạ tầng chết thì message không được rơi vào dead-letter topic |
| 6.3.4: `pg_try_advisory_lock` | Dùng biến thể theo transaction `pg_try_advisory_xact_lock` | Kết nối lấy từ pool. Khoá theo session sẽ còn dính trên kết nối nếu quên mở khoá; khoá theo transaction tự nhả khi commit |
| 6.3.4: bảng outbox | Thêm cột `seq` (tự tăng) và `sent_at` | Gửi đúng thứ tự ghi, vì mọi dòng ghi trong cùng một transaction có cùng `created_at` (trong PostgreSQL, `now()` trả về thời điểm bắt đầu transaction). `sent_at` dùng để đánh dấu đã gửi và dọn |
| 6.2: Notification "không/ít" dữ liệu | Có database `notification` với một bảng chống gửi trùng | K6: nhận message trùng thì không gửi email hai lần |
| 6.3.3: không có API tra cứu | wallet-provider có thêm `GET /wallets/{buyerId}` trả số dư, chỉ cho script | Script K3, K4 cần kiểm tra "chỉ bị trừ một lần" mà không phải đọc thẳng database của ví |
| 6.3: Inventory trả lời qua Kafka | Lý do huỷ `CONTENTION` và `INVENTORY_UNAVAILABLE` biến mất | Tranh chấp và Inventory chết giờ là lỗi tạm thời: lệnh được thử lại hoặc chờ trong Kafka, không làm huỷ đơn |
| 6.3.3: ví trả `409` là lỗi cuối | Ví trả `200` với `status` lạ, hay 4xx khác `401`, cũng thành `NEEDS_REVIEW` như `409` | Không đoán được ý nghĩa thì không tự thử lại hay tự huỷ; người xử lý tay |
| 6.3.3: giãn cách giữa các lần gửi lại | Tính từ `tries` của lần thử | Không cần cột lịch riêng; giãn cách 1 s, 2 s, 4 s... tới mức tối đa |
| 6.3.3: ghi kết quả của lần thử | Ghi có điều kiện `status = 'PENDING'` | Hai runner cùng giữ một lần thử chỉ phát một kết quả (`settle_twice_publishesOnce`) |
| 7.5: wallet-provider | Không phụ thuộc `common` | Nó là bên ngoài sàn; dùng chung module sẽ buộc deploy cùng lúc (phản mục tiêu ở mục 2) |
| 6.2: `ShipmentDelivered` chỉ mang `orderId` | Mang cả `trackingCode`, như `ShipmentDispatched` | `ShipmentDelivered` đến trước `ShipmentDispatched` (K6) vẫn đưa đơn sang `DELIVERED` kèm mã vận đơn; sau `DELIVERED` trạng thái không lùi nên `ShipmentDispatched` đến sau bị bỏ qua ([ADR-005](../../adr/0005-orchestration-and-choreography.md)) |

## 5. Kiến trúc sau giai đoạn 4

```
Trình duyệt ──► web :8081 ──(token người dùng)──► gateway :8080
                                                    ├─ /api/checkout, /api/orders/**,
                                                    │  /api/seller/shops/*/orders ──► order-service :8084 ── DB orders
                                                    ├─ /api/inventory/**          ──► inventory-service :8082 ── DB inventory
                                                    ├─ /api/**                    ──► monolith :8090 ── DB marketplace
                                                    └─ /internal/**               ──► (không có route → 404)

REST nội bộ (token service):
  order-service     ──► monolith /internal/carts/{buyerId}, /internal/products?ids=…   (chỉ lúc checkout)
  inventory-service ──► monolith /internal/products/{id}                               (như giai đoạn 3)
  payment-service   ──► wallet-provider :8085 /wallets/…    (API key; bên ngoài sàn)
  notification      ──► keycloak Admin API                  (tra email)

Kafka (KRaft, 1 broker):
  order ──inventory-commands──► inventory ──inventory-events──► order          (orchestration)
  order ──payment-commands────► payment   ──payment-events────► order          (orchestration)
  order ──order-events──► monolith (xoá giỏ), shipping, notification            (choreography)
  shipping ──shipping-events──► order
```

| App | Module Maven | Cổng | Database | Mốc | Ghi chú |
|---|---|---|---|---|---|
| gateway | `gateway` | 8080 | — | 4a | thêm route Order |
| monolith | `monolith` | 8090 | `marketplace` | 4a | chỉ còn catalog và cart; thêm consumer xoá giỏ |
| inventory-service | `inventory-service` | 8082 | `inventory` | 4a | nhận lệnh qua Kafka |
| payment-service | `payment-service` | 8083 | `payment` | 4a, 4b | theo lần thử |
| **order-service** | `order-service` | 8084 | `orders` | 4a | điều phối Saga |
| **wallet-provider** | `wallet-provider` | 8085 | `wallet` | 4b | ngoài sàn |
| **shipping-service** | `shipping-service` | 8086 | `shipping` | 4c | |
| **notification-service** | `notification-service` | 8087 | `notification` | 4c | |
| **kafka** | — | 9092 (trong Compose), 9094 (máy host) | — | 4a | |
| **mailpit** | — | 8025 (web), 1025 (SMTP) | — | 4c | |
| web | `web` | 8081 | — | 4a–4c | |

Database của Order tên là `orders` vì `order` là từ khoá SQL *(quyết định của người viết)*. Các cổng mới cũng là quyết định của người viết.

## 6. Thiết kế chung

### 6.1 Kafka

- Một broker ở chế độ KRaft, replication factor 1. Phải có hai listener: một cho mạng Compose (`kafka:9092`), một cho máy host (`localhost:9094`), để chạy app từ IDE như hiện nay.
- Broker tắt `auto.create.topics.enable`, để gõ sai tên topic thì lỗi ngay chứ không âm thầm tạo topic mới. **Service phát message tự khai báo topic của mình** (bean `NewTopic`). Service đọc tự khai báo dead-letter topic của mình. Cách này chạy giống nhau trong Compose và trong test. Người lập kế hoạch xác minh rằng consumer khởi động trước khi topic tồn tại thì chỉ chờ, không chết.
- Mỗi topic 3 partition. Key luôn là `orderId`, nên mọi message của một đơn nằm trên cùng một partition và giữ được thứ tự. Dead-letter topic có cùng số partition với topic gốc, vì mặc định Spring Kafka gửi message lỗi vào đúng partition cũ.
- Tên topic dùng dấu gạch ngang. Dead-letter topic là `<topic>-dlt`, theo mặc định của Spring Kafka.
- Mỗi service là một consumer group, tên bằng tên service.

| Topic | Bên ghi | Bên đọc | Loại message | Giữ message |
|---|---|---|---|---|
| `inventory-commands` | order | inventory | `ReserveStock`, `CommitStock`, `ReleaseStock` | 7 ngày |
| `inventory-events` | inventory | order | `StockReserved`, `StockReservationFailed` | 7 ngày |
| `payment-commands` | order | payment | `ChargePayment` | 7 ngày |
| `payment-events` | payment | order | `PaymentSucceeded`, `PaymentFailed` | 7 ngày |
| `order-events` | order | monolith, shipping, notification (giai đoạn 7: order-query) | 9 loại, xem 6.2 | **vô hạn** |
| `shipping-events` | shipping | order | `ShipmentDispatched`, `ShipmentDelivered` | 7 ngày |
| `*-dlt` | Spring Kafka | người vận hành | bản sao message lỗi, kèm header lỗi | vô hạn |

### 6.2 Hợp đồng message

- **Value** là JSON. **Key** là `orderId`.
- **Header:** `message-id` (UUID, lấy từ `id` của dòng outbox, dùng để chống trùng) và `message-type` (tên loại message). Giai đoạn 6 thêm `traceparent`.
- Bên nhận chọn record để đọc theo `message-type`. Loại nó không cần thì bỏ qua, không coi là lỗi.

| Loại | Payload |
|---|---|
| `ReserveStock` | `orderId`, `lines[{productId, quantity}]` |
| `CommitStock`, `ReleaseStock` | `orderId` |
| `StockReserved` | `orderId` |
| `StockReservationFailed` | `orderId`, `reason` (`OUT_OF_STOCK`), `shortOf[productId]` |
| `ChargePayment` | `attemptId` (chính là `merchantTxnId`), `orderId`, `buyerId`, `amount` |
| `PaymentSucceeded` | `attemptId`, `orderId` |
| `PaymentFailed` | `attemptId`, `orderId`, `reason` (`INSUFFICIENT_FUNDS`) |
| `ShipmentDispatched` | `orderId`, `trackingCode` |
| `ShipmentDelivered` | `orderId`, `trackingCode` |
| Event của Order (`OrderPlaced`, `OrderReserved`, `OrderPaymentStarted`, `OrderPaymentFailed`, `OrderPaid`, `OrderSellerConfirmed`, `OrderShipped`, `OrderDelivered`, `OrderCancelled`) | Toàn bộ trạng thái đơn: `orderId`, `checkoutId`, `buyerId`, `shopId`, `shopName`, `sellerId`, `status`, `cancelReason`, `total`, `paymentDeadline`, `paymentAttemptId`, `paymentFailure`, `trackingCode`, `lines[{productId, productName, unitPrice, quantity}]`, `createdAt`, `updatedAt`, `version` |

Message chỉ được **thêm field**. Muốn đổi nghĩa một field thì phải tạo loại message mới.

### 6.3 Transactional Outbox (module `common`)

Theo 6.3.4 của thiết kế tổng, cộng các chi tiết sau:

- **Bảng** (do migration Flyway của từng service tạo):

  ```
  outbox(id UUID PK, seq BIGINT GENERATED ALWAYS AS IDENTITY, aggregatetype VARCHAR (= topic),
         aggregateid VARCHAR (= key), type VARCHAR, payload JSONB, tracingspancontext VARCHAR NULL,
         created_at TIMESTAMPTZ, sent_at TIMESTAMPTZ NULL)
  ```

  Thêm một index một phần trên các dòng chưa gửi.
- **Ghi:** `common` cung cấp một hàm ghi message vào outbox trong transaction đang mở. Gọi hàm này mà không có transaction thì phải báo lỗi.
- **Gửi:** một job chạy mỗi `OUTBOX_POLL_INTERVAL` (mặc định 200 ms). Mỗi lượt:
  1. Mở một transaction và lấy `pg_try_advisory_xact_lock`. Không lấy được khoá thì bỏ lượt.
  2. Đọc tối đa 100 dòng chưa gửi, theo thứ tự `seq`.
  3. Gửi lên Kafka, đợi Kafka xác nhận.
  4. Đặt `sent_at` cho các dòng **liền nhau từ đầu lô**, dừng ở dòng lỗi đầu tiên. Các dòng còn lại được gửi lại ở lượt sau.

  Producer bật idempotence, `acks=all`. Gửi lại có thể tạo bản trùng, consumer chịu được (6.4).
- **Dọn:** xoá các dòng đã gửi quá `OUTBOX_RETENTION` (mặc định 24 giờ), mỗi giờ một lần.
- **Kafka chết:** checkout và mọi thao tác vẫn commit bình thường, dòng outbox chỉ dồn lại. Kafka sống lại thì job gửi hết theo thứ tự. Đây là một phần của M4 và K4.

### 6.4 Consumer idempotent và xử lý lỗi (module `common`)

- **Bảng** `processed_messages(message_id UUID PK, processed_at TIMESTAMPTZ)` có ở mọi service đọc Kafka và có database: order, inventory, payment, shipping, notification và monolith.
- **Xử lý một message:**
  1. Mở một transaction.
  2. Ghi `message-id` vào `processed_messages`. Nếu đã có thì bỏ qua message.
  3. Thay đổi dữ liệu nghiệp vụ và ghi outbox nếu cần.
  4. Commit.

  Ngoài ra, mỗi service còn kiểm tra trạng thái (ví dụ đơn không còn ở `PAYING` thì bỏ qua kết quả thanh toán). Đây là lớp bảo vệ thứ hai, cho trường hợp message trùng nhưng mang `message-id` khác.
- Offset chỉ được commit sau khi xử lý xong (at-least-once).
- Lỗi được phân loại như 4.4. Người lập kế hoạch xác minh cách cấu hình `DefaultErrorHandler` và `DeadLetterPublishingRecoverer` để mỗi loại lỗi có giãn cách và số lần thử riêng.
- Giai đoạn 4 **không dọn** `processed_messages`. Lý do: script K6 đọc lại `order-events` từ đầu, mà topic này giữ message vô hạn, nên bảng phải nhớ mọi message đã xử lý. Ghi nhận là nợ, giải khi bảng lớn.

### 6.5 Máy trạng thái của đơn

Mỗi lần đổi trạng thái là một transaction của order-service: cập nhật đơn (có optimistic lock bằng `version`), ghi lệnh vào outbox nếu có, và luôn ghi một event lên `order-events`.

| Từ | Khi | Đến | Lệnh gửi đi (outbox) |
|---|---|---|---|
| — | checkout | `PENDING` | `ReserveStock` |
| `PENDING` | `StockReserved` | `RESERVED`, `paymentDeadline = now + ORDER_PAYMENT_DEADLINE` (mặc định 15 phút) | — |
| `PENDING` | `StockReservationFailed` | `CANCELLED(OUT_OF_STOCK)` | — |
| `RESERVED` | người mua bấm thanh toán, `now < paymentDeadline` | `PAYING`, sinh `paymentAttemptId` mới | `ChargePayment` |
| `PAYING` | `PaymentSucceeded` của lần thử hiện tại | `PAID` | `CommitStock` |
| `PAYING` | `PaymentFailed` của lần thử hiện tại, `now < paymentDeadline` | `RESERVED`, ghi `paymentFailure` | — |
| `PAYING` | `PaymentFailed` của lần thử hiện tại, `now ≥ paymentDeadline` | `CANCELLED(PAYMENT_EXPIRED)` | `ReleaseStock` |
| `RESERVED` | job hạn chót thấy `now ≥ paymentDeadline` | `CANCELLED(PAYMENT_EXPIRED)` | `ReleaseStock` |
| `RESERVED` | người mua huỷ | `CANCELLED(BUYER_CANCELLED)` | `ReleaseStock` |
| `PAID` | người bán xác nhận | `SELLER_CONFIRMED` | — |
| `SELLER_CONFIRMED` | `ShipmentDispatched` | `SHIPPING`, ghi `trackingCode` | — |
| `SELLER_CONFIRMED`, `SHIPPING` | `ShipmentDelivered` | `DELIVERED` | — |

Mỗi dòng phát đúng một event, tên lần lượt là `OrderPlaced`, `OrderReserved`, `OrderPaymentStarted`, `OrderPaid`, `OrderPaymentFailed`, `OrderSellerConfirmed`, `OrderShipped`, `OrderDelivered` và `OrderCancelled`.

- **Kết quả không áp dụng được thì bỏ qua và ghi log.** Ví dụ: kết quả của một lần thử cũ, kết quả đến khi đơn đã đổi trạng thái, hay event giao hàng có nghĩa lùi trạng thái. Trạng thái chỉ đi tới, không đi lùi. `ShipmentDelivered` đến trước `ShipmentDispatched` vẫn đưa đơn sang `DELIVERED` (K6).
- **Không bao giờ huỷ đơn `PAYING`.** Job hạn chót chỉ quét đơn `RESERVED`. Nếu người mua bấm thanh toán đúng lúc job đang huỷ, hai transaction tranh nhau trên `version`: một bên thắng, bên kia gặp xung đột. Job gặp xung đột thì bỏ qua đơn đó, lượt sau quét lại.
- **Job hạn chót** chạy mỗi 5 giây. Mỗi đơn một transaction. Chạy nhiều instance vẫn an toàn nhờ `version`.
- **`PENDING` không có hạn** *(quyết định của người viết)*: Inventory chết thì đơn chờ, như tinh thần của K4. Hạn chót chỉ tính từ lúc giữ hàng thành công.
- `CancelReason` chỉ còn `OUT_OF_STOCK`, `PAYMENT_EXPIRED`, `BUYER_CANCELLED`.

## 7. Thiết kế từng phần

### 7.1 order-service (4a; 4c thêm giao hàng)

**Chuyển từ monolith:** `Order`, `OrderLine`, `OrderService`, các controller, DTO, test, và cơ chế Resilience4j (`ResilientCalls`) dùng cho lời gọi sang monolith. `OrderPlacer` và các client gọi Inventory, Payment bị bỏ.

**Dữ liệu:** bảng `orders` thêm các cột `shop_name`, `seller_id`, `payment_deadline`, `payment_attempt_id`, `payment_failure`, `tracking_code` so với V9 của monolith. Ngoài ra có `order_lines`, `outbox`, `processed_messages`.

**Checkout** (`POST /api/checkout`, vai trò buyer):
1. Đọc giỏ từ monolith: `GET /internal/carts/{buyerId}`. Giỏ rỗng thì trả 422.
2. Tra cứu sản phẩm theo lô: `GET /internal/products?ids=…`, lấy tên, giá, shop, tên shop và chủ shop. Thiếu sản phẩm nào thì trả 422, thông báo như hiện tại.
3. Gom theo shop. Trong **một transaction**: tạo N đơn `PENDING`, và với mỗi đơn ghi `ReserveStock` cùng `OrderPlaced` vào outbox. Một transaction thay cho mỗi đơn một transaction *(quyết định của người viết)*: lúc này không còn lời gọi mạng nào xen giữa, nên được cả lẫn mất cả. Nhờ vậy cũng hết khoản nợ "lỗi ở một shop giữa chừng trả 500".
4. Trả `200`, body giữ dạng `{checkoutId, orders[{orderId, shopId, status, cancelReason, total}]}`, các đơn ở trạng thái `PENDING`.

Lời gọi sang monolith có read timeout 2 s, thử lại tối đa 2 lần (cả hai lời gọi đều là đọc) và circuit breaker. Monolith chết hoặc breaker đang mở thì trả `503` dạng ProblemDetail, không tạo đơn nào.

**Endpoint mới:**

| Endpoint | Quyền | Hành vi |
|---|---|---|
| `POST /api/orders/{id}/pay` | buyer, chủ đơn | `RESERVED` và còn hạn: chuyển `PAYING`, trả `202` kèm đơn. Đang `PAYING`: trả `202` kèm đơn, không tạo lần thử mới (K3). Quá hạn hoặc ở trạng thái khác: `409`. Đơn của người khác: `404` |
| `POST /api/orders/{id}/cancel` | buyer, chủ đơn | `RESERVED`: chuyển `CANCELLED(BUYER_CANCELLED)`, trả `200`. Đã huỷ do người mua: `200`, không làm gì. Trạng thái khác: `409` |

**Endpoint giữ URL nhưng đổi hành vi:**
- `GET /api/orders` và `GET /api/orders/{id}` thêm các field `shopName`, `paymentDeadline`, `paymentFailure`, `trackingCode`.
- `POST /api/orders/{id}/confirm`: kiểm tra quyền bằng `sellerId` đã chụp. Không phải chủ shop hay không có đơn đều trả `404`, trả xong khoản nợ "403 hoặc 404".
- `GET /api/seller/shops/{shopId}/orders?status=`: lọc theo `shopId` **và** `sellerId` của người gọi. Người không phải chủ shop nhận trang rỗng *(quyết định của người viết)*: không hỏi Catalog, cũng không để lộ shop có tồn tại hay không.

**Consumer:** đọc `inventory-events`, `payment-events`, `shipping-events` (từ 4c), xử lý theo bảng 6.5.

**Cô lập lỗi** (6.2.1 điểm 4 của thiết kế tổng): order-service chỉ gọi monolith lúc checkout. Monolith chết thì thanh toán, huỷ, xác nhận và giao hàng của các đơn đã có vẫn chạy.

### 7.2 Monolith (4a)

- Xoá package `order` (gồm `remote/*`), Resilience4j, client OAuth2 `marketplace-monolith` cùng client này trong Keycloak: monolith không còn gọi service nào.
- Migration mới: xoá `orders`, `order_lines`; tạo `processed_messages`.
- `ModularityTests` còn kiểm tra catalog, cart và common.
- **Endpoint nội bộ mới** (vai trò service):
  - `GET /internal/carts/{buyerId}` trả `{lines[{productId, quantity}]}` theo thứ tự thêm vào giỏ.
  - `GET /internal/products?ids=…` (tối đa 100 id) trả `{products[{productId, name, price, shopId, shopName, ownerId}]}`. Id không tồn tại thì vắng mặt trong kết quả.
  - `GET /internal/products/{id}` giữ nguyên cho inventory-service.
- **Consumer `order-events`**, nằm trong module cart, chỉ xử lý `OrderPlaced`: xoá các sản phẩm của đơn khỏi giỏ của `buyerId`, idempotent theo 6.4. Mặt trái đã ghi ở 6.2.1 của thiết kế tổng:
  - trong khoảng trễ của outbox, checkout lại thì tạo đơn trùng;
  - người mua thêm lại đúng sản phẩm đó vào giỏ trong khoảng trễ thì dòng mới cũng bị xoá.

  Cả hai được ghi vào journal.

### 7.3 inventory-service (4a)

- **Consumer `inventory-commands`** dùng lại logic của `ReservationService`. Thay đổi trạng thái và message trả lời được ghi trong **cùng một transaction** qua outbox:
  - `ReserveStock`: nếu giữ được hàng thì trả `StockReserved`; nếu thiếu hàng thì trả `StockReservationFailed(OUT_OF_STOCK, shortOf)`. Thua tranh chấp sau 4 lần thử thì là lỗi tạm thời, Kafka thử lại, đơn không bị huỷ.
  - `CommitStock`, `ReleaseStock`: idempotent, không trả lời.
- **Hết khe hở của giai đoạn 3:** journal ghi rằng reserve và release của cùng một đơn chạy đồng thời thì release có thể không thấy hàng vừa giữ. Giờ mọi lệnh của một đơn nằm trên cùng partition và được xử lý **tuần tự**, nên khe này không còn. Bảng `released_orders` vẫn giữ làm lớp bảo vệ.
- **TTL lưới an toàn** (6.3.1 của thiết kế tổng): mỗi giờ một job trả về kho các reservation còn `RESERVED` lâu hơn `INVENTORY_RESERVATION_TTL` (mặc định 24 giờ), ghi WARN. Nếu sau đó `CommitStock` tới một reservation đã trả thì ghi ERROR "phải đối soát thủ công", không đổi tồn kho. Đây là giới hạn đã biết.
- Xoá endpoint REST `/internal/reservations/**` vì không còn ai gọi. Endpoint `/api/inventory/**` giữ nguyên.

### 7.4 payment-service (4a: bảng lần thử và ví giả; 4b: ví thật)

- **Dữ liệu:** bảng `payment_attempts(id = attemptId PK, order_id, buyer_id, amount, status, failure_reason, tries, next_try_at, created_at, updated_at)` thay cho `payments`. `status` nhận một trong các giá trị `PENDING`, `SUCCEEDED`, `FAILED`, `NEEDS_REVIEW`. Có thêm `outbox` và `processed_messages`.
- **Consumer `payment-commands`** chỉ **ghi** lần thử (`PENDING`, `next_try_at = now`) rồi trả về ngay. `attemptId` đã có thì bỏ qua. Consumer không gọi ví, nên ví chậm không chặn partition.
- **Job gọi ví** chạy mỗi 500 ms. Nó lấy các lần thử `PENDING` đã tới `next_try_at` (`FOR UPDATE SKIP LOCKED`, an toàn khi chạy nhiều instance), gọi ví **ngoài transaction**, rồi:

  | Câu trả lời của ví | Xử lý |
  |---|---|
  | `SUCCEEDED` | `SUCCEEDED`, gửi `PaymentSucceeded` qua outbox |
  | `INSUFFICIENT_FUNDS` | `FAILED`, gửi `PaymentFailed` qua outbox |
  | Timeout, mất kết nối, 5xx, 401 | Giữ `PENDING`, `tries + 1`, `next_try_at` giãn dần 1 s, 2 s, 4 s… tối đa 30 s, không giới hạn số lần (6.3.3) |
  | 409 (cùng mã mà khác số tiền; theo thiết kế thì không thể xảy ra) | `NEEDS_REVIEW`, ghi ERROR, không gửi kết quả. Đơn ở lại `PAYING` để người vận hành xử lý |

- **4a:** "ví" là một class giả trong cùng process: số tiền trên 10.000 thì trả `INSUFFICIENT_FUNDS`, còn lại `SUCCEEDED`. Đây là quy tắc tạm, bị xoá ở 4b.
- **4b:** client HTTP gọi wallet-provider với header `X-Api-Key`, read timeout 2 s, `merchantTxnId = attemptId`. **Không dùng circuit breaker** *(quyết định của người viết)*: giãn cách tới 30 s đã giới hạn số lời gọi khi ví chết, thêm breaker chỉ thêm một trạng thái khó giải thích.
- Xoá `/internal/payments`, `FakePaymentGateway` và `PaymentProperties`. Payment không còn endpoint nghiệp vụ, chỉ còn actuator.

### 7.5 wallet-provider (4b)

Theo 6.3.3 của thiết kế tổng, cộng các chi tiết sau:
- `POST /wallets/{buyerId}/debits` với body `{merchantTxnId, amount}`, trả `200 {merchantTxnId, status}`.
  - Ví chưa tồn tại thì coi như số dư 0.
  - Mọi kết quả đều được lưu, kể cả `INSUFFICIENT_FUNDS`. Gửi lại cùng mã thì nhận đúng kết quả lần đầu, kể cả khi người mua đã nạp thêm tiền: một lần thử mới phải dùng mã mới.
  - Cùng mã mà khác số tiền hoặc khác người mua: `409`.
  - Hai lời gọi cùng mã chạy đồng thời: ràng buộc `UNIQUE` giữ lại một; lời gọi kia đọc và trả kết quả đã lưu.
- `POST /wallets/{buyerId}/top-ups` với body `{amount}`, trả `200 {balance}`.
- `GET /wallets/{buyerId}` trả `{balance}`, chỉ dùng cho script (4.8).
- Header `X-Api-Key` lấy từ `WALLET_API_KEY` (mặc định `wallet-dev-key`, chỉ dùng cục bộ). Sai key thì trả `401`. Không có Keycloak, Kafka hay outbox.
- `buyerId` là `sub` của người mua trên Keycloak. `lib.sh` thêm hàm lấy `sub` từ token.

### 7.6 shipping-service (4c)

- Consumer `order-events` chỉ xử lý `OrderSellerConfirmed`. Nó tạo `shipments(order_id PK, status, tracking_code, dispatch_at, deliver_at)` với `dispatch_at = now + SHIPPING_DISPATCH_DELAY` (mặc định 30 s). Khoá chính là `order_id` nên tạo vận đơn cũng idempotent.
- Một job chạy mỗi giây:
  - tới `dispatch_at` thì chuyển sang `IN_TRANSIT`, sinh `tracking_code`, gửi `ShipmentDispatched`;
  - sau thêm `SHIPPING_DELIVERY_DELAY` (mặc định 60 s) thì chuyển sang `DELIVERED`, gửi `ShipmentDelivered`.

  Cả hai đều gửi qua outbox.
- Không có API HTTP: trạng thái giao hàng mà người mua thấy là trạng thái của đơn.

### 7.7 notification-service (4c)

- Consumer `order-events`. Gửi email dạng văn bản tiếng Việt qua SMTP tới Mailpit:

  | Event | Người mua | Người bán |
  |---|---|---|
  | `OrderReserved` | chờ thanh toán, kèm hạn chót | |
  | `OrderPaymentFailed` | thanh toán chưa thành công, nhắc thử lại trước hạn | |
  | `OrderPaid` | đã thanh toán | shop có đơn mới đã thanh toán |
  | `OrderCancelled` | đã huỷ, kèm lý do | |
  | `OrderShipped` | đang giao, kèm mã vận đơn | |
  | `OrderDelivered` | đã giao | |

- Lấy email người nhận theo 4.7. Keycloak chết là lỗi tạm thời: message được thử lại, không bỏ.
- Chống trùng: ghi `processed_messages` trước, gửi email, rồi mới commit. Gửi lỗi thì rollback và thử lại. Nếu service chết **sau khi đã gửi nhưng trước khi commit**, có thể có email trùng. Giới hạn này được ghi vào ADR-005.

### 7.8 Gateway (4a)

- Route Order khai báo **trước** route monolith. Nó bắt `/api/checkout`, `/api/orders`, `/api/orders/**` và `/api/seller/shops/*/orders`.
- Route Order có timeout riêng (10 s) và circuit breaker. `InventoryProxy` được tổng quát hoá để dùng cho cả hai route.
- **Breaker của route Order chỉ đếm lỗi mà gateway tự thấy** *(quyết định của người viết)*: timeout, không kết nối được, `502`, `504`. Nó **không đếm `503`** do order-service trả về. Lý do: khi monolith chết, checkout trả `503` là một câu trả lời của order-service, không phải dấu hiệu order-service hỏng. Nếu đếm `503`, vài checkout thất bại sẽ mở breaker cho cả route, chặn luôn thanh toán, huỷ và xác nhận đơn. Như vậy là phá tính cô lập lỗi ở 7.1 và bước 3 của `demo-outage-recovery.sh`. Route inventory giữ cấu hình cũ.
- Hạ timeout của route monolith từ 30 s xuống 10 s: con số 30 s chỉ để chờ checkout, mà checkout đã chuyển sang Order.
- Swagger UI thêm `/v3/api-docs/order`.

### 7.9 Web (4a; 4c thêm nhãn giao hàng)

- `OrderLabels`:

  | Trạng thái | Nhãn |
  |---|---|
  | `PENDING` | Đang giữ hàng |
  | `RESERVED` | Chờ thanh toán |
  | `PAYING` | Đang thanh toán |
  | `PAID` | Đã thanh toán |
  | `SELLER_CONFIRMED` | Đã chuẩn bị hàng |
  | `SHIPPING` | Đang giao |
  | `DELIVERED` | Đã giao |
  | `CANCELLED` | Đã huỷ |

  Lý do huỷ: `OUT_OF_STOCK` "Hết hàng", `PAYMENT_EXPIRED` "Quá hạn thanh toán", `BUYER_CANCELLED` "Bạn đã huỷ đơn". Xoá các nhãn cũ.
- `inProgress` tính các trạng thái `PENDING`, `RESERVED`, `PAYING`, `SELLER_CONFIRMED`, `SHIPPING`: trang tự hỏi lại mỗi 3 s như hiện nay.
- Trang chi tiết đơn khi `RESERVED` có:
  - nút "Thanh toán";
  - nút "Huỷ đơn";
  - đồng hồ đếm ngược tới `paymentDeadline`, viết bằng vài dòng JavaScript trong trang, không thêm thư viện. Server vẫn quyết định: hết giờ thì nút bị ẩn, còn trạng thái thật do lần hỏi lại kế tiếp mang về;
  - dòng "Lần thanh toán trước không thành công: ví không đủ tiền" khi có `paymentFailure`.

  Khi `PAYING`: "Đang thanh toán…", không có nút. Khi `SHIPPING`: hiện mã vận đơn.
- Trang chi tiết đơn lấy tên shop từ `shopName` của đơn, không hỏi Catalog nữa. Nhờ vậy khi monolith chết, người mua vẫn xem được đơn.
- Trang đơn của người bán thêm các trạng thái mới vào bộ lọc.
- Trang kết quả checkout hiện các đơn `PENDING` và tự cập nhật.

```
Chi tiết đơn
Shop        Nhà Trà
Trạng thái  Chờ thanh toán · còn 12:41 để thanh toán
            Lần thanh toán trước không thành công: ví không đủ tiền
            [ Thanh toán ]  [ Huỷ đơn ]
```

### 7.10 Bảo mật (4a; 4c thêm client Notification)

- Client Keycloak mới:
  - `marketplace-order`: service account, vai trò `service`, để gọi `/internal/**` của monolith;
  - `marketplace-notification`: service account, vai trò client `realm-management/view-users`, để đọc email.
- Xoá client `marketplace-monolith`.
- order-service là resource server:

  | Endpoint | Vai trò |
  |---|---|
  | `POST /api/checkout`, `GET /api/orders/**`, `POST /api/orders/*/pay`, `POST /api/orders/*/cancel` | buyer |
  | `POST /api/orders/*/confirm`, `GET /api/seller/**` | seller |
- Kafka dùng PLAINTEXT (phi mục tiêu). wallet-provider dùng API key (7.5).

### 7.11 Docker Compose

- Thêm `kafka`, `order`, `wallet-provider`, `shipping`, `notification`, `mailpit`. Script khởi tạo Postgres thêm database và user `orders`, `wallet`, `shipping`, `notification`.
- Profile `chaos`: Toxiproxy thêm proxy `wallet`. Payment đọc `WALLET_URL` (mặc định gọi thẳng), chế độ chaos trỏ biến này sang Toxiproxy, cùng cơ chế đã dùng cho inventory. Proxy `payment` bỏ vì không còn ai gọi payment qua HTTP. Proxy `inventory` giữ cho route `/api/inventory` của gateway.
- Biến cấu hình để demo:

  | Biến | Mặc định | Ghi chú |
  |---|---|---|
  | `ORDER_PAYMENT_DEADLINE` | 15m | script K1 đặt 30s |
  | `SHIPPING_DISPATCH_DELAY` | 30s | CI đặt ngắn |
  | `SHIPPING_DELIVERY_DELAY` | 60s | CI đặt ngắn |
  | `OUTBOX_POLL_INTERVAL` | 200ms | |
  | `INVENTORY_RESERVATION_TTL` | 24h | |

- **RAM** (ước tính, đo lại khi làm): Kafka khoảng 768 MB (heap khoảng 384 MB), mỗi service mới 320–384 MB, Mailpit khoảng 64 MB. Tổng `mem_limit` khoảng 5,3 GB, cộng Postgres; vẫn dưới 15 GB.

## 8. Ba mốc triển khai

Mỗi mốc có plan riêng, viết khi bắt đầu mốc. Khi mốc kết thúc: CI xanh, `smoke.sh` xanh, README và mục 9 của thiết kế tổng được cập nhật, journal giai đoạn 4 có thêm phần của mốc đó.

### 4a — Xương sống Saga

**Phạm vi:**
- Kafka;
- outbox, consumer idempotent và dead-letter topic trong `common`;
- tách order-service;
- Saga với Inventory và với Payment (ví giả trong process);
- bước người mua thanh toán, hạn chót, huỷ đơn;
- TTL lưới an toàn;
- endpoint nội bộ và consumer xoá giỏ trong monolith;
- route Order ở gateway, phần web của 7.9 (trừ giao hàng);
- client `marketplace-order`.

**Hoàn thành khi:**
1. `smoke.sh` (viết lại cho luồng bất đồng bộ) xanh trong CI. Nó đi qua các bước: checkout hai shop → chờ `RESERVED` → thanh toán → `PAID` → người bán xác nhận. Đơn trên 10.000 thì thanh toán thất bại, quay về `RESERVED`, người mua huỷ, đơn thành `CANCELLED(BUYER_CANCELLED)` và tồn kho trở lại. Kiểm tra giỏ được xoá, `/internal/carts/...` trả 404 qua gateway và 403 với token người dùng.
2. Có test cho M2, M3, M4 và K6 (9.1).
3. `scripts/demo-outage-recovery.sh` chạy được:
   - tắt Kafka: checkout vẫn `200`, đơn chờ ở `PENDING`, bật lại thì sang `RESERVED`;
   - `kill` order-service ngay sau checkout rồi bật lại: đơn đi tiếp;
   - tắt monolith: đơn đã tạo vẫn thanh toán và xác nhận được;
   - tắt order-service: vẫn xem sản phẩm và thêm vào giỏ được.
4. `scripts/k6-duplicate-replay.sh` (9.2) chạy được với order, inventory, payment và monolith.
5. Có ADR-003 (outbox tự viết, kèm mục "khi nào chuyển sang Debezium") và ADR-004 (tách Order ở giai đoạn 4).

### 4b — Ví và thanh toán đúng một lần

**Phạm vi:**
- wallet-provider;
- client HTTP của Payment với cơ chế gửi lại và job quét;
- xoá quy tắc 10.000;
- proxy `wallet` trong Toxiproxy;
- `seed-demo.sh` nạp tiền cho người mua demo.

**Hoàn thành khi:**
1. `smoke.sh` dùng ví thật: người mua ít tiền thanh toán thất bại, nạp thêm rồi thử lại thì thành công.
2. Có test M1 (9.1). `scripts/demo-payment-timeout.sh` đổi kết luận: ví trả lời chậm 5 s, đơn vẫn thành `PAID`, ví chỉ có một giao dịch, số dư giảm đúng một lần.
3. `scripts/k1-payment-retry.sh` và `scripts/k4-payment-outage.sh` chạy được (9.2).
4. Bảng K1–K6 ghi K3 "một phần": bấm thanh toán hai lần chỉ tạo một lần thử; checkout trùng chờ giai đoạn 5.

### 4c — Giao hàng, email và hoàn thiện giai đoạn

**Phạm vi:**
- shipping-service, notification-service, Mailpit;
- Order nghe `shipping-events`;
- nhãn giao hàng trên web;
- client `marketplace-notification`.

**Hoàn thành khi:**
1. `smoke.sh` đi tới `DELIVERED` (CI đặt độ trễ giao hàng ngắn) và kiểm tra Mailpit qua API của nó: có email đã thanh toán gửi người mua và email đơn mới gửi người bán.
2. `k6-duplicate-replay.sh` thêm shipping và notification: đọc lại từ đầu không tạo vận đơn mới, không gửi thêm email.
3. Có ADR-005 (orchestration cho thanh toán, choreography cho giao hàng, email và giỏ hàng).
4. README có:
   - sơ đồ Saga;
   - bảng các kịch bản lỗi và cách chạy;
   - cổng mới;
   - ghi chú `down -v`.
5. Journal giai đoạn 4 hoàn chỉnh. Mục 9 của thiết kế tổng ghi giai đoạn 4 đã hoàn thành.

## 9. Kiểm thử và script kịch bản

### 9.1 Test (JUnit, Testcontainers với Postgres và Kafka thật, WireMock cho REST)

| Chứng minh | Test (tên gợi ý) | Ở đâu | Mốc |
|---|---|---|---|
| **M1** không còn | `walletAnswersAfterTimeout_sameMerchantTxnIdResent_chargedOnce`: WireMock trả chậm hơn timeout ở lần đầu; kiểm tra lần gọi sau dùng cùng mã, chỉ có một `PaymentSucceeded` | payment | 4b |
| **M1** không còn | `paying_pastDeadline_isNeverCancelled_thenPaid` | order | 4a |
| **M2** không còn | `paymentSucceeded_writesCommitStockInSameTransaction`; `commitStock_failingTransiently_isRetriedUntilCommitted` | order, inventory | 4a |
| **M3** không còn | tương tự với `ReleaseStock` (huỷ, hết hạn, thanh toán thất bại sau hạn) | order, inventory | 4a |
| **M4** không còn | `outbox_rowsWrittenWhileKafkaDown_areSentLaterInOrder`; `results_publishedWhileConsumerStopped_areProcessedAfterRestart` | common, order | 4a |
| **K6** trùng | `duplicateMessage_appliedOnce` cho từng consumer | mọi service đọc Kafka | 4a, 4c |
| **K6** sai thứ tự | `stalePaymentResult_isIgnored`; `deliveredBeforeDispatched_endsDelivered` | order | 4a, 4c |
| Dead-letter topic | `malformedMessage_goesToDlt`; `databaseDown_isRetriedNotDeadLettered` | common hoặc một service | 4a |
| K3 (một phần) | `payTwice_startsOneAttempt` | order | 4a |
| K3 (giai đoạn 5) | `checkoutTwiceAtOnce_createsOrdersOnce`, tắt bằng `@Disabled("K3, phase 5 idempotency key")`, thay cho test K3 đang tắt ở monolith | order | 4a |
| Ví | debit idempotent; `409` khi khác số tiền; hai debit cùng mã chạy đồng thời; không bao giờ âm | wallet-provider | 4b |
| Hạn chót | hết hạn thì huỷ và trả hàng; tranh chấp giữa người mua bấm thanh toán và job | order | 4a |

Các test hiện có của Order trong monolith chuyển sang order-service và viết lại cho luồng mới. `PaymentTimeoutTests` (đang tái hiện M1) bị thay bằng các test M1 ở trên. Không có test JVM nào chạy xuyên nhiều service: phần đó do `smoke.sh` và các script kịch bản đảm nhận.

### 9.2 Script kịch bản

| Script | Kịch bản | Mốc |
|---|---|---|
| `smoke.sh` | luồng chính, xem 8 | 4a–4c |
| `demo-outage-recovery.sh` | M4: Kafka chết, Order bị kill, monolith chết, Order chết | 4a |
| `k6-duplicate-replay.sh` | K6: chạy vài đơn tới cuối luồng, chụp trạng thái (đơn, tồn kho, lần thử thanh toán, số dư, vận đơn, số email), dừng các consumer, đưa offset của từng consumer group về đầu bằng `kafka-consumer-groups.sh`, bật lại, so trạng thái: phải y hệt | 4a, 4c |
| `k1-payment-retry.sh` | K1: thanh toán thất bại, nạp tiền, thử lại thì thành công; một đơn khác để quá hạn (`ORDER_PAYMENT_DEADLINE=30s`) thì bị huỷ và hàng về kho | 4b |
| `k4-payment-outage.sh` | K4: (a) dừng container payment, bấm thanh toán, đơn ở `PAYING` qua cả hạn chót, bật lại thì `PAID`; (b) tắt proxy `wallet`, Payment gửi lại nhiều lần, bật lại thì `PAID`; cả hai trường hợp số dư chỉ giảm một lần. In thời gian phục hồi | 4b |
| `demo-payment-timeout.sh` | M1 đã được giải (xem 4b) | 4b |
| `k5-slow-inventory.sh` | Chạy lại mức 3. Checkout giờ không chạm Inventory, nên số liệu cho thấy checkout không bị Inventory chậm ảnh hưởng. Các mức khác giữ số liệu của giai đoạn 3 làm lịch sử. Người lập kế hoạch sửa công tắc và nơi lấy trạng thái breaker (gateway, order-service) | 4a |

### 9.3 Số liệu cho journal

- **Độ trễ checkout qua gateway**, so với giai đoạn 3 (p50 66,7 ms, p95 120,8 ms, p99 174,3 ms, ≈ 204 checkout/giây). *(Quyết định của người viết.)*
  - **Vì sao phải sửa script:** `checkout-baseline.js` hiện cho mỗi người mua lặp liên tục "thêm sản phẩm, checkout". Ở giai đoạn 4, giỏ chỉ được xoá sau khoảng trễ của outbox. Nếu giữ nguyên script, lần checkout sau sẽ gặp lại sản phẩm cũ và tạo đơn trùng. Một `OrderPlaced` đến muộn còn có thể xoá sản phẩm vừa thêm lại, khiến checkout sau trả `422`.
  - **Cách sửa:** sau mỗi checkout, script chờ tới khi giỏ rỗng rồi mới lặp tiếp. Thời gian chờ không tính vào độ trễ checkout. Kiểm tra "mọi đơn đã thanh toán" đổi thành "mọi đơn ở `PENDING`".
  - **So sánh với giai đoạn 3:** chỉ **độ trễ của request checkout** so được trực tiếp. Throughput vẫn ghi lại, nhưng ghi rõ là không so được, vì vòng lặp giờ có thêm thời gian chờ giỏ được xoá.
- **Thời gian từ `PENDING` tới `RESERVED`** (p50, p95), lúc không tải và trong cùng lần chạy baseline: chi phí của hai lượt đi qua outbox. Tính từ `order-events` bằng `updatedAt` của `OrderReserved` trừ `createdAt`, không cần thêm cột.
- Thời gian phục hồi trong `k4-payment-outage.sh` và `demo-outage-recovery.sh`.

## 10. Tài liệu

- **ADR-003, Transactional Outbox tự viết:**
  - so với Debezium;
  - at-least-once và chỗ có thể gửi trùng;
  - khoá advisory;
  - mục "khi nào chuyển sang Debezium".
- **ADR-004, tách Order ở giai đoạn 4:** lý do ở 6.2.1 của thiết kế tổng, kèm phần đối chiếu với production.
- **ADR-005, orchestration và choreography:**
  - thanh toán dùng orchestration vì cần một bên quyết định hạn chót và trạng thái;
  - giao hàng, email và giỏ hàng dùng choreography vì chỉ là phản ứng;
  - giới hạn email trùng (7.7).
- **Journal giai đoạn 4:**
  - mỗi mốc một phần;
  - M1–M4 trước và sau;
  - số liệu ở 9.3;
  - các giới hạn đã biết: đơn trùng trong khoảng trễ của outbox, ví chết lâu hơn 24 giờ, email trùng, `processed_messages` không được dọn, message nằm trong dead-letter topic phải xử lý tay.
- **README:** sơ đồ kiến trúc và Saga, cổng, cách chạy từng kịch bản, cách xem dead-letter topic, Mailpit ở `http://localhost:8025`.
- **Thiết kế tổng mục 9:** tiến độ theo mốc, bảng K1–K6, các khoản nợ đã trả và nợ mới.

## 11. Để lại cho người lập kế hoạch

- Phiên bản và image: Kafka, Spring Kafka, module Kafka của Testcontainers, Mailpit, starter mail. Xác minh bằng Context7 (mục 3).
- Cách cấu hình `DefaultErrorHandler` để mỗi loại lỗi ở 4.4 có giãn cách riêng.
- Cách `common` kích hoạt outbox và consumer idempotent: auto-configuration hay `@Import`. Dependency Kafka ở `common` khai báo `optional`, để gateway và web không kéo theo Kafka.
- Tên package, tên class, tên field của DTO REST, và đường dẫn chính xác của endpoint nội bộ (miễn giữ đúng ý nghĩa ở 7.2).
- Thuật toán gửi theo lô của outbox (6.3), miễn giữ hai bất biến: không đánh dấu đã gửi khi chưa có xác nhận của Kafka; thứ tự theo key được giữ khi không có lỗi.
- Thứ tự task trong từng mốc. Gợi ý cho 4a:
  1. Kafka trong Compose, outbox và consumer trong `common`;
  2. order-service với checkout và endpoint nội bộ của monolith;
  3. Saga với Inventory;
  4. Saga với Payment, hạn chót;
  5. gateway và web;
  6. script và tài liệu.
- Gắn tag `phase-3` tại `3f8e329` trước khi bắt đầu, như tag `phase-2`.
