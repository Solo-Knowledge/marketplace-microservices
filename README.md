# Marketplace microservices

[![CI](https://github.com/Solo-Knowledge/marketplace-microservices/actions/workflows/ci.yml/badge.svg)](https://github.com/Solo-Knowledge/marketplace-microservices/actions/workflows/ci.yml)

Dự án portfolio về thiết kế hệ phân tán bằng Java: một sàn thương mại điện tử nhiều người bán, bắt đầu từ modular monolith rồi tách dần thành microservice, mỗi bước xuất phát từ một vấn đề cụ thể. Xem [thiết kế và lộ trình](docs/superpowers/specs/2026-12-08-marketplace-microservices-design.md).

**Trạng thái:** Giai đoạn 3/8 — Inventory và Payment đã tách thành service riêng, gateway là cửa vào duy nhất, checkout gọi REST đồng bộ có timeout, circuit breaker, bulkhead và retry. Mất nhất quán khi lỗi giữa chừng được tái hiện, chưa vá (chờ Saga ở giai đoạn 4).

Java 25 · Spring Boot 4.1 · Spring Cloud Gateway 5.0 · Resilience4j 2.4 · Spring Modulith 2.1 · Keycloak 26.8 · PostgreSQL 18 · Flyway · Testcontainers · WireMock · Docker Compose · Toxiproxy · k6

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

Giao diện web ở **`http://localhost:8081`**: đăng nhập bằng một [tài khoản demo](#tài-khoản-demo), người mua vào trang sản phẩm, người bán vào "Shop của tôi". API đi qua gateway ở `http://localhost:8080` (Swagger UI: `http://localhost:8080/swagger-ui.html`), Keycloak ở `http://localhost:8180`. Muốn đổi mật khẩu database hoặc mật khẩu admin Keycloak (mặc định cho môi trường dev: `admin`/`admin`), sao chép `.env.example` thành `.env` trước lần chạy đầu tiên.

| Cổng | App | Ghi chú |
|---|---|---|
| 8080 | gateway | cửa vào duy nhất cho API; `/internal/**` không có route (404) |
| 8081 | web | giao diện người mua và người bán |
| 8090 | monolith | catalog, giỏ hàng, đặt hàng; mở ra host chỉ để debug |
| 8082 | inventory-service | tồn kho, giữ hàng; chỉ để debug |
| 8083 | payment-service | thanh toán giả lập; chỉ để debug |
| 8180 | Keycloak | đăng nhập |
| 5432 | PostgreSQL | một container, ba database: `marketplace`, `inventory`, `payment` |
| 8474 | Toxiproxy | chỉ ở [chế độ chaos](#chế-độ-chaos) |

Các cổng này phải đang trống. Dừng: `docker compose down` (thêm `-v` để xoá cả dữ liệu).

> **Nâng cấp từ giai đoạn 2: chạy `docker compose down -v` trước.** Database `inventory` và `payment` chỉ được tạo khi volume PostgreSQL còn mới; tồn kho và thanh toán cũ không được chuyển sang, dữ liệu demo tạo lại bằng `seed-demo.sh`.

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
docker compose up -d postgres keycloak             # database và Keycloak
./mvnw install -DskipTests                         # một lần: các app dùng module common
./mvnw -pl monolith spring-boot:run                # monolith (cổng 8090)
./mvnw -pl inventory-service spring-boot:run       # inventory (8082), mỗi app một terminal
./mvnw -pl payment-service spring-boot:run         # payment (8083)
./mvnw -pl gateway spring-boot:run                 # gateway (8080)
./mvnw -pl web spring-boot:run                     # giao diện web (8081)
./mvnw verify                                      # build và test mọi module
```

Mặc định các app tìm nhau ở `localhost` với các cổng trên, nên không cần đặt biến môi trường. Test không cần Keycloak hay app khác: service bên kia được thay bằng WireMock, `web` dùng `MockRestServiceServer`.

Nếu đã đặt mật khẩu trong `.env`, hãy `export POSTGRES_PASSWORD=...` (và `INVENTORY_DB_PASSWORD`, `PAYMENT_DB_PASSWORD`) trước khi chạy app bằng Maven (Maven không đọc `.env`).

## Module

Repo có năm app Spring Boot và một thư viện dùng chung (`common`: lỗi dạng ProblemDetail, chuyển vai trò Keycloak; không chứa DTO nghiệp vụ).

```mermaid
graph LR
    browser[Trình duyệt] -- cookie phiên --> web
    browser -. đăng nhập / đăng xuất .-> keycloak[Keycloak]
    web -- "token người dùng" --> gateway
    gateway -- "/api/inventory/**" --> inventory[inventory-service]
    gateway -- "/api/** còn lại" --> monolith["monolith<br/>catalog · cart · order"]
    monolith -- "token service: giữ / chốt / trả hàng" --> inventory
    monolith -- "token service: thu tiền" --> payment[payment-service]
    inventory -- "token service: chủ sản phẩm" --> monolith
    monolith --- db1[(marketplace)]
    inventory --- db2[(inventory)]
    payment --- db3[(payment)]
```

- `web` là một BFF (Thymeleaf + HTMX): đăng nhập Keycloak phía server, giữ token trong phiên, gọi API qua gateway bằng token của chính người dùng. Thiết kế: [web UI cho người mua và người bán](docs/superpowers/specs/2026-12-08-web-ui-buyer-seller-design.md).
- `gateway` chỉ định tuyến, không kiểm tra JWT và không có logic nghiệp vụ. Nó không có route cho `/internal/**`, từ chối path mập mờ (`..`, `%2e`, `;`...), có timeout cho từng route và circuit breaker cho route inventory.
- Gọi nội bộ (`/internal/**`) dùng token service lấy bằng client credentials (`marketplace-monolith`, `marketplace-inventory`), chỉ vai trò `service` gọi được; token người dùng nhận 403. Mỗi bên gọi tự định nghĩa client và DTO của mình.
- Ba database nằm chung một container PostgreSQL, mỗi app một user riêng.

Lý do các quyết định: [ADR-002](docs/adr/0002-service-boundaries-and-sync-calls.md). Bên trong monolith, `order` gọi `cart` và `catalog` qua API `public` của module; ranh giới được kiểm tra bằng `ModularityTests`, test này cũng sinh sơ đồ PlantUML vào `monolith/target/spring-modulith-docs/`.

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
| PUT | `/api/inventory/{productId}` | chủ shop | 200 (lần đầu thì tạo dòng tồn kho) | 400, 403, 404 (sản phẩm không tồn tại), 409 (đang có người mua), 503 (catalog không phản hồi) |
| GET | `/api/cart` | người mua | 200 | |
| PUT | `/api/cart/items/{productId}` | người mua | 200 (đặt số lượng 1–99) | 400, 404 |
| DELETE | `/api/cart/items/{productId}` | người mua | 204 | |
| POST | `/api/checkout` | người mua | 200 (trạng thái từng đơn) | 422 (giỏ rỗng, sản phẩm đã xoá) |
| GET | `/api/orders?page&size` | người mua | 200 | |
| GET | `/api/orders/{id}` | người mua | 200 | 404 (kể cả đơn của người khác) |
| GET | `/api/seller/shops/{shopId}/orders?status&page&size` | chủ shop | 200 | 400 |
| POST | `/api/orders/{id}/confirm` | chủ shop | 200 | 404, 409 (đơn chưa `PAID`) |

- Thiếu hoặc sai token: 401. Sai vai trò hoặc không phải chủ shop: 403.
- Sản phẩm mới chưa có tồn kho: `GET /api/inventory/{productId}` trả 404 cho đến lần đầu người bán đặt số lượng, và khi checkout thì coi như còn 0.
- Phân trang: mặc định `size=20`, tối đa 100 phần tử mỗi trang. Shop và sản phẩm mặc định `sort=createdAt,desc`; đơn hàng luôn mới nhất trước.
- Lỗi trả về dạng `application/problem+json` (RFC 9457); lỗi validation có thêm danh sách `errors` theo từng field.

### Checkout

Một lần checkout tạo **một đơn cho mỗi shop**, chung `checkoutId`. Với mỗi đơn, monolith gọi inventory-service giữ hàng → payment-service thu tiền → inventory-service chốt hoặc trả hàng; mỗi lần đổi trạng thái đơn là một transaction ngắn, không có transaction chung giữa các service. Đơn của shop này hỏng không ảnh hưởng đơn của shop khác; hàng của đơn bị huỷ vẫn ở lại giỏ.

`PENDING → RESERVED → PAID → SELLER_CONFIRMED`, hoặc `CANCELLED` với lý do `OUT_OF_STOCK`, `PAYMENT_DECLINED`, `CONTENTION`, `INVENTORY_UNAVAILABLE` (inventory lỗi, quá 2 s hoặc breaker đang mở), `PAYMENT_UNAVAILABLE` (tương tự với payment).

Checkout vẫn trả `200` khi một service bên trong không phản hồi: đơn bị huỷ với lý do tương ứng, và trả về ngay khi breaker đang mở. Trạng thái các breaker: `http://localhost:8090/actuator/circuitbreakers`.

Cổng thanh toán giả lập từ chối số tiền lớn hơn `10000.00` — đặt giá sản phẩm cao hơn mức này để xem hàng được trả lại kho.

Request mẫu (cú pháp VS Code REST Client): [http/catalog.http](http/catalog.http), [http/checkout.http](http/checkout.http).

## Chế độ chaos

Ở chế độ chaos, monolith và gateway gọi inventory và payment qua [Toxiproxy](https://github.com/Shopify/toxiproxy) (proxy `inventory` ở cổng 18082, `payment` ở 18083, cấu hình trong [toxiproxy/toxiproxy.json](toxiproxy/toxiproxy.json)), nên có thể làm chậm hoặc cắt từng service. Bật bằng một lệnh, sau khi stack đã build:

```bash
INVENTORY_URL=http://toxiproxy:18082 PAYMENT_URL=http://toxiproxy:18083 GATEWAY_INVENTORY_URL=http://toxiproxy:18082 docker compose --profile chaos up -d
```

Về chế độ thường: `docker compose up -d` (container Toxiproxy vẫn chạy nhưng không ai gọi qua nó); dừng hẳn: `docker compose --profile chaos down`. Thêm độ trễ bằng tay qua API của Toxiproxy ở `http://localhost:8474`, ví dụ:

```bash
curl -X POST localhost:8474/proxies/inventory/toxics -H 'Content-Type: application/json' \
  -d '{"name":"slow","type":"latency","stream":"downstream","attributes":{"latency":5000}}'
curl -X DELETE localhost:8474/proxies/inventory/toxics/slow
```

Hai script tự bật chế độ chaos:

- `bash scripts/demo-payment-timeout.sh` — **M1**: payment thu tiền nhưng trả lời sau timeout 2 s. In ra đơn `CANCELLED / PAYMENT_UNAVAILABLE` cạnh bản ghi thanh toán `SUCCEEDED`: khách mất tiền mà không có hàng. Giai đoạn 3 cố ý chưa vá; Saga ở giai đoạn 4 sẽ giải.
- `RATE=80 PRE_VUS=200 MAX_VUS=2000 bash scripts/k5-slow-inventory.sh <mức>` — **K5**: tải trộn qua gateway trong 180 s, inventory chậm 5 s ở giây 60–120. Mức `1`–`4` lần lượt là: thread thường không timeout; thêm timeout 2 s; thêm breaker, bulkhead, retry; chuyển sang virtual threads. Có thêm `virtual-no-resilience` và `virtual-no-timeout`. In bảng p95 và tỉ lệ lỗi theo loại request và theo pha, lưu vào `scripts/k6/results/`. Kết quả và phân tích: [journal giai đoạn 3](docs/journal/phase-3-service-split.md).

## Chạy plan trên GitHub Actions

Workflow `Execute plan` chạy một plan của superpowers không cần người trông, rồi mở pull request khi plan dừng.

**Thiết lập một lần** (Settings → Secrets and variables → Actions):
- Một trong hai: `CLAUDE_CODE_OAUTH_TOKEN` (dùng gói đăng ký, một vòng có thể bị ngắt khi chạm hạn mức) hoặc `ANTHROPIC_API_KEY` (trả theo token).
- `PLAN_RUNNER_TOKEN`: PAT fine-grained cho riêng repo này, quyền Contents, Pull requests và Workflows ở mức read/write (Workflows là bắt buộc để push được commit sửa `.github/workflows/`, như `ci.yml`).
- Tuỳ chọn: `CONTEXT7_API_KEY`.

**Chạy:**

```bash
gh workflow run execute-plan.yml -f plan=docs/superpowers/plans/<file>.md -f branch=<branch>
```

Các input tuỳ chọn: `base` (mặc định `main`), `max_iterations` (1–4, mặc định 4), `stop_after_minutes` (mặc định 270). Mỗi vòng tối đa khoảng 5,5 giờ; hết một vòng mà plan chưa xong thì workflow chạy vòng kế tiếp.

| Trạng thái | Ý nghĩa |
| --- | --- |
| `done` | Xong mọi task; PR sẵn sàng review |
| `continue` | Vòng này xong ít nhất một task, còn task nữa; chạy vòng kế tiếp |
| `stopped:blocked` | Claude báo bị chặn; PR nháp ghi lý do |
| `stopped:no-progress` | Vòng này không xong thêm task nào; PR nháp |
| `stopped:cap` | Hết `max_iterations` mà plan chưa xong; PR nháp |
| `stopped:error` | Bước chuẩn bị hoặc bước push hỏng; PR nháp nếu tạo được |

**Làm tiếp:** chạy lại workflow với cùng `branch`; tiến độ nằm trong ledger `.superpowers/ledger/<plan>/` trên branch.

**Chuyển giữa máy và CI:** trước khi đẩy lên CI, chạy `scripts/sdd-ledger.sh export <plan>` rồi commit và push; khi kéo về máy, chạy `scripts/sdd-ledger.sh import <plan>` (xem mục 5.10 của [spec](docs/superpowers/specs/2026-12-10-thuc-thi-plan-tren-github-actions-design.md)).

**Chi phí:** repo private nên phút Actions bị tính phí; một plan cỡ giai đoạn 4a tốn khoảng 5,5 giờ.

## Tiến hoá

- **Giai đoạn 1:** một app Spring Boot, một database, module Catalog chia package theo bounded context để giai đoạn 2 kiểm tra ranh giới module mà không phải dời file.
- **Giai đoạn 2:** modular monolith hoàn chỉnh với checkout end-to-end ([ADR-001](docs/adr/0001-start-with-modular-monolith.md), [journal](docs/journal/phase-2-modular-monolith.md)). Baseline checkout với 20 người mua đồng thời, mọi thứ trên một máy: p50 15,6 ms, p95 27,6 ms, p99 128,5 ms, ≈ 645 checkout/giây, 0,06% đơn bị huỷ vì tranh chấp.
- **Giai đoạn 3:** tách Inventory và Payment thành service riêng, mỗi service một database; gateway là cửa vào duy nhất; gọi nội bộ bằng token service; Resilience4j ở bên gọi ([ADR-002](docs/adr/0002-service-boundaries-and-sync-calls.md), [journal](docs/journal/phase-3-service-split.md)). K5: khi inventory chậm 5 s, xem sản phẩm từ p95 8,5 s (không timeout, không breaker) về 7 ms (có breaker). Checkout qua gateway: p50 66,7 ms, p95 120,8 ms, ≈ 204 checkout/giây, chậm khoảng 4 lần so với monolith. Mất nhất quán khi payment trả lời quá hạn (M1) tái hiện được, chờ Saga ở giai đoạn 4.
