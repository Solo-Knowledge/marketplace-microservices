# ADR-005: Orchestration cho thanh toán, choreography cho giao hàng, email và giỏ hàng

- Ngày: 2026-12-12
- Trạng thái: chấp nhận
- Thiết kế chi tiết: mục 7.6 và 7.7 của [spec giai đoạn 4](../superpowers/specs/2026-12-09-giai-doan-4-event-driven-saga-design.md), mục 6.3 của [thiết kế tổng](../superpowers/specs/2026-12-08-marketplace-microservices-design.md)

## Context

Sau giai đoạn 4 có năm việc chạy bằng message qua Kafka: giữ hàng và thanh toán (Order, Inventory, Payment), xoá giỏ (monolith), giao hàng (Shipping) và email (Notification). Mỗi việc có thể đi theo một trong hai kiểu:

- **Orchestration:** một bên giữ trạng thái và ra lệnh cho các bên khác, rồi nhận kết quả (`ReserveStock`, `ChargePayment`...).
- **Choreography:** không ai ra lệnh; mỗi bên nghe một event rồi tự quyết định làm gì (`OrderPlaced`, `OrderSellerConfirmed`...).

Câu hỏi: dùng kiểu nào cho việc nào, và vì sao không dùng một kiểu cho tất cả.

## Decision

**Thanh toán (cùng giữ hàng) dùng orchestration; giao hàng, email và xoá giỏ dùng choreography.**

### Thanh toán: orchestration, Order là bên điều phối

Order là bên **duy nhất** quyết định hạn chót thanh toán và trạng thái đơn. Lý do:

- Hạn chót là một quyết định có điều kiện: đơn `RESERVED` quá hạn thì huỷ, nhưng đơn `PAYING` thì không bao giờ bị huỷ (giải M1). Quy tắc này cần một nơi thấy cả trạng thái, cả giờ, cả kết quả thanh toán đến muộn. Chia ra nhiều bên tự phản ứng thì mỗi bên giữ một mảnh của quy tắc và không bên nào bảo đảm được nó.
- Có **bù trừ**: thanh toán thất bại, quá hạn hay người mua huỷ thì phải trả hàng (`ReleaseStock`). Bên nào ra lệnh bù thì phải biết lệnh nào đã đi. Đó là việc của bên điều phối.
- Inventory và Payment không biết đơn hàng là gì ngoài `orderId`; họ chỉ làm lệnh nhận được và trả kết quả. Đổi quy tắc đơn (ví dụ hạn chót) chỉ sửa Order.

### Giao hàng, email và xoá giỏ: choreography

Ba việc này chỉ là **phản ứng với một event đã xảy ra**, và không có bù trừ:

- **Giao hàng:** Shipping nghe `OrderSellerConfirmed` trên `order-events`, tạo vận đơn, rồi phát `ShipmentDispatched` và `ShipmentDelivered` lên `shipping-events`; Order nghe và đổi trạng thái sang `SHIPPING`, `DELIVERED`. Vận đơn do giả lập tạo nên không bao giờ thất bại, và không có bước nào phải hoàn tác.
- **Email:** Notification nghe `order-events` và gửi thư. Email đã gửi không rút lại được; không gửi được thì thử lại chứ không huỷ gì.
- **Xoá giỏ:** monolith nghe `OrderPlaced` ([ADR-004](0004-split-order-in-phase-4.md)). Order không cần biết giỏ hàng tồn tại.

Nếu điều phối cả ba từ Order, Order phải biết thêm ba bên chỉ để ra lệnh cho những việc không ảnh hưởng tới trạng thái đơn, và thêm một bên nghe event phải sửa Order. Với choreography, thêm một người nghe `order-events` (ví dụ SMS) không đụng tới Order. Cái giá: luồng "đơn được giao thế nào" không nằm ở một chỗ; phải đọc Shipping, rồi phần nghe `shipping-events` của Order.

### Hai chi tiết của 4c

1. **`trackingCode` có trong cả `ShipmentDispatched` lẫn `ShipmentDelivered`.** Nếu `ShipmentDelivered` đến trước `ShipmentDispatched` (K6, sai thứ tự), Order vẫn đưa đơn sang `DELIVERED` và vẫn có mã vận đơn để ghi vào đơn. Nếu chỉ `ShipmentDispatched` mang mã, đơn đó sẽ thiếu mã mãi, vì sau `DELIVERED` trạng thái không đi lùi và event `ShipmentDispatched` đến sau bị bỏ qua. Message chỉ được thêm field (mục 6.2 của spec), nên đây là thêm một field ở `ShipmentDelivered`.
2. **Email có thể gửi trùng** (xem Hệ quả).

## Consequences

Được:

- Order giữ toàn bộ quy tắc trạng thái và hạn chót ở một nơi, kiểm thử được bằng test (`PaymentDeadlineTests`, `PaymentSagaTests`).
- Thêm người nghe `order-events` hay `shipping-events` không sửa bên phát.
- Shipping và Notification chết thì đơn vẫn đi tiếp tới `SELLER_CONFIRMED`; event chờ trong Kafka, xử lý khi service bật lại. `k6-duplicate-replay.sh` đọc lại mọi topic từ đầu mà không tạo vận đơn mới và không gửi thêm email.

Mất:

- **Email trùng khi service chết giữa lúc gửi và lúc commit.** Notification ghi `processed_messages`, gửi email qua SMTP, rồi mới commit (spec 7.7). Gửi lỗi thì rollback và thử lại, nên không mất email. Nhưng SMTP và PostgreSQL không chung một transaction: nếu service chết **sau khi SMTP đã nhận thư nhưng trước khi commit**, message được xử lý lại và người nhận có hai thư. Đây là at-least-once, không phải exactly-once; chống được hoàn toàn cần khoá idempotency ở phía nhận thư, mà SMTP không có. Cùng lý do: OrderPaid gửi hai thư (người mua rồi người bán), nên nếu lần gửi thứ hai lỗi thì lần thử lại gửi lại cả thư đầu (các lần tra địa chỉ đã làm xong trước khi gửi, nên lỗi tra cứu thì không trùng). Đã chọn "có thể trùng" hơn "có thể mất" cho một email thông báo.
- **Không có một nơi nào cho biết "luồng giao hàng đang ở đâu"** ngoài trạng thái đơn. Shipping không có API HTTP.
- Thứ tự giữa hai topic (`order-events`, `shipping-events`) không được bảo đảm; Order phải chịu được event đến sai thứ tự, và bỏ qua event làm trạng thái lùi.

## Đối chiếu với production

Nội dung này là cách phổ biến chứ không phải số liệu đo, nên chỉ ghi ở mức nguyên tắc:

- Các sàn lớn thường giữ **một bên điều phối cho chuỗi có tiền và có bù trừ** (đặt đơn, thanh toán, trừ kho), vì khi có sự cố phải biết chính xác bước nào đã xong. Phần thông báo, tích điểm, phân tích chạy theo kiểu phản ứng với event, vì số người nghe thay đổi thường xuyên.
- Hệ thống thực dùng khoá idempotency do nhà cung cấp email hỗ trợ (hoặc chấp nhận trùng như ở đây) và theo dõi tỷ lệ trùng; Mailpit trong dự án này không có khái niệm đó.
- Dự án này nhỏ hơn rất nhiều: một Order điều phối vài bước, không có công cụ workflow riêng (Temporal, Camunda...). Việc chọn orchestration viết tay trong Order là có chủ đích, để thấy rõ trạng thái và hạn chót nằm ở đâu.

## Alternatives

| Hướng | Vì sao không chọn |
|---|---|
| Choreography cho cả thanh toán | Quy tắc hạn chót và "không huỷ đơn `PAYING`" bị chia ra nhiều bên; bù trừ không có chủ |
| Orchestration cho cả giao hàng, email và giỏ | Order phải biết và ra lệnh cho ba bên không ảnh hưởng tới trạng thái đơn; thêm người nghe thì phải sửa Order |
| Gửi email trong cùng bước với đổi trạng thái đơn | Order phụ thuộc SMTP và Keycloak; Keycloak chết thì đơn không đi tiếp |
| Ghi "đã gửi" sau khi gửi (không rollback khi lỗi) | Gửi lỗi giữa chừng thì mất email; chọn trùng thay vì mất |
