# Marketplace microservices

[![CI](https://github.com/Solo-Knowledge/marketplace-microservices/actions/workflows/ci.yml/badge.svg)](https://github.com/Solo-Knowledge/marketplace-microservices/actions/workflows/ci.yml)

Dự án portfolio về thiết kế hệ phân tán bằng Java: một sàn thương mại điện tử nhiều người bán, bắt đầu từ modular monolith rồi tách dần thành microservice, mỗi bước xuất phát từ một vấn đề cụ thể. Xem [thiết kế và lộ trình](docs/superpowers/specs/2026-12-08-marketplace-microservices-design.md).

**Trạng thái:** Giai đoạn 2/8 — modular monolith: catalog, tồn kho, giỏ hàng, đặt hàng, thanh toán giả lập; phân quyền người mua/người bán.

Java 25 · Spring Boot 4.1 · Spring Modulith 2.1 · Keycloak 26.8 · PostgreSQL 18 · Flyway · Testcontainers · Docker Compose · k6

## Chạy nhanh

Chỉ cần Docker (có Docker Compose).

```bash
docker compose up --build
```

Ở một terminal khác, tạo dữ liệu demo rồi kiểm tra end-to-end (cần `curl` và `jq`):

```bash
bash scripts/seed-demo.sh   # 2 shop (Nhà Trà, Góc Sách), mỗi shop 3 sản phẩm; chạy lại không sao
bash scripts/smoke.sh
```

Giao diện web ở **`http://localhost:8081`**: đăng nhập bằng một [tài khoản demo](#tài-khoản-demo), người mua vào trang sản phẩm, người bán vào "Shop của tôi". API chạy ở `http://localhost:8080`, Keycloak ở `http://localhost:8180`; cổng 8080, 8081, 8180 và 5432 phải đang trống. Muốn đổi mật khẩu database hoặc mật khẩu admin Keycloak (mặc định cho môi trường dev: `admin`/`admin`), sao chép `.env.example` thành `.env` trước lần chạy đầu tiên.

Dừng: `docker compose down` (thêm `-v` để xoá cả dữ liệu).

> Nếu còn volume dữ liệu từ giai đoạn 1, nên chạy `docker compose down -v` trước: shop tạo khi chưa có đăng nhập không thuộc về ai và sản phẩm cũ không có tồn kho.

## Tài khoản demo

Chỉ dùng cho demo cục bộ. **Mật khẩu trùng tên đăng nhập.**

| Người dùng | Mật khẩu | Vai trò | Trên giao diện web |
|---|---|---|---|
| `seller1`, `seller2` | `seller1`, `seller2` | người bán (`seller`) | shop, sản phẩm, tồn kho, xác nhận đơn |
| `buyer1`, `buyer2` | `buyer1`, `buyer2` | người mua (`buyer`) | xem hàng, giỏ, thanh toán, lịch sử đơn |
| `buyer01` … `buyer20` | như tên | người mua dùng cho load test | |

Sau `seed-demo.sh`, `seller1` sở hữu shop "Nhà Trà", `seller2` sở hữu "Góc Sách". Sản phẩm "Bộ sách sưu tầm bìa da" giá 12000.00, cao hơn hạn mức của cổng thanh toán giả lập, nên đơn có nó bị huỷ với lý do "Thanh toán bị từ chối". Đăng xuất trên giao diện là đăng xuất cả ở Keycloak, nên có thể đổi tài khoản mà không cần xoá cookie.

Lấy token:

```bash
curl -s http://localhost:8180/realms/marketplace/protocol/openid-connect/token \
  -d grant_type=password -d client_id=marketplace-cli -d username=buyer1 -d password=buyer1 | jq -r .access_token
```

Client `marketplace-cli` bật *Direct Access Grants* (đổi mật khẩu lấy token trực tiếp) để demo bằng dòng lệnh; không dùng cách này cho ứng dụng thật. Giao diện web dùng client riêng `marketplace-web`: Authorization Code + PKCE, public client nên không có secret trong repo. Cấu hình realm: [keycloak/marketplace-realm.json](keycloak/marketplace-realm.json).

## Phát triển

Cần JDK 25 và Docker (test dùng PostgreSQL thật qua Testcontainers, không cần Keycloak). Maven không cần cài, đã có Maven Wrapper.

```bash
docker compose up -d postgres keycloak   # database và Keycloak
./mvnw -pl monolith spring-boot:run      # chạy API (cổng 8080)
./mvnw -pl web spring-boot:run           # chạy giao diện web (cổng 8081), ở terminal khác
./mvnw verify                            # build và test cả hai module
```

Test của `web` không cần Keycloak hay monolith: MockMvc đăng nhập giả bằng OIDC và API được thay bằng `MockRestServiceServer`.

Nếu đã đặt mật khẩu trong `.env`, hãy `export POSTGRES_PASSWORD=...` trước khi chạy app bằng Maven (Maven không đọc `.env`).

## Module

Repo có hai app Spring Boot: `monolith` (API) và `web` (giao diện cho người mua và người bán).

```mermaid
graph LR
    browser[Trình duyệt] -- cookie phiên --> web
    browser -. đăng nhập / đăng xuất .-> keycloak[Keycloak]
    web -- "Bearer token của người dùng (token relay)" --> monolith
    web -. đổi code lấy token .-> keycloak
```

`web` là một BFF (Thymeleaf + HTMX): đăng nhập Keycloak phía server, giữ token trong phiên, gọi API bằng token của chính người dùng. Nó không có database và không chứa logic nghiệp vụ; monolith vẫn là nơi kiểm tra quyền. Thiết kế: [web UI cho người mua và người bán](docs/superpowers/specs/2026-12-08-web-ui-buyer-seller-design.md).

Các module bên trong monolith:

```mermaid
graph TD
    order --> cart
    order --> catalog
    order --> inventory
    order --> payment
    cart --> catalog
    inventory --> catalog
    catalog -. ProductCreated .-> inventory
```

Mũi tên liền là gọi đồng bộ qua API `public` của module; mũi tên đứt là domain event. Mọi module đều có thể dùng `common` (lỗi, web, bảo mật). Ranh giới được kiểm tra bằng `ModularityTests`, test này cũng sinh sơ đồ PlantUML vào `monolith/target/spring-modulith-docs/`.

## API

Công khai: đọc shop, sản phẩm, tồn kho, `/actuator/health`. Còn lại cần header `Authorization: Bearer <token>`.

| Method | Path | Ai | Thành công | Lỗi riêng |
|---|---|---|---|---|
| POST | `/api/shops` | người bán | 201 | 400, 409 (slug trùng) |
| GET | `/api/seller/shops?page&size&sort` | người bán | 200 (chỉ shop của mình) | 400 (sort sai) |
| GET | `/api/shops?page&size&sort` | ai cũng được | 200 | 400 (sort sai) |
| GET | `/api/shops/{id}` | ai cũng được | 200 | 400, 404 |
| PUT | `/api/shops/{id}` | chủ shop | 200 (chỉ đổi tên) | 400, 404 |
| DELETE | `/api/shops/{id}` | chủ shop | 204 | 404, 409 (còn sản phẩm) |
| POST | `/api/products` | chủ shop | 201 | 400, 404 (shop không tồn tại) |
| GET | `/api/products?shopId&page&size&sort` | ai cũng được | 200 | 400 |
| GET | `/api/products/{id}` | ai cũng được | 200 | 400, 404 |
| PUT | `/api/products/{id}` | chủ shop | 200 (không đổi shop) | 400, 404 |
| DELETE | `/api/products/{id}` | chủ shop | 204 | 404 |
| GET | `/api/inventory/{productId}` | ai cũng được | 200 | 404 |
| PUT | `/api/inventory/{productId}` | chủ shop | 200 | 400, 404, 409 (đang có người mua) |
| GET | `/api/cart` | người mua | 200 | |
| PUT | `/api/cart/items/{productId}` | người mua | 200 (đặt số lượng 1–99) | 400, 404 |
| DELETE | `/api/cart/items/{productId}` | người mua | 204 | |
| POST | `/api/checkout` | người mua | 200 (trạng thái từng đơn) | 422 (giỏ rỗng, sản phẩm đã xoá) |
| GET | `/api/orders?page&size` | người mua | 200 | |
| GET | `/api/orders/{id}` | người mua | 200 | 404 (kể cả đơn của người khác) |
| GET | `/api/seller/shops/{shopId}/orders?status&page&size` | chủ shop | 200 | 400 |
| POST | `/api/orders/{id}/confirm` | chủ shop | 200 | 404, 409 (đơn chưa `PAID`) |

- Thiếu hoặc sai token: 401. Sai vai trò hoặc không phải chủ shop: 403.
- Tồn kho được tạo bất đồng bộ ngay sau khi tạo sản phẩm, nên trong khoảnh khắc đầu `/api/inventory/{productId}` có thể trả 404.
- Phân trang: mặc định `size=20`, tối đa 100 phần tử mỗi trang. Shop và sản phẩm mặc định `sort=createdAt,desc`; đơn hàng luôn mới nhất trước.
- Lỗi trả về dạng `application/problem+json` (RFC 9457); lỗi validation có thêm danh sách `errors` theo từng field.

### Checkout

Một lần checkout tạo **một đơn cho mỗi shop**, chung `checkoutId`. Mỗi đơn chạy trong một transaction riêng: giữ hàng → thu tiền → chốt hoặc trả hàng. Đơn của shop này hỏng không ảnh hưởng đơn của shop khác; hàng của đơn bị huỷ vẫn ở lại giỏ.

`PENDING → RESERVED → PAID → SELLER_CONFIRMED`, hoặc `CANCELLED` với lý do `OUT_OF_STOCK`, `PAYMENT_DECLINED`, `CONTENTION`.

Cổng thanh toán giả lập từ chối số tiền lớn hơn `10000.00` — đặt giá sản phẩm cao hơn mức này để xem hàng được trả lại kho.

Request mẫu (cú pháp VS Code REST Client): [http/catalog.http](http/catalog.http), [http/checkout.http](http/checkout.http).

## Tiến hoá

- **Giai đoạn 1:** một app Spring Boot, một database, module Catalog chia package theo bounded context để giai đoạn 2 kiểm tra ranh giới module mà không phải dời file.
- **Giai đoạn 2:** modular monolith hoàn chỉnh với checkout end-to-end ([ADR-001](docs/adr/0001-start-with-modular-monolith.md), [journal](docs/journal/phase-2-modular-monolith.md)). Baseline checkout với 20 người mua đồng thời, mọi thứ trên một máy: p50 15,6 ms, p95 27,6 ms, p99 128,5 ms, ≈ 645 checkout/giây, 0,06% đơn bị huỷ vì tranh chấp.
