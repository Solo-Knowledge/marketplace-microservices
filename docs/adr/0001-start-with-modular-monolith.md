# ADR-001: Bắt đầu bằng modular monolith

- Ngày: 2026-12-08
- Trạng thái: chấp nhận

## Context

Đích của dự án là một sàn nhiều người bán chạy bằng microservice, dùng để trình bày cách thiết kế hệ phân tán: Saga, Transactional Outbox, idempotent consumer, circuit breaker, CQRS. Dự án do một người làm, khoảng 30 giờ/tuần, chạy trên một máy cá nhân (WSL2, ~15 GB RAM).

Một pattern phân tán chỉ có giá trị trình bày khi chỉ ra được vấn đề nó giải quyết. Muốn vậy cần một điểm xuất phát chưa có vấn đề đó, và số liệu để so sánh trước/sau.

## Decision

Bắt đầu bằng **một ứng dụng Spring Boot, một database**, chia thành các module theo bounded context (`catalog`, `inventory`, `payment`, `cart`, `order`), sau đó tách dần từng module thành service.

Để việc tách về sau là khả thi, ranh giới được giữ bằng các quy tắc kiểm tra được:

- Mỗi package cấp một dưới `com.marketplace` là một module Spring Modulith. `ModularityTests` làm build hỏng khi một module dùng kiểu nội bộ của module khác hoặc khi có vòng phụ thuộc. `common` là module mở.
- Module chỉ gọi nhau qua interface và record `public` ở package gốc (`CatalogApi`, `InventoryApi`, `PaymentApi`, `CartApi`).
- Bảng của module nào chỉ module đó đọc/ghi; không có foreign key giữa bảng của hai module. (Quy tắc này do review giữ, chưa có test tự động.)
- Sự kiện nội bộ (`ProductCreated`) đi qua event publication registry của Modulith, ghi cùng transaction với dữ liệu — tiền thân của Transactional Outbox ở giai đoạn 4.

## Consequences

Được:

- Checkout đúng đắn bằng transaction cục bộ: mỗi shop một đơn, mỗi đơn một transaction (giữ hàng, thu tiền, chốt hoặc trả hàng).
- Một lệnh là chạy; debug một tiến trình.
- Có baseline đo được để so sánh khi tách service ([journal giai đoạn 2](../journal/phase-2-modular-monolith.md)).

Mất:

- Đến giai đoạn 3 mới có microservice.
- Phải viết lại một phần khi tách. Cụ thể: transaction của checkout đang trải trên bảng của ba module (`order`, `inventory`, `payment`); khi `inventory` và `payment` có database riêng, tính nguyên tử này biến mất và phải thay bằng Saga.
- `InventoryApi` và `PaymentApi` yêu cầu transaction của bên gọi (`Propagation.MANDATORY`). Đó là hợp đồng chỉ tồn tại trong monolith.
- Một lỗi hoặc một lần deploy ảnh hưởng tất cả module.

## Alternatives

| Hướng | Mô tả | Vì sao không chọn |
|---|---|---|
| Microservice ngay từ đầu | Dựng Spring Cloud, Kafka và 6–7 service từ tuần đầu | Đưa vào quá nhiều thứ cùng lúc, khó debug, dùng pattern trước khi có lý do |
| Bắt đầu 2 service rồi mở rộng | Order + Inventory gọi REST, mỗi giai đoạn thêm một service | Gánh chi phí vận hành từ sớm và không có điểm so sánh với monolith |
