# Marketplace microservices

Sàn thương mại điện tử nhiều người bán, dự án portfolio về hệ phân tán: Java 25, Spring Boot 4.1, Kafka, PostgreSQL, Redis, Keycloak. Maven nhiều module, mỗi service một thư mục ở gốc repo. Danh sách cổng, API và biến môi trường nằm ở [README.md](README.md).

## Đọc khi cần

- Lần theo một luồng qua nhiều service, hoặc hỏi "dữ liệu này của ai": [docs/guides/architecture.md](docs/guides/architecture.md)
- Thêm endpoint, message, migration, lời gọi giữa hai service, hoặc service mới: [docs/guides/development.md](docs/guides/development.md) có checklist cho từng việc
- Stack hay test chạy sai: [docs/guides/troubleshooting.md](docs/guides/troubleshooting.md)
- Trước khi đổi ranh giới service, outbox, Saga, flash sale hay chống checkout trùng: ADR tương ứng trong [docs/adr/](docs/adr/)
- "Hành vi lạ này là lỗi hay đã biết?": mục "Giới hạn đã biết" trong [docs/journal/](docs/journal/)

## Lệnh

```bash
./mvnw -B verify                              # mọi module; cần Docker đang chạy (Testcontainers)
./mvnw -B -pl order-service -am test          # một module cùng common
./mvnw -B -pl order-service -am test -Dtest=CheckoutTests -Dsurefire.failIfNoSpecifiedTests=false
docker compose up -d --build order            # build lại một service; tên trong Compose không có đuôi -service
bash scripts/smoke.sh                         # end-to-end trên stack đang chạy
```

Giữ `-am`: thiếu nó, Maven dùng bản `common` đã cài trong `~/.m2`, có thể đã cũ.

## Bất biến

- **Gửi message qua `Outbox.append`**, trong cùng transaction với thay đổi dữ liệu. Chỉ `OutboxPublisher` và bộ xử lý dead-letter gọi Kafka trực tiếp.
- **Consumer chịu được message trùng và sai thứ tự.** Service có database bọc việc xử lý trong `IdempotentConsumer.process`. Message không còn áp dụng được với trạng thái hiện tại thì ghi log rồi bỏ qua.
- **Message chỉ được thêm field.** `order-events` được giữ vĩnh viễn và đọc lại từ đầu (K6), nên bên nhận phải đọc được cả bản cũ.
- **Mỗi bên tự định nghĩa DTO và record của mình**, chỉ gồm field nó đọc. `common` chỉ chứa hạ tầng (ADR-002).
- **Mỗi service chỉ đọc database của chính nó.** Cần dữ liệu của bên khác thì gọi `/internal/**` bằng token service, hoặc nghe event.
- **Gọi HTTP sang service khác ở ngoài transaction** (xem `CheckoutService`). Ngoại lệ có chủ đích: notification tra Keycloak và gửi SMTP bên trong `process`, chấp nhận email trùng hơn là mất (ADR-005).
- **Đơn `PAYING` không bao giờ bị huỷ**: tiền có thể đã bị trừ. Order là nơi duy nhất quyết định trạng thái đơn và hạn chót (ADR-005).
- **Migration đã commit là bất biến**, kể cả comment, vì Flyway kiểm tra checksum. Sửa schema bằng file `V<n+1>__*.sql` mới.
- **Gateway không xác thực.** Service phía sau kiểm tra JWT; `SecurityConfig` của chúng kết thúc bằng `denyAll()`, nên endpoint mới phải được khai báo ở đó.

## Quy ước

- Code, comment, tên test và commit message viết bằng tiếng Anh. Tài liệu và giao diện web viết bằng tiếng Việt.
- Commit theo Conventional Commits, scope là tên service bỏ đuôi: `fix(order): …`, `feat(inventory): …`.
- Class để package-private trừ khi package khác cần. Comment nêu lý do, không kể lại code.
- Tên test: `hànhĐộng_kếtQuả`, ví dụ `payTwice_startsOneAttempt`.
- Đổi hành vi thì cập nhật README trong cùng thay đổi. ADR và journal là lịch sử: ghi thêm đính chính thay vì viết lại.
- Chỉ ghi vào tài liệu số liệu đã đo, kèm điều kiện đo; điều chưa kiểm chứng thì ghi rõ là chưa.

## Đang thay đổi

Mốc 5c sẽ thay `monolith` (hiện chỉ còn Catalog, cổng 8090) bằng `catalog-service`. Plan: [docs/superpowers/plans/2026-12-18-giai-doan-5c-tach-catalog.md](docs/superpowers/plans/2026-12-18-giai-doan-5c-tach-catalog.md). Khi 5c xong, xoá mục này và sửa các chỗ nhắc `monolith` trong `docs/guides/`.
