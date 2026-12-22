# Kiến trúc: hệ thống chạy thế nào

Tài liệu này giúp bạn dựng mô hình trong đầu và biết mở file nào. Sơ đồ các service và sơ đồ tuần tự của checkout nằm ở [README](../../README.md#module); lý do của từng quyết định nằm ở [ADR](../adr/).

## Ý chính

Một đơn hàng cần ba việc ở ba service: giữ hàng, trừ tiền, giao hàng. Không có transaction chung cho cả ba. Vì vậy:

1. Order ghi đơn vào database của nó và **trả lời ngay**, đơn ở `PENDING`.
2. Order **ra lệnh** qua Kafka (giữ hàng, trừ tiền) và chờ kết quả. Chuỗi này gọi là Saga.
3. Bước nào hỏng thì Order ra lệnh **bù trừ**, ví dụ trả hàng về kho.

Nhờ đó Inventory hay Payment chết thì đơn chỉ chậm lại, không mất.

## Dữ liệu của ai

| Service | Giữ | Lưu ở |
|---|---|---|
| catalog-service | shop, sản phẩm, giá, chủ shop | PostgreSQL `catalog` |
| cart-service | giỏ và số phiên bản giỏ | Redis `cart:*` |
| order-service | đơn, trạng thái, hạn thanh toán, các lần checkout | PostgreSQL `orders` |
| order-query-service | bản sao để đọc của đơn (đơn, dòng hàng, dòng thời gian); không phải nguồn sự thật, xoá đi dựng lại được từ `order-events` | PostgreSQL `order_query` |
| inventory-service | tồn kho, hàng đang giữ, đợt flash sale và các suất | PostgreSQL `inventory`; Redis `inventory:*` làm cổng chặn |
| payment-service | các lần thử thanh toán | PostgreSQL `payment` |
| wallet-provider | số dư và giao dịch ví (đóng vai bên thứ ba) | PostgreSQL `wallet` |
| shipping-service | vận đơn | PostgreSQL `shipping` |
| notification-service | id các message đã xử lý | PostgreSQL `notification` |
| gateway | bucket của rate limit | Redis `gateway:*` |
| web | token trong phiên đăng nhập | bộ nhớ |

Đơn hàng **sao chép** tên sản phẩm, giá, tên shop và chủ shop lúc checkout. Vì thế đổi giá không ảnh hưởng đơn cũ, và Catalog chết thì vẫn thanh toán được.

## Hai kiểu giao tiếp

**HTTP** dùng khi cần câu trả lời ngay. Người dùng đi qua gateway vào `/api/**`. Service gọi nhau thẳng, không qua gateway, vào `/internal/**` bằng token của chính service.

**Kafka** dùng khi bên nhận có thể xử lý sau:

| Topic | Bên gửi | Bên nhận | Message |
|---|---|---|---|
| `inventory-commands` | order | inventory | `ReserveStock`, `CommitStock`, `ReleaseStock` |
| `inventory-events` | inventory | order | `StockReserved`, `StockReservationFailed` |
| `payment-commands` | order | payment | `ChargePayment` |
| `payment-events` | payment | order | `PaymentSucceeded`, `PaymentFailed` |
| `order-events` | order | cart, shipping, notification, order-query | `OrderPlaced`, `OrderPaid`, `OrderSellerConfirmed`… Mỗi lần trạng thái đổi có một event, mang toàn bộ đơn |
| `shipping-events` | shipping | order | `ShipmentDispatched`, `ShipmentDelivered` |

`*-commands` là ra lệnh cho một bên cụ thể (orchestration). `order-events` là thông báo việc đã xảy ra, ai quan tâm thì nghe (choreography). Cách chọn: [ADR-005](../adr/0005-orchestration-and-choreography.md).

## Ba cơ chế phải hiểu (và trace)

### Outbox: không mất message

Nếu ghi database xong mới gửi Kafka, app chết ở giữa là mất message. Thay vào đó, `Outbox.append` ghi message vào bảng `outbox` **trong cùng transaction** với dữ liệu. `OutboxPublisher` quét bảng mỗi 200 ms, gửi lên Kafka và chỉ đánh dấu đã gửi khi Kafka xác nhận.

Hệ quả: một message có thể được gửi **hơn một lần**. Code ở [common/messaging](../../common/src/main/java/com/marketplace/common/messaging/), lý do ở [ADR-003](../adr/0003-transactional-outbox.md).

### Consumer idempotent: nhận trùng không sao

`IdempotentConsumer.process` ghi `message-id` vào bảng `processed_messages` cùng transaction với công việc. Id đã có thì bỏ qua. Cart không có database; script Lua của nó chỉ xoá những dòng không đổi kể từ lúc checkout, nên chạy lại cũng không sao.

Message còn có thể đến **muộn hoặc sai thứ tự**. `OrderService` vì thế kiểm tra trạng thái trước khi áp dụng, và bỏ qua kết quả của một lần thanh toán không còn là lần hiện tại.

### Khoá lạc quan: hai thay đổi cùng lúc

Người mua bấm "Thanh toán" đúng lúc job hạn chót huỷ đơn: chỉ một bên thắng, nhờ cột phiên bản trên đơn. Bên thua nhận `OptimisticLockingFailureException` rồi đọc lại đơn. Xem `OrderService.pay` và `PaymentDeadlineJob`.

### Trace: một đơn, một trace

Đơn hàng dừng trong database nhiều lần (outbox, lần thử thanh toán, vận đơn, chờ người mua), mà ngữ cảnh trace bình thường chỉ đi theo lời gọi HTTP hay message đang chạy. Vì vậy chỗ chờ nào cũng lưu ngữ cảnh trace (`{"traceparent":"00-…"}`) cùng dòng, trong cùng transaction, và job đọc dòng đó ra thì tiếp tục đúng trace ấy (`TraceContexts` trong [common/tracing](../../common/src/main/java/com/marketplace/common/tracing/)). Đơn nhớ trace của checkout (`orders.trace_context`), nên cả hành trình tới `DELIVERED` là một trace; span outbox bắt đầu lúc dòng được ghi, nên thấy được message chờ bao lâu. Thiếu ngữ cảnh thì việc vẫn chạy, chỉ không có trace. Lý do ở [ADR-008](../adr/0008-traces-across-database-waits.md).

## Phần đọc của đơn (CQRS)

Order giữ máy trạng thái và nhận mọi lệnh (`POST`). Mọi truy vấn đơn (`GET /api/orders/**`, `GET /api/seller/shops/*/orders`) do `order-query-service` trả lời từ database `order_query`, thứ nó dựng chỉ bằng cách nghe `order-events`; gateway chia route theo method. Order Query không gọi Order, kể cả khi thiếu đơn, và không ai quyết định nghiệp vụ dựa trên nó: Order luôn kiểm tra trạng thái của chính nó khi nhận lệnh.

Mỗi event mang toàn bộ đơn kèm `version`, nên Order Query ghi đè đơn khi `version` mới lớn hơn và bỏ qua bản cũ; dòng thời gian thì thêm cả event tới muộn (`OrderProjection.java`). Vì `order-events` giữ vĩnh viễn, read model xoá đi dựng lại được: `scripts/rebuild-order-query.sh`.

Cái giá là **độ trễ**: Order trả lời checkout trước khi event tới Order Query (outbox, Kafka, consumer), nên đơn vừa đặt có thể `404` hoặc chưa có trong danh sách trong chốc lát, và ngay sau "Thanh toán" có thể còn thấy `RESERVED`. Web xử lý bằng trang chờ khi link mang tham số `placed` (`OrderPageController`), còn phần tự cập nhật trạng thái gặp `404` thì giữ nội dung và hỏi lại lượt sau. Đo trên runner GitHub Actions (4 CPU, 15 GB) lúc không tải, 50 checkout: p95 230 ms, max 275 ms; cần đo lại trên máy local. Thiết kế: [giai đoạn 7](../superpowers/specs/2026-12-21-giai-doan-7-cqrs-read-model-design.md).

Giai đoạn 7b thêm ba thứ vào phần đọc, đều từ cùng read model:

- **Dòng thời gian** (`order_timeline`): mỗi event một dòng, nên `GET /api/orders/{id}` trả `timeline`.
- **Tìm kiếm đơn của shop**: `search_text` (tên sản phẩm bỏ dấu, viết thường, ghi lúc projection) và `LIKE` cho từng từ, lọc thêm theo ngày đặt, tiền, trạng thái (`OrderViews`).
- **Tổng quan shop** (`ShopSummaries`): số đơn theo trạng thái hiện tại, doanh thu theo `paid_at` và sản phẩm bán chạy.

Kho lưu là PostgreSQL, không có OpenSearch; vì sao, số đo và điều kiện xem lại: [ADR-009](../adr/0009-postgresql-for-the-order-read-model.md). Giới hạn đã đo: tổng quan 366 ngày ở shop 100.000 đơn trượt mục tiêu (p95 hơn một giây trên runner).

## Đi theo một đơn hàng trong code

| Bước | Mở file |
|---|---|
| 1. Gateway chọn route và áp rate limit | `gateway/…/Routes.java`, `RateLimitFilter.java` |
| 2. Đọc giỏ, tra sản phẩm, ghi đơn và outbox | `order-service/…/CheckoutService.java` |
| 3. Giữ hàng | `inventory-service/…/InventoryCommandListener.java`, `ReservationService.java` |
| 4. Đơn thành `RESERVED`, bắt đầu tính hạn | `order-service/…/InventoryReplyListener.java`, `OrderService.java` |
| 5. Người mua bấm thanh toán | `OrderService.pay` |
| 6. Gọi ví, thử lại cùng một mã giao dịch tới khi có câu trả lời | `payment-service/…/AttemptRunner.java`, `HttpWallet.java` |
| 7. Đơn thành `PAID`, chốt hàng | `order-service/…/PaymentResultListener.java` |
| 8. Người bán xác nhận, vận đơn tự chạy | `shipping-service/…/SellerConfirmedListener.java`, `ShipmentJob.java` |
| 9. Gửi email ở các bước | `notification-service/…/OrderEventListener.java` |

Muốn nhìn đủ các trạng thái và điều kiện chuyển, đọc `Order.java` cùng `OrderService.java`.

## Flash sale khác gì

"Mua ngay" gọi Inventory **đồng bộ** để giành suất trước khi tạo đơn, nên người thua bị từ chối ngay mà không để lại đơn nào. Có suất rồi thì đơn đi đúng Saga ở trên, với hạn thanh toán ngắn hơn.

Nếu giành được suất mà không tạo được đơn, Order trả suất lại ngay; nếu Order chết giữa chừng thì suất tự mở lại sau thời hạn giữ (30 s). Đọc `FlashSaleOrders.java` (order), `FlashSaleClaims.java` (inventory) và [ADR-006](../adr/0006-redis-as-the-flash-sale-gate.md).

## Trên Kubernetes: hai namespace và đường đi của telemetry

Trên k3d hệ thống ở hai namespace, mỗi namespace một release Helm. `marketplace` chứa hạ tầng (PostgreSQL, Redis, Keycloak, Kafka, Mailpit, Toxiproxy khi bật) và mười một app, với tên Service trùng tên service của Compose nên cấu hình app không đổi. `monitoring` chứa `lgtm` (Grafana, Tempo, Prometheus), `kube-state-metrics` và một collector. App gửi trace và metrics bằng OTLP tới `http://lgtm.monitoring:4318`; collector đọc cAdvisor của kubelet và `kube-state-metrics`, rồi cũng đẩy qua OTLP vào Prometheus của `lgtm`. Vì vậy dashboard "Hệ thống" nối được số liệu hạ tầng (`container_*`, `kube_*`) với số liệu app bằng nhãn `pod`: mỗi app đặt `service.instance.id` bằng tên pod. Chi tiết tên metric: [journal giai đoạn 8](../journal/phase-8-kubernetes-and-benchmark.md).

## Service chết thì sao

| Chết | Ảnh hưởng | Vẫn chạy |
|---|---|---|
| catalog-service | Không xem được sản phẩm, không checkout; gateway trả `503`, nhanh sau khi breaker mở | Thanh toán và xác nhận đơn đã có; xem giỏ (thiếu tên và giá) |
| cart-service | Không xem giỏ, không checkout; gateway trả `503`, nhanh sau khi breaker mở | Xem sản phẩm, đơn đã có |
| order-service | Không checkout, không thanh toán, huỷ hay xác nhận đơn | Xem sản phẩm, sửa giỏ, **xem đơn** (Order Query) |
| order-query-service | Không xem được đơn (danh sách, chi tiết, đơn của shop), mất cả tìm kiếm đơn và trang tổng quan của người bán; gateway trả lỗi, `503` khi breaker mở | Checkout, thanh toán, xác nhận; trạng thái đơn vẫn đi tiếp, read model đọc bù khi service sống lại |
| inventory-service | Đơn mới dừng ở `PENDING`; "Mua ngay" trả `503` | Checkout vẫn nhận đơn |
| payment-service hoặc ví | Đơn dừng ở `PAYING`, đi tiếp khi service sống lại | Mọi việc khác |
| Kafka | Message dồn trong `outbox`; đơn mới chưa xem được (chưa tới Order Query) | Checkout vẫn nhận đơn; đơn cũ vẫn xem được |
| Redis | Không dùng được giỏ, không giành được suất flash sale; rate limit cho qua | Đơn đã có |

Các script tạo lại một phần những tình huống này: [Kịch bản lỗi](../../README.md#kịch-bản-lỗi).
