# ADR-007: Thế nào là checkout trùng

- Ngày: 2026-12-12
- Trạng thái: chấp nhận
- Thiết kế chi tiết: mục 4.5 và 7.2 của [spec giai đoạn 5](../superpowers/specs/2026-12-12-giai-doan-5-dong-thoi-va-tai-cao-design.md)

## Context

Ở giai đoạn 4, checkout tạo đơn rồi trả lời ngay; giỏ chỉ được xoá sau đó, khi `OrderPlaced` đi qua outbox và Kafka tới nơi (vài trăm mili giây). Trong khoảng đó, giỏ vẫn còn nguyên, nên một checkout nữa tạo thêm một bộ đơn thứ hai. Đây là khoản nợ K3 của giai đoạn 4. Nó xảy ra theo hai cách khác nhau:

1. **Gửi lại cùng một request.** Client mất câu trả lời (mạng đứt, timeout) và thử lại.
2. **Checkout lại cùng một giỏ.** Người mua mở hai tab, hoặc tải lại trang rồi bấm tiếp. Hai request này là hai request khác nhau, không client nào "gửi lại" cái gì.

Câu hỏi: "trùng" nghĩa là gì, và dựa vào đâu để nhận ra?

## Decision

**Cả hai đều là trùng. Một lần checkout được định danh bằng `(người mua, phiên bản giỏ)`, và client có thể thêm `Idempotency-Key`.**

- Giỏ (ở cart-service, trong Redis) có **số phiên bản**, tăng mỗi lần giỏ đổi. Order ghi `(buyer_id, cart_version)` vào bảng `checkouts`, cùng transaction với việc tạo đơn, và `UNIQUE(buyer_id, cart_version)` bảo đảm mỗi phiên bản giỏ chỉ có một lần checkout. Checkout lại cùng phiên bản thì nhận lại đúng bộ đơn cũ.
- Header `Idempotency-Key` (tuỳ chọn, 1-100 ký tự in được) được ghi cùng dòng, với `UNIQUE(buyer_id, idempotency_key)`. Đây là cách chuẩn cho trường hợp 1.
- Trả lại kết quả cũ là `200`, cùng `checkoutId`, **trạng thái hiện tại** của các đơn (không phải bản chụp lúc đầu), kèm header `Idempotent-Replayed: true`.

### Vì sao chọn phiên bản giỏ, không chỉ `Idempotency-Key`

Chỉ dùng khoá (hướng A của spec) chống được trường hợp 1 nhưng không chống được trường hợp 2: hai tab mang hai khoá khác nhau, nên vẫn ra hai bộ đơn. Phiên bản giỏ nhận ra "cùng một giỏ" mà client không phải làm gì; web không gửi gì thêm. Cái giá: "trùng" có hai định nghĩa, phải giải thích (đây là tài liệu đó).

### Thứ tự tra cứu (mục 7.2)

1. Có `Idempotency-Key` và đã có checkout cho `(buyer, key)`: trả lại bộ đơn đó, **không đọc giỏ**.
2. Đọc giỏ từ cart-service, lấy `version`. Đã có checkout cho `(buyer, version)`: trả lại bộ đơn đó.
3. Giỏ rỗng: `422`.
4. Còn lại: tạo đơn và dòng `checkouts` trong một transaction. Hai checkout đồng thời đụng `UNIQUE`: bên thua đọc lại và trả kết quả của bên thắng.

Khoá được tra trước giỏ vì đó là lý do khoá tồn tại: client mất câu trả lời rồi gửi lại **sau khi giỏ đã được xoá** phải nhận lại bộ đơn cũ, không phải `422 Cart is empty` (test `checkout_sameKeyAfterCartCleared_replaysWithoutReadingTheCart`). Một request không có khoá đến sau khi giỏ đã xoá rơi vào bước 3 và nhận `422`; không có đơn trùng nào được tạo, nên đó là kết quả đúng.

### Vì sao không có "cùng khoá, khác nội dung thì 422"

Các API thanh toán thường trả lỗi khi cùng khoá mà body khác. Checkout không có body: nội dung của nó là giỏ, và giỏ thay đổi đúng vì lần checkout đầu đã thành công (giỏ bị xoá). Nếu coi "giỏ đã khác" là "nội dung khác" thì mọi lần gửi lại sau khi mất câu trả lời đều bị từ chối, đúng trường hợp khoá sinh ra để phục vụ.

### Phiên bản giỏ không bao giờ lùi

AOF `everysec` của Redis có thể mất tới khoảng một giây ghi khi Redis chết. Nếu phiên bản bắt đầu lại từ 1, một giỏ mới sẽ trùng `(người mua, phiên bản)` với một checkout cũ và nhận nhầm bộ đơn cũ. Vì vậy khi khoá phiên bản không tồn tại, script Lua đặt nó bằng giờ hiện tại (mili giây) rồi mới `INCR`: phiên bản mới luôn lớn hơn mọi phiên bản trước, và vẫn nhỏ hơn 2^53 nên JavaScript và JSON đọc đúng (test `version_afterVersionKeyLost_isStillGreater`).

## Consequences

Được:

- Checkout trùng không tạo đơn trùng, dù là gửi lại, hai tab, hay hai request đồng thời. K3 trên stack thật: 15 người mua, 300 vòng, mỗi vòng 5 checkout cùng lúc (hai cùng khoá, ba không khoá); mỗi vòng đúng một `checkoutId`, đúng một `200` không có `Idempotent-Replayed`; trong database 300 dòng `checkouts` và 300 bộ đơn.
- `OrderPlaced` mang `cartVersion`, nên cart-service chỉ xoá những dòng không đổi kể từ lúc checkout; dòng người mua thêm lại ngay sau checkout được giữ.

Mất, và giới hạn đã biết:

- **Sửa giỏ trong khoảng trễ của outbox rồi checkout lại thì dòng cũ bị đặt lần nữa.** Phiên bản giỏ đã đổi, nên checkout thứ hai là một checkout mới, và các dòng cũ chưa kịp bị xoá (vì `OrderPlaced` chưa tới) có mặt trong đó. Cửa sổ chỉ vài trăm mili giây và cần một thao tác sửa giỏ xen giữa; chấp nhận được, không chống.
- **Request thua cuộc đua phiên bản giỏ với một `Idempotency-Key` mới thì không ghi khoá đó.** Hai request có hai khoá khác nhau cùng đọc một phiên bản giỏ: bên thua đụng `UNIQUE(buyer_id, cart_version)`, trả lại bộ đơn của bên thắng, nhưng dòng `checkouts` đã có khoá của bên thắng, nên khoá của bên thua không được lưu ở đâu. Nếu client của bên thua gửi lại với khoá đó **sau khi giỏ đã xoá**, khoá không khớp gì, giỏ rỗng, và nhận `422`. Hai request cùng khoá hoặc không khoá không gặp chuyện này.
- `checkouts` được giữ mãi (không dọn); bảng nhỏ, đổi lại không phải đoán khi nào một khoá hết hạn.
- Checkout giờ thêm một chặng sang cart-service, và một lần đọc giỏ cho mỗi request không khoá hoặc khoá mới. Khi K3 bắn 75 checkout đồng thời, bulkhead mặc định (20 lời gọi) của order-service tới cart-service và monolith từ chối bớt request bằng `503`; đã nâng cả hai lên 100.

## Đối chiếu với production

Nội dung này là cách phổ biến chứ không phải số liệu đo:

- Các API thanh toán (Stripe, và nhiều cổng khác) dùng header `Idempotency-Key` do client sinh: cùng khoá thì trả lại kết quả của lần đầu, kể cả khi lần đầu đã lỗi. Dự án này làm giống ở phần "trả lại kết quả cũ" và `Idempotent-Replayed`. Các dịch vụ đó thường **lưu khoá có hạn** (khoảng 24 giờ) và **so nội dung request** để từ chối cùng khoá khác nội dung; ở đây khoá giữ mãi và không so nội dung, vì checkout không có body (xem trên).
- Phiên bản giỏ tương tự một "khoá tự nhiên" của nghiệp vụ: nhiều sàn chống bấm đúp bằng cách gắn mã vào phiên giỏ hay phiên thanh toán, không bắt client phải sinh khoá.
- Production thường chạy khoá và kiểm tra trùng ở một kho dùng chung có TTL (Redis, hoặc bảng idempotency trong cùng database với dữ liệu nghiệp vụ); ở đây dùng `UNIQUE` trong database của Order vì nó cùng transaction với việc tạo đơn, nên không có khoảng hở "đã ghi khoá nhưng chưa tạo đơn".

## Alternatives

| Hướng | Vì sao không chọn |
|---|---|
| Chỉ `Idempotency-Key` (hướng A) | Hai tab mang hai khoá khác nhau nên vẫn tạo hai bộ đơn; chỉ giải một phần khoản nợ K3 |
| Khoá bằng băm nội dung giỏ | Giỏ giống hệt nhau ở hai lần mua khác nhau (mua lại cùng món) bị coi là trùng |
| Khoá phân tán ở Redis quanh checkout | Thêm một chỗ có thể chết và hết hạn giữa chừng; `UNIQUE` cùng transaction đơn giản và đúng hơn |
| Cùng khoá khác nội dung thì 422 | Checkout không có body; giỏ đổi chính vì checkout đầu đã thành công |
