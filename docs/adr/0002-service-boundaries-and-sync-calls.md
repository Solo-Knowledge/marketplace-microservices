# ADR-002: Ranh giới service và giao tiếp đồng bộ

- Ngày: 2026-12-08
- Trạng thái: chấp nhận
- Thiết kế chi tiết: [giai đoạn 3](../superpowers/specs/2026-12-08-giai-doan-3-tach-service-design.md)
- Thay một phần bởi: [ADR-003](0003-transactional-outbox.md), [ADR-004](0004-split-order-in-phase-4.md) (giai đoạn 4: Order thành service, checkout không còn gọi Inventory và Payment đồng bộ, client `marketplace-monolith` bị xoá)

## Context

Sau giai đoạn 2, checkout giữ hàng, thu tiền và chốt/trả hàng trong **một transaction** của monolith ([ADR-001](0001-start-with-modular-monolith.md)). Giai đoạn 3 cần hệ thống lần đầu gặp các vấn đề của gọi qua mạng: một service chậm kéo cả hệ thống chậm theo, và không còn transaction chung thì dữ liệu có thể lệch nhau. Hai vấn đề này phải **đo và tái hiện được**, không được vá tạm, vì chúng là lý do để có Saga ở giai đoạn 4.

Ràng buộc: một người làm, một máy cá nhân (~15 GB RAM), mọi thứ chạy bằng Docker Compose, repo công khai.

## Decision

**Tách Inventory và Payment trước.** Hai module này nằm giữa luồng checkout, nên tách chúng là đủ để thấy cả lỗi dây chuyền lẫn mất nhất quán. Payment không phụ thuộc ai; Inventory chỉ cần hỏi Catalog ai là chủ sản phẩm. Catalog, Cart, Order vẫn ở monolith (cổng 8090) đến giai đoạn 5.

> **Đính chính (2026-12-09):** câu "Catalog, Cart, Order vẫn ở monolith đến giai đoạn 5" sai so với lộ trình trong [spec](../superpowers/specs/2026-12-08-marketplace-microservices-design.md). Theo spec, Order được tách ở giai đoạn 4; chỉ Catalog và Cart ở lại monolith đến giai đoạn 5. Câu này được viết lúc làm tài liệu giai đoạn 3, không có thảo luận nào dẫn tới, nên không phải một quyết định. Lý do tách Order ở giai đoạn 4 ghi ở mục 6.2.1 của spec.

**Database-per-service trong một container PostgreSQL.** Mỗi service một database và một user riêng (`marketplace`, `inventory`, `payment`), tạo bằng script khởi tạo của container. Service không đọc database của nhau. Một container thay vì ba là để vừa RAM; ranh giới nằm ở user và database, không ở container.

**Không dùng service discovery hay config server (Eureka, Consul, Config Server).** Mỗi service chạy một instance, địa chỉ là tên service trong Compose, cấu hình là biến môi trường. Giai đoạn 8 giao việc này cho Kubernetes Service và ConfigMap.

**Gateway là module riêng, dùng Spring Cloud Gateway Server Web MVC.** Cùng kiểu servlet với cả dự án; không gộp vào monolith vì monolith sẽ biến mất còn gateway thì không.

- Làm: định tuyến `/api/inventory/**` sang inventory-service và `/api/**` còn lại sang monolith; **không có route** cho `/internal/**` (404) và từ chối path mập mờ (`..`, `%2e`, `;`...) trước khi định tuyến; chuyển nguyên header `Authorization`; gom OpenAPI của monolith và inventory vào một Swagger UI; tự bảo vệ trước backend chậm (timeout cho từng route, circuit breaker cho route inventory, trả `503`/`504` dạng ProblemDetail).
- Không làm: kiểm tra JWT (mỗi service tự kiểm tra), load balancing, ghi database, điều phối checkout, gộp response (việc của `web`). Gateway không biết gì về nghiệp vụ, nên đổi backend phía sau không phải sửa nó.

**Gọi nội bộ bằng OAuth2 client credentials, vai trò `service`.** Keycloak có hai confidential client (`marketplace-monolith`, `marketplace-inventory`) với service account mang vai trò `service`. `/internal/**` chỉ nhận vai trò này, nên người dùng có token hợp lệ vẫn bị 403. Dữ liệu về người mua (`buyerId`) đi trong body, không lấy từ token. Không chuyển tiếp token người dùng vì khi đó endpoint nội bộ phải nhận vai trò buyer, và Saga chạy nền ở giai đoạn 4 không có token người dùng nào để chuyển.

**Hợp đồng do bên gọi giữ, không có module DTO chung.** Order tự định nghĩa HTTP interface (`@HttpExchange`) và DTO chỉ gồm field nó dùng; inventory-service cũng vậy khi gọi Catalog. Module `common` dùng chung chỉ chứa hạ tầng (lỗi dạng ProblemDetail, chuyển vai trò Keycloak), không chứa kiểu nghiệp vụ. Một module DTO chung sẽ buộc các service build và deploy cùng nhau: distributed monolith.

**Inventory tạo dòng tồn kho khi cần.** Không còn event `ProductCreated` trong cùng JVM. Khi người bán đặt tồn kho lần đầu, inventory-service hỏi Catalog (`GET /internal/products/{id}`) để biết sản phẩm có tồn tại và ai là chủ, rồi mới tạo dòng. Không có dòng tồn kho nghĩa là "chưa đặt tồn kho", và khi giữ hàng thì coi như còn 0. Không có gì để lệch giữa hai service, không cần retry hay outbox.

**Gọi đồng bộ có Resilience4j ở bên gọi.** Monolith bọc lời gọi sang inventory và payment bằng `Retry(CircuitBreaker(Bulkhead(...)))`, timeout đặt ở HTTP client (2 s). Charge **không** retry, vì Payment chưa idempotent.

## Consequences

Được:

- Một Inventory chậm không còn kéo theo trang xem sản phẩm: ở mức 3 của thang đo K5, p95 xem sản phẩm trong pha Inventory chậm là 7 ms, so với 8,5 s khi không có timeout và breaker ([journal](../journal/phase-3-service-split.md)).
- Endpoint nội bộ không gọi được từ ngoài gateway, và không gọi được bằng token người dùng (`smoke.sh` kiểm tra cả hai).
- Mỗi service có thể đổi schema mà không ảnh hưởng service khác.

Mất:

- **Mất nhất quán.** Không còn transaction chung: timeout khi thu tiền làm khách mất tiền mà không có hàng (M1), và hàng có thể kẹt ở `reserved` (M2–M4). Giai đoạn 3 cố ý không vá; Saga và reservation TTL ở giai đoạn 4 sẽ giải.
- Checkout chậm hơn: mỗi đơn có ít nhất ba lời gọi mạng (reserve, charge, commit) và một transaction ngắn cho mỗi lần đổi trạng thái đơn. Baseline qua gateway: p50 59 ms so với 15,6 ms ở giai đoạn 2.
- Đặt tồn kho phụ thuộc đồng bộ vào Catalog: monolith không phản hồi thì người bán không đặt được tồn kho (503).
- Nhiều thứ phải vận hành hơn: 7 container, 3 database, 2 client Keycloak, secret dev trong repo (chỉ dùng cục bộ).

## Alternatives

| Hướng | Vì sao không chọn |
|---|---|
| Chuyển tiếp token người dùng cho gọi nội bộ | Endpoint nội bộ phải nhận vai trò buyer, người mua tự gọi được; Saga chạy nền không có token người dùng |
| Catalog gọi REST sang Inventory khi tạo sản phẩm | Dual write, có thể mất dữ liệu; muốn đúng phải tự viết retry hoặc outbox (nội dung giai đoạn 4) |
| Module DTO dùng chung | Các service phải deploy cùng lúc |
| Gateway WebFlux | Khác kiểu với cả dự án; chỉ đổi nếu giai đoạn 5 cần rate limit mà bản Web MVC thiếu |
| gRPC giữa service | Thêm protobuf và sinh code, khó demo bằng `curl`, không đổi câu chuyện đồng bộ → bất đồng bộ |
| Một container PostgreSQL cho mỗi service | Tốn RAM, không thêm gì cho việc trình bày ranh giới |
