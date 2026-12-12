# ADR-004: Tách Order thành service ở giai đoạn 4

- Ngày: 2026-12-10
- Trạng thái: chấp nhận
- Thiết kế chi tiết: mục 6.2.1 của [thiết kế tổng](../superpowers/specs/2026-12-08-marketplace-microservices-design.md), mục 7.1, 7.2 và 7.8 của [spec giai đoạn 4](../superpowers/specs/2026-12-09-giai-doan-4-event-driven-saga-design.md)
- Đính chính: [ADR-002](0002-service-boundaries-and-sync-calls.md) ghi "Catalog, Cart, Order vẫn ở monolith đến giai đoạn 5"; đính chính ngày 2026-12-09 trong ADR-002 đã chỉ ra câu đó sai so với lộ trình. ADR này ghi quyết định đúng.

## Context

Sau giai đoạn 3, monolith giữ Catalog, Cart và Order. Order điều phối checkout bằng REST đồng bộ sang Inventory và Payment ([ADR-002](0002-service-boundaries-and-sync-calls.md)). Giai đoạn 4 thay luồng đó bằng Saga qua Kafka. Câu hỏi: Saga nằm ở đâu, trong monolith hay trong một service Order riêng?

Lộ trình (mục 7 của thiết kế tổng) đặt việc tách Order ở giai đoạn 4. Khi bắt đầu giai đoạn 4, việc này được xem lại, vì phản mục tiêu ở mục 3 của thiết kế tổng là "tách service mà không giải thích được lý do".

## Decision

**Tách Order thành `order-service` (cổng 8084, database `orders`) ngay ở giai đoạn 4.** Catalog và Cart ở lại monolith đến giai đoạn 5. Lý do, theo 6.2.1 của thiết kế tổng:

1. **Ghi hai nơi, ngoài Saga.** Đặt đơn (database `orders`) và xoá giỏ (database `marketplace`) không còn chung một transaction. Order ghi `OrderPlaced` vào outbox cùng transaction tạo đơn; cart-service (trước 5a là monolith) có một consumer `order-events` xoá các dòng đã đặt khỏi giỏ ([`OrderPlacedListener`](../../cart-service/src/main/java/com/marketplace/cart/OrderPlacedListener.java)). Đây là ví dụ outbox thứ hai, nằm ngoài Saga, và là choreography thật giữa hai service.
2. **Sở hữu dữ liệu.** Order không đọc database của Catalog. Lúc checkout nó tra cứu sản phẩm theo lô (`GET /internal/products?ids=…`) rồi chụp tên, giá, shop, tên shop và chủ shop (`sellerId`) vào đơn. Xác nhận đơn và danh sách đơn của shop kiểm tra quyền bằng `sellerId` đã chụp, không hỏi Catalog.
3. **Phụ thuộc đồng bộ chỉ còn lúc checkout.** Order gọi monolith hai lần (đọc giỏ, tra sản phẩm), read timeout 2 s, tối đa 2 lần gọi, tức một lần thử lại (cả hai lời gọi đều là đọc), có circuit breaker và bulkhead như giai đoạn 3. Monolith chết hoặc breaker mở thì checkout trả `503`, không tạo đơn nào.
4. **Cô lập lỗi, trình diễn được.** Tắt monolith: đơn đã tạo vẫn thanh toán và được người bán xác nhận. Tắt Order: người mua vẫn xem sản phẩm và thêm vào giỏ. Cả hai được [`demo-outage-recovery.sh`](../../scripts/demo-outage-recovery.sh) chạy thật (phần 3 và 4, [journal giai đoạn 4](../journal/phase-4-event-driven-saga.md)).

Nếu không tách lúc này, giai đoạn 5 phải gánh thêm việc tách Order bên cạnh flash sale, Redis và hai lần tách khác (Cart, Catalog), và Saga viết trong monolith ở giai đoạn 4 phải chuyển ra một lần nữa.

**Cụ thể ở mốc 4a:**

- Monolith mất package `order`, Resilience4j và client Keycloak `marketplace-monolith`; nó không còn gọi service nào. Client mới `marketplace-order` (vai trò `service`) để Order gọi `/internal/**` của monolith.
- Gateway khai báo route Order **trước** route monolith, bắt `/api/checkout`, `/api/orders`, `/api/orders/**` và `/api/seller/shops/*/orders`. Route Order có timeout 10 s và circuit breaker; breaker **không đếm `503`** do Order trả, vì khi monolith chết, `503` của checkout là một câu trả lời chứ không phải dấu hiệu Order hỏng. Đếm nó thì vài checkout thất bại sẽ chặn luôn thanh toán, huỷ và xác nhận đơn, phá điểm 4 ở trên. Timeout của route monolith hạ từ 30 s xuống 10 s, vì 30 s chỉ để chờ checkout.
- Checkout tạo N đơn `PENDING` (mỗi shop một đơn) trong **một** transaction, cùng các dòng outbox `ReserveStock` và `OrderPlaced`, rồi trả `200` ngay. Không còn lời gọi mạng nào xen giữa, nên được cả hoặc mất cả (test `checkout_secondOrderFailsToSave_createsNoOrderAndNoOutboxRow`).

## Đối chiếu với production

Tìm hiểu ngày 2026-12-09, nguồn ghi ở 6.2.1 của thiết kế tổng. Các sàn lớn chia hệ thống theo **miền nghiệp vụ**, và đơn hàng/giao dịch luôn là một miền riêng:

- Taobao tách thành các "trung tâm" (người dùng, giao dịch, sản phẩm, shop) năm 2008–2009.
- Meituan tách hệ thống đơn hàng độc lập năm 2014.
- Shopee có đội Order riêng; Douyin e-commerce chạy trên hàng nghìn microservice.
- Shopify là ngoại lệ: giữ lõi là modular monolith, chỉ tách vài phần có lý do riêng, để tránh chi phí của hệ phân tán.

Ở các sàn trên, mỗi lần tách đều có lý do cụ thể, và tách quá nhỏ có cái giá đo được: năm 2023 Douyin Live phải giảm bớt số service. Dự án này nhỏ hơn các sàn đó nhiều bậc; lý do tách ở đây là lý do trình bày (bốn điểm ở trên đều chạy và đo được), không phải lý do quy mô hay tổ chức đội.

## Consequences

Được:

- Checkout nhanh hơn giai đoạn 3 và không còn phụ thuộc Inventory hay Payment: p50 / p95 / p99 13,3 / 25,0 / 51,1 ms so với 66,7 / 120,8 / 174,3 ms. Khi Inventory chậm 5 s (K5 mức 3), checkout p95 trong pha chậm là 11 ms ở 80 request/giây, so với 2.117 ms ở giai đoạn 3 ([journal giai đoạn 4](../journal/phase-4-event-driven-saga.md)).
- Hết hai khoản nợ của giai đoạn 2 và 3: xác nhận đơn trả `404` cho cả "không có đơn" lẫn "không phải chủ shop" (trước đó 403 hoặc 404); một shop lỗi giữa chừng không còn trả `500` sau khi các đơn trước đã thanh toán.
- Monolith và Order chết độc lập với nhau (điểm 4).

Mất:

- **Đơn trùng trong khoảng trễ của outbox.** Giỏ chỉ được xoá khi monolith nhận `OrderPlaced`, tức sau hai lần quét (outbox của Order, rồi consumer). Người mua checkout lại trong khoảng đó thì tạo đơn trùng với cùng sản phẩm. Đây là một dạng của K3; test `checkoutTwiceAtOnce_createsOrdersOnce` đang tắt (`@Disabled`), chờ idempotency key ở giai đoạn 5.
- **Dòng giỏ vừa thêm lại có thể bị xoá.** Người mua thêm lại đúng sản phẩm đó vào giỏ trước khi `OrderPlaced` tới thì dòng mới cũng bị xoá. Một `OrderPlaced` bị gửi lại **sau** khi đã xử lý thì không xoá gì (chống trùng theo `message-id`, test `orderPlaced_sameMessageAgain_afterBuyerReAdded_keepsTheNewLine`).
- Thêm một service, một database, một client Keycloak và một route gateway phải vận hành; Order còn có thêm một phụ thuộc đồng bộ (monolith) lúc checkout.
- Order chụp dữ liệu sản phẩm lúc đặt: đổi tên shop hay đổi chủ shop sau đó không cập nhật các đơn cũ. Với đơn hàng, đó là hành vi mong muốn (đơn ghi lại những gì đã bán), nhưng là một bản sao dữ liệu phải hiểu.

## Alternatives

| Hướng | Vì sao không chọn |
|---|---|
| Giữ Order trong monolith đến giai đoạn 5, Saga viết trong monolith | Không có ví dụ ghi hai nơi ngoài Saga, không trình diễn được cô lập lỗi; giai đoạn 5 phải tách Order cùng Cart, Catalog và flash sale, và chuyển Saga ra một lần nữa |
| Tách Order cùng Cart thành một service "giao dịch" (ByteDance, Taobao xếp giỏ hàng vào miền giao dịch) | Bỏ được việc ghi hai nơi giữa đơn và giỏ (không còn đơn trùng trong khoảng trễ), nhưng phải sửa lộ trình giai đoạn 5 (Cart dùng Redis, tách riêng) và mất ví dụ choreography giữa hai service |
| Tách cả Catalog, Cart, Order ở giai đoạn 4 | Giai đoạn 4 đã lớn (Kafka, outbox, ví, giao hàng, email); dồn thêm hai lần tách làm mất ý nghĩa "mỗi giai đoạn một vấn đề" |
