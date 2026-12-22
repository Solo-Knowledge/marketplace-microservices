# Marketplace microservices

[![CI](https://github.com/Solo-Knowledge/marketplace-microservices/actions/workflows/ci.yml/badge.svg)](https://github.com/Solo-Knowledge/marketplace-microservices/actions/workflows/ci.yml)

Dự án portfolio về thiết kế hệ phân tán bằng Java: một sàn thương mại điện tử nhiều người bán, bắt đầu từ modular monolith rồi tách dần thành microservice, mỗi bước xuất phát từ một vấn đề cụ thể. Xem [thiết kế và lộ trình](docs/superpowers/specs/2026-12-08-marketplace-microservices-design.md).

Mới vào repo: đọc [hướng dẫn](docs/guides/README.md) (kiến trúc, phát triển, gỡ lỗi).

**Trạng thái:** Giai đoạn 5/8 hoàn thành. Giai đoạn 8 (🟨, mốc 8a đã xây xong): cả hệ thống chạy được trên k3d bằng hai chart Helm, kèm dashboard "Hệ thống"; xem [Chạy trên Kubernetes (k3d)](#chạy-trên-kubernetes-k3d). Mốc 8b-1 đã làm công cụ benchmark (một lệnh, hai kịch bản, report và dashboard "Benchmark"), nhưng chưa có số đo nào; số đo đến từ 8b-2 ([Benchmark](#benchmark)). Giai đoạn 7 (🟨, mốc 7a và 7b đã xây xong; chờ người kiểm tra trên trình duyệt, gồm "Mua ngay"): 7b thêm dòng thời gian của đơn, tìm kiếm đơn và trang tổng quan cho người bán, chỉ trên PostgreSQL ([ADR-009](docs/adr/0009-postgresql-for-the-order-read-model.md)). Mốc 7a: mọi truy vấn đơn do `order-query-service` trả lời từ read model dựng chỉ bằng `order-events`, nên Order chết vẫn xem được đơn; đơn vừa đặt có thể chưa xem được trong chốc lát và web hiện trang chờ ([journal giai đoạn 7](docs/journal/phase-7-cqrs-read-model.md)). Giai đoạn 6 (quan sát và chịu lỗi) đã xây xong, chờ đo lại trên máy local: một trace cho cả hành trình của một đơn ([ADR-008](docs/adr/0008-traces-across-database-waits.md)), hai dashboard Grafana, breaker cho route Catalog và Cart; xem [Quan sát hệ thống](#quan-sát-hệ-thống). Giai đoạn 5 (5a, 5b, 5c): 5c — Catalog thành `catalog-service` với database riêng, monolith không còn; 5b — flash sale: Redis chặn người thua ngay từ cổng, PostgreSQL vẫn là nguồn sự thật, bốn chiến lược giành suất để so sánh ([ADR-006](docs/adr/0006-redis-as-the-flash-sale-gate.md)), rate limit ở gateway; 5a — Redis và `cart-service` (giỏ có số phiên bản), checkout không tạo đơn trùng dù gửi lại, mở hai tab hay bấm lại ([ADR-007](docs/adr/0007-what-counts-as-a-duplicate-checkout.md)). Giai đoạn 4: checkout chạy bằng Saga qua Kafka: Order là service riêng, tạo đơn rồi trả lời ngay; giữ hàng và thanh toán chạy bất đồng bộ qua Transactional Outbox tự viết và consumer idempotent; người mua bấm thanh toán trước hạn chót. M2–M4 của giai đoạn 3 không còn xảy ra. Mốc 4b thêm ví điện tử giả lập ngoài sàn (`wallet-provider`): mỗi lần thử thanh toán trừ tiền đúng một lần, kể cả khi ví trả lời chậm hay chết giữa chừng. Mốc 4c thêm `shipping-service` (giả lập hãng vận chuyển: đơn được người bán xác nhận thì tự sang `SHIPPING` rồi `DELIVERED`) và `notification-service` (gửi email tiếng Việt tới Mailpit ở mỗi bước của đơn). Việc nào dùng orchestration, việc nào dùng choreography: [ADR-005](docs/adr/0005-orchestration-and-choreography.md).

Java 25 · Spring Boot 4.1 · Micrometer + OpenTelemetry (OTLP) · Grafana LGTM · Spring for Apache Kafka 4.1 · Kafka 4.4 (KRaft) · Spring Cloud Gateway 5.0 · Resilience4j 2.4 · Keycloak 26.8 · PostgreSQL 18 · Flyway · Testcontainers · WireMock · Docker Compose · Toxiproxy · k6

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
| 8089 | catalog-service | shop và sản phẩm; chỉ để debug |
| 8088 | cart-service | giỏ hàng (lưu trong Redis, có số phiên bản); chỉ để debug |
| 8084 | order-service | checkout, lệnh trên đơn (thanh toán, huỷ, xác nhận), điều phối Saga; chỉ để debug |
| 8090 | order-query-service | xem đơn (người mua và người bán), read model dựng từ `order-events`; chỉ để debug |
| 8082 | inventory-service | tồn kho, giữ hàng; chỉ để debug |
| 8085 | wallet-provider | ví điện tử giả lập bên ngoài sàn (số dư, trừ tiền, nạp tiền); chỉ để debug và cho script |
| 8083 | payment-service | lần thử thanh toán, gọi wallet-provider; chỉ có `/actuator/health` |
| 8086 | shipping-service | giả lập hãng vận chuyển, không có API nghiệp vụ; chỉ để debug và `/actuator/health` |
| 8087 | notification-service | gửi email qua Mailpit; chỉ để debug và `/actuator/health` |
| 8025 | Mailpit | giao diện và API xem mọi email demo đã gửi (`http://localhost:8025`); SMTP ở cổng 1025 chỉ trong mạng Compose |
| 6379 | Redis | giỏ hàng của cart-service; ACL trong `redis/users.acl`; mở ra host chỉ để debug (`redis-cli --user cart --pass cart-dev-secret`) |
| 9092, 9094 | Kafka | 9092 chỉ trong mạng Compose (`kafka:9092`, các container dùng); 9094 mở ra máy host (`localhost:9094`) cho app chạy từ IDE và test |
| 8180 | Keycloak | đăng nhập |
| 5432 | PostgreSQL | một container, tám database: `catalog`, `inventory`, `payment`, `orders`, `wallet`, `shipping`, `notification`, `order_query` |
| 8474 | Toxiproxy | chỉ ở [chế độ chaos](#chế-độ-chaos); đổi bằng `TOXIPROXY_API_PORT` nếu cổng đã bị chiếm |
| 3000 | Grafana | chỉ ở profile `observability` ([Quan sát hệ thống](#quan-sát-hệ-thống)); không cần đăng nhập, chỉ dùng cục bộ |
| 3200 | Tempo | chỉ ở profile `observability`; API đọc trace (`trace-order.sh` dùng) |
| 9090 | Prometheus | chỉ ở profile `observability`; API truy vấn metrics (`check-dashboards.sh` dùng) |
| 4318 | OTLP (HTTP) | chỉ ở profile `observability`; nơi các app gửi trace và metrics, mở ra host cho app chạy từ IDE |

Các cổng này phải đang trống. Dừng: `docker compose down` (thêm `-v` để xoá cả dữ liệu).

> **Nâng cấp lên 7a: không cần `down -v`, dữ liệu cũ giữ nguyên.** Database `order_query` chỉ được tự tạo khi volume PostgreSQL còn mới, nên trên volume cũ hãy tạo nó bằng tay một lần rồi lên stack (đã đặt `ORDER_QUERY_DB_PASSWORD` trong `.env` thì dùng mật khẩu đó thay cho `'order_query'`):
>
> ```bash
> docker compose exec -T postgres psql -U postgres \
>   -c "CREATE USER order_query WITH PASSWORD 'order_query'" -c "CREATE DATABASE order_query OWNER order_query"
> docker compose up -d --build
> ```
>
> `order-query-service` đọc `order-events` (giữ vĩnh viễn) từ đầu, nên các đơn cũ tự hiện lại trong danh sách; đã thử trên runner GitHub Actions: 13 đơn của database `orders` đều có trong read model.

> **Nâng cấp từ 5c lên giai đoạn 6: không cần `down -v`.** Các cột mới (`orders.trace_context`, `payment_attempts.trace_context`, `shipments.trace_context`) và index đến bằng migration Flyway; `docker compose up -d --build` là đủ. Đơn tạo trước khi nâng cấp không có trace, việc của chúng vẫn chạy bình thường.

> **Nâng cấp từ 5b lên 5c: chạy `docker compose down -v --remove-orphans` một lần.** Ba lý do: database `catalog` chỉ được tạo khi volume PostgreSQL còn mới; user quản trị PostgreSQL đổi từ `marketplace` thành `postgres`; container `monolith` cũ không còn trong `compose.yaml` nên thiếu `--remove-orphans` thì nó vẫn chạy và giữ cổng 8090. Shop và sản phẩm cũ không được chuyển sang; tạo lại bằng `seed-demo.sh`.

> **Nâng cấp từ 5a lên 5b: chạy `docker compose down -v` một lần.** File ACL của Redis (`redis/users.acl`) có thêm user `inventory` và `gateway`; Redis chỉ đọc file này khi khởi động và volume `redisdata` giữ dữ liệu cũ. Không có dữ liệu cũ nào được chuyển sang.

> **Nâng cấp từ 4c lên 5a: chạy `docker compose down -v` một lần.** Redis có user mới (`cart`, trong `redis/users.acl`) và Keycloak cần client `marketplace-cart`, chỉ được nạp khi realm được import lần đầu. Giỏ hàng cũ trong database của monolith không được chuyển sang Redis.

> **Nâng cấp từ mốc 4a hoặc 4b lên 4c: chạy `docker compose down -v` một lần.** Hai lý do: database `shipping` và `notification` chỉ được tạo khi volume PostgreSQL còn mới (từ 4a lên cũng cần cho database `wallet` của 4b); và client Keycloak `marketplace-notification` (kèm scope `kc-admin-api`) chỉ được nạp khi realm được import lần đầu. Keycloak giữ dữ liệu ngay trong container của nó (không có volume), và `docker compose up -d` không tạo lại container đó vì cấu hình không đổi, nên realm cũ thiếu client này và Notification sẽ nhận `401` từ Admin API. Chỉ cần nạp lại realm thì `docker compose up -d --force-recreate keycloak` là đủ.

**Demo nhanh giao hàng.** Mặc định vận đơn được tạo sau 30 s kể từ lúc người bán xác nhận, rồi 60 s nữa thì `DELIVERED`. Đặt ngắn hơn khi lên stack, ví dụ (CI dùng đúng cách này):

```bash
SHIPPING_DISPATCH_DELAY=2s SHIPPING_DELIVERY_DELAY=2s docker compose up -d --build
```

> **Nâng cấp từ giai đoạn 3: chạy `docker compose down -v` trước.** Database `orders` chỉ được tạo khi volume PostgreSQL còn mới, và đơn hàng, thanh toán cũ không được chuyển sang (bảng `orders` của monolith bị xoá, `payments` được thay bằng `payment_attempts`). Dữ liệu demo tạo lại bằng `seed-demo.sh`.

## Tài khoản demo

Chỉ dùng cho demo cục bộ. **Mật khẩu trùng tên đăng nhập.**

| Người dùng | Mật khẩu | Vai trò | Trên giao diện web |
|---|---|---|---|
| `seller1`, `seller2` | `seller1`, `seller2` | người bán (`seller`) | shop, sản phẩm, tồn kho, xác nhận đơn |
| `buyer1`, `buyer2` | `buyer1`, `buyer2` | người mua (`buyer`) | xem hàng, giỏ, thanh toán, lịch sử đơn |
| `buyer01` … `buyer20` | như tên | người mua dùng cho load test | |

Sau `seed-demo.sh`, `seller1` sở hữu shop "Nhà Trà", `seller2` sở hữu "Góc Sách". `seed-demo.sh` nạp 1000.00 vào ví của `buyer1` và `buyer2`. Sản phẩm "Bộ sách sưu tầm bìa da" giá 12000.00, cao hơn số dư: trả đơn đó thì thất bại, đơn quay về "Chờ thanh toán" kèm dòng "Lần thanh toán trước không thành công: ví không đủ tiền". Chạy `scripts/top-up.sh buyer1 12000` rồi bấm "Thanh toán" lại thì thành công; hoặc người mua huỷ đơn để trả hàng về kho. Đăng xuất trên giao diện là đăng xuất cả ở Keycloak, nên có thể đổi tài khoản mà không cần xoá cookie.

Lấy token:

```bash
curl -s http://localhost:8180/realms/marketplace/protocol/openid-connect/token \
  -d grant_type=password -d client_id=marketplace-cli -d username=buyer1 -d password=buyer1 | jq -r .access_token
```

Client `marketplace-cli` bật *Direct Access Grants* (đổi mật khẩu lấy token trực tiếp) để demo bằng dòng lệnh; không dùng cách này cho ứng dụng thật. Giao diện web dùng client riêng `marketplace-web`: Authorization Code + PKCE, public client nên không có secret trong repo. Cấu hình realm: [keycloak/marketplace-realm.json](keycloak/marketplace-realm.json).

## Phát triển

Cần JDK 25 và Docker (test dùng PostgreSQL, Kafka và Redis thật qua Testcontainers, không cần Keycloak). Maven không cần cài, đã có Maven Wrapper.

```bash
docker compose up -d postgres keycloak kafka redis # database, Keycloak, Kafka (localhost:9094) và Redis
./mvnw install -DskipTests                         # một lần: các app dùng module common
./mvnw -pl catalog-service spring-boot:run         # catalog (8089)
./mvnw -pl cart-service spring-boot:run            # cart (8088)
./mvnw -pl order-service spring-boot:run           # order (8084), mỗi app một terminal
./mvnw -pl order-query-service spring-boot:run     # xem đơn (8090)
./mvnw -pl inventory-service spring-boot:run       # inventory (8082)
./mvnw -pl payment-service spring-boot:run         # payment (8083)
./mvnw -pl gateway spring-boot:run                 # gateway (8080)
./mvnw -pl web spring-boot:run                     # giao diện web (8081)
./mvnw verify                                      # build và test mọi module
```

Mặc định các app tìm nhau ở `localhost` với các cổng trên, nên không cần đặt biến môi trường. Test không cần Keycloak hay app khác: service bên kia được thay bằng WireMock, `web` dùng `MockRestServiceServer`.

Nếu đã đặt mật khẩu trong `.env`, hãy `export CATALOG_DB_PASSWORD=...` (và `INVENTORY_DB_PASSWORD`, `PAYMENT_DB_PASSWORD`, `ORDERS_DB_PASSWORD`, `ORDER_QUERY_DB_PASSWORD`) trước khi chạy app bằng Maven (Maven không đọc `.env`).

## Module

Repo có mười một app Spring Boot và một thư viện dùng chung (`common`: lỗi dạng ProblemDetail, chuyển vai trò Keycloak, Transactional Outbox và consumer idempotent; không chứa DTO hay message nghiệp vụ).

```mermaid
graph LR
    browser[Trình duyệt] -- cookie phiên --> web
    browser -. đăng nhập / đăng xuất .-> keycloak[Keycloak]
    web -- "token người dùng" --> gateway
    gateway -- "POST /api/checkout, /api/orders/*/…" --> order[order-service]
    gateway -- "GET /api/orders/**,<br/>/api/seller/shops/*/orders" --> orderquery[order-query-service]
    gateway -- "/api/inventory/**" --> inventory[inventory-service]
    gateway -- "/api/cart/**" --> cart[cart-service]
    gateway -- "/api/products/**, /api/shops/**,<br/>/api/seller/shops" --> catalog[catalog-service]
    order -- "token service: tra sản phẩm<br/>(chỉ lúc checkout)" --> catalog
    order -- "token service: đọc giỏ và phiên bản<br/>(chỉ lúc checkout)" --> cart
    cart -- "token service: tên, giá, shop" --> catalog
    cart --- redis[(Redis)]
    inventory -- "token service: chủ sản phẩm" --> catalog
    order == "inventory-commands, payment-commands,<br/>order-events" ==> kafka{{Kafka}}
    kafka == "inventory-events, payment-events,<br/>shipping-events" ==> order
    kafka == "inventory-commands" ==> inventory
    inventory == "inventory-events" ==> kafka
    kafka == "payment-commands" ==> payment[payment-service]
    payment == "payment-events" ==> kafka
    kafka == "order-events (OrderPlaced: xoá giỏ)" ==> cart
    kafka == "order-events (OrderSellerConfirmed)" ==> shipping[shipping-service]
    shipping == "shipping-events" ==> kafka
    kafka == "order-events" ==> notification[notification-service]
    kafka == "order-events (mọi loại)" ==> orderquery
    notification -. "tra email người nhận<br/>(Admin API, token service)" .-> keycloak
    notification -- SMTP --> mailpit[Mailpit]
    order --- db0[(orders)]
    catalog --- db1[(catalog)]
    inventory --- db2[(inventory)]
    payment --- db3[(payment)]
    shipping --- db4[(shipping)]
    notification --- db5[(notification)]
    orderquery --- db6[(order_query)]
```

Mũi tên đậm là message qua Kafka, mũi tên thường là REST.

- `web` là một BFF (Thymeleaf + HTMX): đăng nhập Keycloak phía server, giữ token trong phiên, gọi API qua gateway bằng token của chính người dùng. Thiết kế: [web UI cho người mua và người bán](docs/superpowers/specs/2026-12-08-web-ui-buyer-seller-design.md).
- `gateway` chỉ định tuyến, không kiểm tra JWT và không có logic nghiệp vụ. Mỗi route liệt kê đúng các đường dẫn của service, nên đường dẫn khác, kể cả `/internal/**`, trả `404`; nó từ chối path mập mờ (`..`, `%2e`, `;`...), có timeout cho từng route và circuit breaker cho năm route: Order, Order Query, inventory, Catalog và Cart. Route Order chỉ nhận `POST`, route Order Query chỉ nhận `GET` (timeout 2 s, `GATEWAY_ORDER_QUERY_TIMEOUT`); hai route có breaker riêng nên phần đọc hỏng không chặn checkout và thanh toán. Order Query không gọi ai, nên mọi `5xx` của nó đều tính vào breaker; không phản hồi hay breaker mở thì `503` ProblemDetail. Catalog hay Cart không phản hồi (hết timeout, không kết nối được, hay breaker đang mở) thì trả `503` ProblemDetail (trước giai đoạn 6 là `502` hoặc `504`). Breaker của Cart không tính `503` là lỗi, vì cart-service trả `503` khi chính Catalog chết; mở breaker vì lý do đó sẽ chặn cả việc xem giỏ.
- `cart-service` giữ giỏ trong Redis. Mỗi thay đổi (Lua script) tăng số phiên bản giỏ và ghi phiên bản đó lên dòng vừa đổi; nghe `OrderPlaced` để xoá những dòng không đổi kể từ lúc checkout. Catalog chết thì người mua vẫn xem được các dòng và số lượng (không có tên, giá); thêm sản phẩm thì `503`.
- `order-service` chỉ gọi cart-service và catalog-service lúc checkout; mọi trao đổi với inventory và payment đi qua Kafka. Catalog chết thì đơn đã tạo vẫn thanh toán và xác nhận được, cả qua API lẫn trên web (đơn mang sẵn tên shop; trang đơn của người bán chỉ thiếu thông tin shop từ catalog); Order chết thì vẫn xem sản phẩm, sửa giỏ (giỏ nằm ở cart-service) và xem đơn (Order Query).
- Gọi nội bộ (`/internal/**`) dùng token service lấy bằng client credentials (`marketplace-order`, `marketplace-inventory`), chỉ vai trò `service` gọi được; token người dùng nhận 403. Mỗi bên gọi tự định nghĩa client và DTO của mình; mỗi bên nhận message tự định nghĩa record chỉ gồm field nó đọc.
- `order-query-service` dựng read model (đơn, dòng hàng, dòng thời gian) chỉ từ `order-events` và trả lời mọi truy vấn đơn; nó không gọi Order và không quyết định nghiệp vụ nào. Order chết thì vẫn xem được đơn. Đơn vừa đặt có thể chưa có trong read model trong chốc lát (đo trên runner GitHub Actions, 4 CPU, 15 GB, lúc không tải: p95 230 ms, max 275 ms trên 50 checkout, `bash scripts/measure-read-lag.sh`; cần đo lại trên máy local; Kafka chết thì đơn mới chưa xem được cho tới khi Kafka chạy lại): link sau "Mua ngay" và checkout mang tham số `placed`, trang đơn hiện "Đang ghi nhận đơn…" và tự tải lại mỗi giây, tối đa 10 lần.
- Các database (`catalog`, `inventory`, `payment`, `orders`, `wallet`, `shipping`, `notification`, `order_query`) nằm chung một container PostgreSQL, mỗi app một user riêng.

Lý do các quyết định: [ADR-002](docs/adr/0002-service-boundaries-and-sync-calls.md) (ranh giới service, gọi đồng bộ), [ADR-003](docs/adr/0003-transactional-outbox.md) (outbox tự viết), [ADR-004](docs/adr/0004-split-order-in-phase-4.md) (tách Order), [ADR-005](docs/adr/0005-orchestration-and-choreography.md) (orchestration và choreography), [ADR-008](docs/adr/0008-traces-across-database-waits.md) (trace qua những chỗ chờ trong database).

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
| POST | `/api/checkout` | người mua | 200 (các đơn ở `PENDING`; header tuỳ chọn `Idempotency-Key`; checkout trùng nhận lại bộ đơn cũ, kèm `Idempotent-Replayed: true`) | 400 (`Idempotency-Key` sai định dạng), 422 (giỏ rỗng, sản phẩm đã xoá), 503 (cart-service hay catalog-service không phản hồi; không tạo đơn nào) |
| GET | `/api/orders?page&size` | người mua | 200 (Order Query; đơn vừa đặt có thể chưa có trong chốc lát) | |
| GET | `/api/orders/{id}` | người mua | 200 (Order Query; có `timeline[{type, status, cancelReason, paymentFailure, trackingCode, at}]`, dòng thời gian của đơn) | 404 (kể cả đơn của người khác; đơn vừa đặt có thể `404` trong chốc lát) |
| POST | `/api/orders/{id}/pay` | người mua, chủ đơn | 202 (`PAYING`; đang `PAYING` thì không tạo lần thử mới) | 404, 409 (quá hạn hoặc không ở `RESERVED`) |
| POST | `/api/orders/{id}/cancel` | người mua, chủ đơn | 200 (`CANCELLED(BUYER_CANCELLED)`; huỷ lần nữa vẫn 200) | 404, 409 (không ở `RESERVED`) |
| GET | `/api/seller/shops/{shopId}/orders?status&q&from&to&minTotal&maxTotal&page&size` | người bán | 200 (Order Query; trang rỗng nếu không phải chủ shop). `q`: tối đa 100 ký tự, bỏ dấu, đơn khớp khi tên sản phẩm chứa mọi từ; `from`, `to`: ngày đặt `yyyy-MM-dd`, tính cả hai đầu, giờ `Asia/Ho_Chi_Minh`; `minTotal`, `maxTotal`: khoảng tiền | 400 (ngày hỏng, `from` sau `to`, số âm, `minTotal` lớn hơn `maxTotal`, `q` quá dài, trạng thái lạ) |
| GET | `/api/seller/shops/{shopId}/orders/summary?from&to` | người bán | 200 (Order Query): `statusCounts` (mọi đơn của shop theo trạng thái hiện tại), `revenue` (theo ngày **trả tiền**, đủ mọi ngày), `topProducts` (năm sản phẩm bán nhiều nhất); mặc định 30 ngày, tối đa 366; shop của người khác cho toàn số 0 | 400 |
| POST | `/api/orders/{id}/confirm` | chủ shop | 200 | 404 (kể cả đơn của shop khác), 409 (đơn chưa `PAID`) |

- Trang web tổng quan: `/seller/shops/{id}/overview` (cần đăng nhập người bán).
- Thiếu hoặc sai token: 401. Sai vai trò hoặc không phải chủ shop: 403.
- Sản phẩm mới chưa có tồn kho: `GET /api/inventory/{productId}` trả 404 cho đến lần đầu người bán đặt số lượng, và khi checkout thì coi như còn 0.
- Phân trang: mặc định `size=20`, tối đa 100 phần tử mỗi trang. Shop và sản phẩm mặc định `sort=createdAt,desc`; đơn hàng luôn mới nhất trước.
- Lỗi trả về dạng `application/problem+json` (RFC 9457); lỗi validation có thêm danh sách `errors` theo từng field.

### Checkout và Saga

Một lần checkout tạo **một đơn cho mỗi shop**, chung `checkoutId`, trong **một** transaction của order-service, cùng các message `ReserveStock` và `OrderPlaced` ghi vào outbox, rồi trả `200` với các đơn ở `PENDING`. Giữ hàng và thanh toán chạy sau, qua Kafka; người mua theo dõi trạng thái trên trang đơn. Mỗi đơn đi Saga riêng (orchestration trong Order); việc xoá giỏ ở cart-service nghe `OrderPlaced` (choreography).

```mermaid
sequenceDiagram
    actor B as Người mua
    participant O as order-service
    participant K as Kafka
    participant I as inventory-service
    participant P as payment-service
    participant C as cart-service
    participant M as catalog-service
    participant S as shipping-service
    participant N as notification-service
    B->>O: POST /api/checkout
    O->>C: đọc giỏ và phiên bản (REST)
    O->>M: tra sản phẩm (REST)
    O->>O: tạo đơn PENDING + outbox (ReserveStock, OrderPlaced), một transaction
    O-->>B: 200, đơn PENDING
    O->>K: ReserveStock (outbox, ~200 ms)
    K->>I: ReserveStock
    I->>K: StockReserved (hoặc StockReservationFailed → CANCELLED OUT_OF_STOCK)
    O->>K: OrderPlaced
    K->>C: OrderPlaced → xoá các dòng đã đặt khỏi giỏ
    K->>O: StockReserved → RESERVED, hạn chót = now + 15 phút
    B->>O: POST /api/orders/{id}/pay
    O-->>B: 202, PAYING
    O->>K: ChargePayment
    K->>P: ChargePayment → ghi lần thử, job gọi ví
    P->>K: PaymentSucceeded (hoặc PaymentFailed → RESERVED, thử lại trước hạn)
    K->>O: PaymentSucceeded → PAID
    O->>K: CommitStock
    K->>I: CommitStock → chốt hàng
    B->>O: POST /api/orders/{id}/confirm (người bán)
    O->>K: OrderSellerConfirmed (order-events)
    K->>S: OrderSellerConfirmed → tạo vận đơn
    S->>K: ShipmentDispatched (shipping-events) sau SHIPPING_DISPATCH_DELAY
    K->>O: ShipmentDispatched → SHIPPING
    S->>K: ShipmentDelivered (mang trackingCode) sau SHIPPING_DELIVERY_DELAY
    K->>O: ShipmentDelivered → DELIVERED
    K->>N: mọi event của order-events → email (Mailpit)
    Note over O,I: Quá hạn hoặc người mua huỷ khi RESERVED: CANCELLED + ReleaseStock. Đơn PAYING không bao giờ bị huỷ.
```

`PENDING → RESERVED ⇄ PAYING → PAID → SELLER_CONFIRMED → SHIPPING → DELIVERED` (hai bước cuối do `shipping-events`), hoặc `CANCELLED` với lý do `OUT_OF_STOCK`, `PAYMENT_EXPIRED` (quá hạn thanh toán, mặc định 15 phút, đổi bằng `ORDER_PAYMENT_DEADLINE`) hay `BUYER_CANCELLED`. Mỗi lần đổi trạng thái phát một event mang toàn bộ trạng thái đơn lên topic `order-events`.

- **Không mất lệnh:** mọi message được ghi vào bảng `outbox` cùng transaction với thay đổi dữ liệu; một job gửi lên Kafka mỗi 200 ms (đổi bằng `OUTBOX_POLL_INTERVAL`) và chỉ đánh dấu đã gửi khi Kafka xác nhận. Kafka chết thì checkout vẫn `200`, message dồn lại và đi tiếp khi Kafka sống lại.
- **Không xử lý hai lần:** mọi consumer ghi `message-id` vào `processed_messages` trong cùng transaction với thay đổi; message trùng bị bỏ qua.
- **Message hỏng** vào `<topic>-dlt` ngay; lỗi tạm thời của hạ tầng (database chết) được thử lại không giới hạn; lỗi khác thử 3 lần rồi vào `<topic>-dlt`. Cách xem ở [Kịch bản lỗi](#kịch-bản-lỗi).
- **Lưới an toàn của Inventory:** hàng giữ cho một đơn không được chốt hay trả trong 24 giờ thì tự trả về kho (đổi bằng `INVENTORY_RESERVATION_TTL`, ví dụ `2m` để demo).
- Giỏ được xoá sau khi cart-service nhận `OrderPlaced`, nên có một khoảng trễ nhỏ; checkout lại trong khoảng đó nhận lại bộ đơn cũ thay vì tạo đơn trùng (đã giải quyết ở 5a, xem [ADR-007](docs/adr/0007-what-counts-as-a-duplicate-checkout.md)).

**Flash sale và rate limit (5b).** Người bán tạo đợt sale (`POST /api/inventory/flash-sales`, hay form ở trang sản phẩm của shop); người mua bấm "Mua ngay" (`POST /api/flash-sales/{id}/orders`): người thua nhận `409 SOLD_OUT` ngay, người thắng nhận đơn `PENDING` giá sale, hạn thanh toán 5 phút (`ORDER_FLASH_SALE_PAYMENT_DEADLINE`); đơn quá hạn mở lại suất trong giờ sale. Request mẫu ở [http/flash-sale.http](http/flash-sale.http).

- **Chiến lược giành suất:** `FLASH_SALE_CLAIM_STRATEGY` = `redis` (mặc định), `pg-pessimistic`, `pg-optimistic` hay `pg-atomic`; áp dụng khi tạo lại inventory: `FLASH_SALE_CLAIM_STRATEGY=pg-atomic docker compose up -d inventory`. Thời hạn giữ suất chưa có đơn: `FLASH_SALE_CLAIM_LEASE` (mặc định `30s`); "Mua ngay" thất bại sau khi giành thì suất được trả ngay.
- **Rate limit ở gateway** cho `POST /api/checkout`, `POST /api/flash-sales/*/orders` và `POST /api/orders/*/pay`, chung một bucket mỗi người (theo `sub` của token): `GATEWAY_RATE_LIMIT_PER_SECOND` (mặc định `5`), `GATEWAY_RATE_LIMIT_BURST` (mặc định `10`), `GATEWAY_RATE_LIMIT_ENABLED` (mặc định `true`). Vượt thì `429` kèm `Retry-After`; Redis không trả lời thì cho qua.

Trạng thái các breaker: `http://localhost:8080/actuator/circuitbreakers` (gateway: `order`, `order-query`, `inventory`, `catalog`, `cart`), `http://localhost:8084/actuator/circuitbreakers` (Order gọi catalog-service, cart-service và inventory-service).

Request mẫu (cú pháp VS Code REST Client): [http/catalog.http](http/catalog.http), [http/checkout.http](http/checkout.http).

## Kịch bản lỗi

Các script chạy trên stack đang chạy (`docker compose up -d`), tự bật lại những gì chúng tắt. Kết quả và phân tích: [journal giai đoạn 4](docs/journal/phase-4-event-driven-saga.md). Mỗi script in một dòng `... OK` khi đạt và thoát khác 0 khi không đạt.

| # | Kịch bản | Script | Kết quả mong đợi |
|---|---|---|---|
| K1 | Thanh toán thất bại: ví từ chối vì thiếu tiền, đơn quay về `RESERVED`; nạp tiền rồi thanh toán lại thì thành công; một đơn không trả tiền thì quá hạn bị huỷ và hàng về kho | `bash scripts/k1-payment-retry.sh` | In `K1 OK` (đo được: `declined: balance 0.00, order 10.00`; `RESERVED` sang `CANCELLED` trong 30 s, tồn kho về 5) |
| K2 | Flash sale: 1.000 người mua cùng bấm "Mua ngay" vào 10 suất; khoảng 30% người thắng không thanh toán (đơn hết hạn sau 20 s, suất mở lại), một nhóm người thua bấm lại mỗi 2 s. Không bán vượt, đúng 10 đơn `PAID`, kho khớp, mỗi người tối đa một đơn, không ai nhận `429` | `bash scripts/k2-flash-sale.sh [redis\|pg-pessimistic\|pg-optimistic\|pg-atomic]` (k6 trong Docker, mất vài phút; `VIRTUAL_THREADS=true` chạy order và inventory bằng virtual threads; tạo 1.000 người mua trong Keycloak lần đầu; kết quả ở `scripts/k6/results/k2-flash-sale-*.json`); test của `inventory-service` | In `K2 OK` khi đạt và `K2 FAILED: …` (thoát khác 0) khi không; đo được: đúng 10 `PAID` và không bán vượt ở cả bốn chiến lược; mục tiêu độ trễ của `redis` chưa đạt, cả trên runner 2 vCPU lẫn máy 16 nhân ([ADR-006](docs/adr/0006-redis-as-the-flash-sale-gate.md), [journal](docs/journal/phase-5-concurrency-and-load.md)) |
| K3 | Thanh toán hai lần chỉ tạo một lần thử, ví trừ nhiều nhất một lần mỗi lần thử | Test `payTwice_startsOneAttempt`, `payTwiceConcurrently_startsOneAttempt_bothGet202`, `sameTxnConcurrently_debitsOnce` | `./mvnw -B verify` xanh |
| K3 | Checkout trùng (gửi lại, hai tab, bấm lại) không tạo đơn trùng: 15 người mua × 20 vòng, mỗi vòng 5 checkout cùng lúc (2 cùng `Idempotency-Key`, 3 không có header) | `bash scripts/k3-duplicate-checkout.sh` (k6 trong Docker; kết quả lần đo gần nhất ở `scripts/k6/results/k3-duplicate-checkout-phase-5c.json`) | In `K3 OK`: mỗi vòng đúng một `checkoutId`; đo được 300 vòng, 300 bộ đơn, 1.195 lần trả lại kết quả cũ ([journal](docs/journal/phase-5-concurrency-and-load.md)) |
| K4 | Payment hoặc ví chết giữa lúc thanh toán: (a) dừng payment-service; (b) cắt proxy `wallet` | `bash scripts/k4-payment-outage.sh` (tự bật [chế độ chaos](#chế-độ-chaos)) | In `K4 OK` (đo được: (a) `PAID` 17 s sau khi payment bật lại; (b) 3 lần thử, `PAID` 3 s sau khi ví về) |
| K4 | Kafka, Order, Catalog chết: đơn chờ rồi đi tiếp, đơn đã có vẫn thanh toán được; Order chết vẫn xem được đơn (Order Query) | `bash scripts/demo-outage-recovery.sh` | In `DEMO OK` và thời gian phục hồi |
| K5 | Inventory chậm 5 s: breaker và bulkhead giữ trang xem sản phẩm; checkout không còn chờ Inventory | `bash scripts/k5-slow-inventory.sh` (tự bật [chế độ chaos](#chế-độ-chaos)) | Số liệu theo thang 4 mức; mức 3: checkout p95 11 ms trong pha chậm |
| K6 | Message trùng và sai thứ tự: chạy đơn tới cuối luồng (`DELIVERED` và `CANCELLED`), chụp trạng thái (đơn, tồn kho, lần thử thanh toán, số dư, vận đơn, số email), đưa offset của mọi consumer group (order, inventory, payment, cart, shipping, notification, order-query) về đầu, cho đọc lại toàn bộ | `bash scripts/k6-duplicate-replay.sh` | In `K6 OK`: trạng thái trước và sau y hệt, không có vận đơn mới, không có email thêm, read model (đơn, dòng hàng, dòng thời gian) y hệt |
| M1 | Ví trả lời chậm hơn timeout nhưng đã trừ tiền: Payment gửi lại cùng `merchantTxnId` | `bash scripts/demo-payment-timeout.sh` (tự bật [chế độ chaos](#chế-độ-chaos)) | Đơn `PAID`, ví chỉ bị trừ một lần (đo được: `tries=2`); in `M1 OK` |

Script phụ: `bash scripts/measure-read-lag.sh [N]` đo độ trễ đọc của Order Query (từ lúc checkout trả lời tới lần `GET` đầu tiên thấy đơn, N lần, mặc định 50, hệ thống rảnh); `bash scripts/measure-order-search.sh [ORDERS]` sinh `ORDERS` đơn (mặc định 1.000.000, mất khoảng 10 phút trên runner 4 CPU) vào database `order_query_bench` riêng, đo tìm kiếm và tổng quan dưới ba bộ index rồi tự dọn (kết quả và quyết định index ở [ADR-009](docs/adr/0009-postgresql-for-the-order-read-model.md)); `bash scripts/pending-to-reserved.sh [N]` đo thời gian `PENDING` → `RESERVED` lúc không tải (N checkout lần lượt, mặc định 50; `--shop 'Load test'` để đo lần baseline vừa xong); `bash scripts/k6/run-baseline.sh` đo baseline checkout qua gateway với 20 người mua (lưu vào `scripts/k6/results/$RESULT.json`, mặc định `checkout-baseline-phase-5a`; kết quả giai đoạn 4 ở `checkout-baseline-phase-4.json`); `bash scripts/smoke.sh` đi cả luồng tới `DELIVERED` và đọc Mailpit.

**Dựng lại read model của Order Query.** `bash scripts/rebuild-order-query.sh` (`REPLAY_TIMEOUT` giây, mặc định 600, là thời gian chờ đọc hết; đặt `1800` cho topic lớn) chờ group `order-query-service` hết lag, chụp read model và trạng thái đơn ở database `orders`, dừng `order-query`, xoá sạch read model (cả `processed_messages`), đưa offset về đầu `order-events`, khởi động lại và chờ đọc hết, rồi so: mọi đơn không đổi trong lúc chạy phải y hệt trước và khớp trạng thái, `version` với Order. In `REBUILD OK: <n> messages in <t>s (<r>/s), ...` hoặc phần khác nhau kèm `REBUILD FAILED`. Trong lúc dựng lại, xem đơn bị gián đoạn (gateway trả lỗi khi `order-query` đang dừng) hoặc thiếu đơn; checkout và thanh toán vẫn chạy. Hai điều cần biết:

- Nếu read model **trống trước khi chạy** (ví dụ lần dựng lại trước bị dừng giữa chừng), script không có đơn nào để so và in `REBUILD FAILED: no order to compare`, dù lần phát lại đó đã dựng lại read model. Chạy script thêm một lần.
- Dòng `Replay alone: <n> messages in <t>s (<r>/s), consumers=<c>` tính tốc độ từ `processed_messages` sau khi xoá, nên **không** gồm thời gian JVM khởi động; đây là số đo tốc độ phát lại. Đo trên runner GitHub Actions (4 CPU, 15 GB), topic 84.962 message, `order` đã dừng: trung bình 102,3 s với 1 consumer và 63,8 s với 3 (nhanh hơn 1,60 lần, hai lần mỗi bên, ồn: 53,96 đến 73,73 s với 3), nên `ORDER_QUERY_CONSUMERS` (số luồng consumer, tối đa 3 bằng số partition của `order-events`) mặc định là **3**. Cần đo lại trên máy local.
- Tốc độ `<r>/s` ở dòng `REBUILD OK` tính từ lúc `docker compose start order-query`, nên gồm cả thời gian JVM khởi động (trên runner GitHub Actions: 22 message mất 11 s, 706 message mất 12 s). Với topic nhỏ của demo, con số này chủ yếu là thời gian khởi động, **không phải throughput** của việc phát lại; dùng dòng `Replay alone`.

**Xem dead-letter topic.** Message lỗi nằm ở `<topic>-dlt` (ví dụ `inventory-commands-dlt`), kèm header cho biết topic, offset gốc và exception:

```bash
docker compose exec kafka /opt/kafka/bin/kafka-console-consumer.sh --bootstrap-server localhost:9092 \
  --topic inventory-commands-dlt --from-beginning --property print.headers=true --timeout-ms 10000
```

Danh sách topic: `docker compose exec kafka /opt/kafka/bin/kafka-topics.sh --bootstrap-server localhost:9092 --list`. Chưa có công cụ gửi lại message từ dead-letter topic; phải xử lý tay.

## Chế độ chaos

Ở chế độ chaos, gateway gọi inventory qua [Toxiproxy](https://github.com/Shopify/toxiproxy) (proxy `inventory` ở cổng 18082, cấu hình trong [toxiproxy/toxiproxy.json](toxiproxy/toxiproxy.json)), nên có thể làm chậm hoặc cắt route `/api/inventory/**`. Từ giai đoạn 4 không còn proxy `payment`: payment không còn được gọi qua HTTP. Mốc 4b thêm proxy `wallet` (Payment gọi wallet-provider qua proxy này khi bật chế độ chaos). Bật bằng một lệnh, sau khi stack đã build:

```bash
GATEWAY_INVENTORY_URL=http://toxiproxy:18082 docker compose --profile chaos up -d
```

Nếu cổng 8474 đã bị chiếm, thêm `TOXIPROXY_API_PORT=8475` vào lệnh trên và vào lệnh chạy script. Về chế độ thường: `docker compose up -d --force-recreate gateway` (container Toxiproxy vẫn chạy nhưng không ai gọi qua nó); dừng hẳn: `docker compose --profile chaos down`. Thêm độ trễ bằng tay qua API của Toxiproxy ở `http://localhost:8474`, ví dụ:

```bash
curl -X POST localhost:8474/proxies/inventory/toxics -H 'Content-Type: application/json' \
  -d '{"name":"slow","type":"latency","stream":"downstream","attributes":{"latency":5000}}'
curl -X DELETE localhost:8474/proxies/inventory/toxics/slow
```

`bash scripts/k5-slow-inventory.sh 3` — **K5**: tự bật chế độ chaos, chạy tải trộn qua gateway trong 180 s (xem sản phẩm, checkout, xem tồn kho), inventory chậm 5 s ở giây 60–120. Ở giai đoạn 4 chỉ còn mức 3 (timeout 2 s, breaker, bulkhead, retry); các mức khác giữ số liệu của giai đoạn 3 làm lịch sử. In bảng p95 và tỉ lệ lỗi theo loại request và theo pha, lưu vào `scripts/k6/results/k5-level-3-phase-4.json` (50 request/giây, mặc định). Để so với giai đoạn 3 ở cùng tải: `RATE=80 PRE_VUS=200 MAX_VUS=2000 bash scripts/k5-slow-inventory.sh 3`, lưu vào `k5-level-3-phase-4-rate-80.json`; mọi `RATE` khác 50 lưu vào `k5-level-3-phase-4-rate-<RATE>.json`, nên không ghi đè kết quả 50 request/giây. Checkout không còn gọi inventory nên không bị ảnh hưởng: p95 11 ms trong pha chậm ở 80 request/giây, so với 2,1 s ở giai đoạn 3 ([journal giai đoạn 4](docs/journal/phase-4-event-driven-saga.md), [journal giai đoạn 3](docs/journal/phase-3-service-split.md)).

## Chạy trên Kubernetes (k3d)

Mốc 8a chạy cả hệ thống trên một cluster k3d một node, dựng bằng hai chart Helm: `deploy/helm/marketplace` (namespace `marketplace`: hạ tầng và mười một app) và `deploy/helm/monitor` (namespace `monitoring`: `lgtm`, `kube-state-metrics`, collector). Compose vẫn là cách chạy mặc định và không đổi.

**Công cụ** (cần thêm Docker): `k3d`, `kubectl`, `helm`. Phiên bản đã dùng để làm và kiểm tra: k3d v5.9.0, `kubectl` v1.37.4, Helm v4.3.3, k3s `rancher/k3s:v1.35.5-k3s1` (`k3d-up.sh` ghim ảnh này). Cần Helm từ 3.14 trở lên vì `scripts/lib.sh` dùng `helm upgrade --reset-then-reuse-values`. `scripts/lib.sh` (mọi script dùng nó) và `k3d-up.sh`, `k3d-down.sh`, `check-monitor-k3d.sh` tự thêm `~/.local/bin` vào đầu `PATH` nếu thư mục đó có; công cụ cài ở chỗ khác thì phải nằm trên `PATH`.

```bash
docker compose --profile observability --profile chaos stop   # Compose và k3d dùng chung cổng, không chạy cùng lúc; --profile để dừng cả lgtm và toxiproxy; đừng dùng `down -v`
bash scripts/k3d-up.sh     # cluster, build ảnh, cài cả hai chart; --skip-build nếu ảnh đã có
bash scripts/seed-demo.sh  # tạo dữ liệu demo
STACK=k3d bash scripts/smoke.sh
bash scripts/k3d-down.sh   # xoá cluster (cả dữ liệu trong đó)
```

`k3d-up.sh` dừng ngay, không tạo gì, nếu một cổng trong danh sách đang bị chiếm (thường là Compose). Chạy lại được nhiều lần: cluster có sẵn thì không tạo lại, nhưng vẫn build và import ảnh (trừ khi có `--skip-build`) rồi `helm upgrade`. Ảnh app có tên `marketplace/<module>:<tag>`; tag là `git rev-parse --short=12 HEAD`, cây làm việc có thay đổi chưa commit thì thêm `-dirty-<8 ký tự sha256 của git diff HEAD>`.

Cổng mở ra máy host giống Compose: gateway `8080`, web `8081`, các service `8082`–`8090`, Keycloak `8180`, PostgreSQL `5432`, Redis `6379`, Kafka `9094`, Mailpit `8025` và `1025`, Grafana `3000`, Tempo `3200`, Prometheus `9090`, OTLP `4318`. Toxiproxy `8474` chỉ có khi bật `chaos.enabled` (do script K4 bật rồi tắt). Trong cluster, tên Service trùng tên service của Compose (`postgres`, `kafka`, `order`...), riêng monitor là `lgtm.monitoring`. Telemetry mặc định bật: app gửi OTLP tới `http://lgtm.monitoring:4318`, và mỗi app đặt `service.instance.id` bằng tên pod.

**Script chạy được với `STACK=k3d`**: `smoke.sh`, `seed-demo.sh`, `top-up.sh`, `measure-read-lag.sh` (chỉ gọi HTTP), `trace-order.sh`, `check-dashboards.sh`, `check-monitor-k3d.sh`, `k4-payment-outage.sh`, `k6-duplicate-replay.sh`. Chín script còn lại (K1, K2, K3, K5, `demo-outage-recovery.sh`, `demo-payment-timeout.sh`, `measure-order-search.sh`, `pending-to-reserved.sh`, `rebuild-order-query.sh`) cần Compose và thoát với thông báo nếu gặp `STACK=k3d`; không đặt `STACK` thì mọi script chạy y như trước. Script đổi cấu hình (K4, K6, `trace-order.sh`) dùng `helm upgrade --reset-then-reuse-values` rồi trả lại revision ban đầu khi thoát, kể cả khi bị ngắt.

Giá trị mặc định ở `deploy/helm/marketplace/values.yaml`: RAM `requests` bằng `limits`, bằng `mem_limit` của Compose; riêng `order` và `inventory` là 512Mi chứ không phải 384Mi như Compose, vì với telemetry bật cả hai bị OOMKilled trên k3d. CPU mặc định chỉ đặt `requests` (app 200m, hạ tầng 250m), không có `limits.cpu`. Muốn có limit: `appCpuLimit` cho mọi app, `apps.<x>.resources.cpu` và `apps.<x>.resources.cpuLimit` cho một app. Chiến lược rollout mặc định `maxSurge: 0`, `maxUnavailable: 1` vì node một máy gần hết CPU requests; đổi ở `rollout.*` khi chạy nơi khác. Hai file `values-bench-layer1.yaml` (một replica mỗi app, có CPU limit) và `values-bench-layer2.yaml` (thêm HPA cho Inventory) là hai lớp của benchmark 8b, áp bằng `helm upgrade --reset-then-reuse-values -f`; con số trong đó là giá trị khởi đầu, chưa đo. Trên node 4 CPU của k3d thêm `--set appCpuRequest=100m`, vì 500m mỗi app không vừa. Số đo RAM, thời gian `k3d-up.sh` và tên metric thật: [journal giai đoạn 8](docs/journal/phase-8-kubernetes-and-benchmark.md).

Dashboard "Hệ thống" ([Quan sát hệ thống](#quan-sát-hệ-thống)) trên cluster:

![Dashboard Hệ thống trên k3d](docs/images/phase-8-system.png)

Ảnh này do một agent chụp bằng Chrome không giao diện trên runner GitHub Actions; chưa có người xem dashboard bằng mắt (xem "Cần người kiểm tra" trong journal).

## Benchmark

**Chưa có số đo nào.** Mốc 8b-1 mới làm công cụ; số đo đến từ plan 8b-2, chạy trên máy của người làm dự án. Các lần chạy thử trên runner GitHub Actions chỉ để chứng minh công cụ chạy được, không phải kết quả ([journal giai đoạn 8](docs/journal/phase-8-kubernetes-and-benchmark.md)).

Một lệnh cho một lần đo, chỉ trên k3d:

```bash
STACK=k3d bash scripts/bench/bench.sh s1 layer1 --profile full --runs 3
```

- **Hai kịch bản.** `s1`: hành trình trộn (70% xem, 20% giỏ, 10% mua, mọi người mua đều thanh toán, nghỉ 1–3 s giữa hai hành động), VU tăng theo bậc; mỗi bậc được chấm theo năm ngưỡng SLO và lần đo dừng ở bậc đầu tiên vỡ. `s2`: flash sale nhiều đợt nối nhau, số người mua tăng theo đợt, mọi người thắng đều trả tiền, người thua thử lại mỗi giây.
- **Hai lớp.** `layer1`: mọi app một replica, CPU limit, HPA tắt (`values-bench-layer1.yaml`). `layer2`: thêm HPA cho Inventory, 1–3 replica (`values-bench-layer2.yaml`).
- **Profile** (`scripts/bench/profiles.json`): `full` (mặc định) để đo; `probe` ngắn và nhỏ, để thử công cụ. `--profile <tên>` nhận mọi profile có trong file của kịch bản đó. `--runs N` chạy N lần liền nhau; report lấy trung vị của các lần chạy được tính: lần bị ngắt, lần k6 thoát lỗi và lần có bậc 1 không đủ số liệu vẫn có một hàng trong report nhưng không vào trung vị.
- **Mỗi lần đo bắt đầu từ trạng thái rỗng:** `scripts/bench/prepare.sh` gỡ release `marketplace`, xoá mọi PVC của namespace, cài lại theo lớp, rồi tạo người mua `bench-buyer-NNNNN`, 200 sản phẩm và token (client Keycloak `marketplace-bench`, hạn 4 giờ). Release `monitor` giữ nguyên. Trên node 4 CPU đặt `BENCH_CPU_REQUEST=100m`, vì 11 app × 500m không xếp được.
- **Kết quả** ghi vào [docs/benchmarks/](docs/benchmarks/): số thô `raw/<ngày>-<s1|s2>-<lớp>-run<k>.json` và report gộp mọi lần chạy cùng ngày, kịch bản, lớp và profile: `<ngày>-<s1|s2>-<lớp>.md` cho profile `full`, `<ngày>-<s1|s2>-<lớp>-<profile>.md` cho profile khác. `BENCH_OUT=<thư mục>` ghi chỗ khác (khi chỉ thử, đặt ra ngoài repo). `python3 scripts/bench/benchctl.py summary --dir docs/benchmarks --out docs/benchmarks/README.md` dựng trang tổng hợp. Token và file làm việc nằm ở `~/.cache/marketplace-bench/<run_id>/`, không bao giờ vào repo.
- **Kết thúc:** `BENCH OK: <report>`; `BENCH FAILED: …` (mã 1) khi kiểm tra độ đúng thất bại (report vẫn được sinh, nhưng không có con số sức chịu tải); mã 2 khi sai tham số, `STACK` khác `k3d`, hoặc profile `full` trên cây làm việc chưa sạch. Ctrl-C dừng k6, vẫn kiểm tra, lấy số và in `BENCH INTERRUPTED: <report>` (mã 130); ngắt trước khi k6 chạy (lúc chờ máy rảnh hay `prepare.sh`) in `BENCH INTERRUPTED: no run measured` (mã 130). Với S2 dừng sớm (bị ngắt hay k6 thoát lỗi), chỉ sale đã kết thúc (`ends_at`) trước lúc k6 dừng được kiểm tra; sale khác được ghi là bỏ qua (`sale_<đợt>_skipped`, đạt) và không được chờ. Với S2 chạy hết, mọi sale đều được kiểm tra; sale vẫn chưa `ENDED` sau khi chờ, hoặc không đọc được trạng thái, là kiểm tra `sale_<đợt>_ended` thất bại.

**Đo cần máy rảnh và cây làm việc sạch.** Script chờ load average 1 phút dưới `BENCH_LOAD_MAX` (mặc định 3), tối đa 300 s, rồi đi tiếp và ghi load vào điều kiện đo; việc chờ diễn ra trước `prepare.sh`, nên load lúc k6 bắt đầu vẫn cao vì vừa cài lại mười một JVM (xem journal). Tắt mọi thứ khác trên máy trước khi đo. Profile `full` từ chối chạy khi có file đã track bị sửa, vì commit được ghi vào report. **Con số chỉ đúng trên máy đã đo**: report ghi `nproc`, RAM, load, phiên bản k3d/k3s, replica, `requests`/`limits` từng service và RAM của `monitoring`, vì k6, cluster và monitor chạy chung một máy.

**Dashboard "Benchmark"**, `http://localhost:3000/d/benchmark` (chỉ trên k3d, làm mới 5 s), chọn lần chạy ở biến `run_id`: VU, request/s và lỗi theo action, tỉ lệ "xem" và checkout dưới 250 ms phía k6, p95 người thắng/thua theo đợt của S2; phía server: p95 checkout, CPU so với limit, HikariCP đang chờ, consumer lag và replica của HPA. `RUN_ID=<run_id> CHECK_AT=<epoch giữa một bậc> STACK=k3d bash scripts/check-dashboards.sh` kiểm tra mọi truy vấn của nó cho lần chạy đó. Chưa có người xem dashboard này bằng mắt.

## Quan sát hệ thống

Bật trace và metrics, kèm Grafana, bằng một lệnh:

```bash
TELEMETRY_ENABLED=true docker compose --profile observability up -d --build
```

Profile `observability` thêm container `lgtm` (`grafana/otel-lgtm`: Grafana, Tempo cho trace, Prometheus cho metrics, nhận OTLP ở cổng 4318; `mem_limit` 2 GiB, không có volume nên dữ liệu mất khi container được tạo lại). `TELEMETRY_ENABLED=true` cho mười một app gửi trace và metrics tới đó. `docker compose up` như cũ (không biến, không profile) không chạy `lgtm` và không gửi gì đi.

Grafana ở **`http://localhost:3000`**, không cần đăng nhập (chỉ dùng cục bộ), trang chủ là dashboard "Đơn hàng và Saga". Hai dashboard được nạp sẵn trong thư mục "Marketplace" ([observability/dashboards/](observability/dashboards/)):

- **"Đơn hàng và Saga"**, `http://localhost:3000/d/orders`: ba ô SLO trong 30 phút (checkout không `5xx` ≥ 99,5%; checkout dưới 250 ms ≥ 95%; đơn giữ được hàng trong 1 s ≥ 95%), checkout mỗi giây và độ trễ, event của đơn theo loại, đơn đang chờ Inventory (`PENDING`) hay Payment (`PAYING`), lần thử thanh toán đang mở và `NEEDS_REVIEW`, thời gian giữ hàng, outbox chưa gửi và tuổi của dòng cũ nhất, consumer lag, dead-letter theo topic, và ô "Read model: message chưa đọc" (lag của group `order-query-service`). Ô SLO hiện "No data" khi 30 phút qua không có checkout nào.
- **"Service"**, `http://localhost:3000/d/services`, chọn service ở biến `service`: request mỗi giây, tỉ lệ `5xx`, p95 (không tính `/actuator`), trạng thái circuit breaker của gateway và order, lời gọi bị breaker từ chối, HikariCP, thread Tomcat, heap, thời gian GC.
- **"Hệ thống"**, `http://localhost:3000/d/system`, chỉ có trên k3d (nạp từ `observability/dashboards-k8s/`, làm mới mỗi 5 s, chọn container ở biến `service`): ba ô SLO, pod sẵn sàng so với mong muốn, CPU, RAM so với `limits`, "CPU bị throttle" (`container_cpu_cfs_throttled_periods_total` chia `container_cpu_cfs_periods_total`; chỉ pod có `limits.cpu` mới có số liệu, nên trống khi chạy mặc định), restart trong 15 phút, OOM kill gần đây, request mỗi giây, tỉ lệ `5xx`, p95, consumer lag, HikariCP đang chờ và replica của HPA. `STACK=k3d bash scripts/check-monitor-k3d.sh` xoá pod catalog rồi chạy một pod vượt `limits`, và kiểm tra các panel thấy cả hai sự cố trong 30 s.
- **"Benchmark"**, `http://localhost:3000/d/benchmark`, chỉ có trên k3d: số liệu của một lần đo, chọn ở biến `run_id`; xem [Benchmark](#benchmark).

Hai dashboard `orders.json` và `services.json` tự làm mới mỗi 10 s (dashboard "Hệ thống" trên k3d: 5 s).

Dashboard có độ phân giải một phút ở khoảng nhìn vài phút; ba panel trạng thái (breaker, đơn chờ, lần thử thanh toán) lấy giá trị lớn nhất trong mỗi bước vẽ, nên trạng thái ngắn vẫn hiện nhưng trễ tới một bước. Gateway không có số liệu độ trễ theo route: inventory chậm vì mạng (K5) chỉ hiện thành breaker mở và `5xx` của gateway.

**Một đơn là một trace**, từ checkout qua gateway tới `DELIVERED`, kể cả những đoạn đơn chờ trong database (outbox, lần thử thanh toán, vận đơn): ngữ cảnh trace được lưu cùng dòng đang chờ, trong `outbox.tracingspancontext`, `orders.trace_context`, `payment_attempts.trace_context`, `shipments.trace_context` ([ADR-008](docs/adr/0008-traces-across-database-waits.md)). Span `outbox <type>` bắt đầu lúc dòng được ghi, nên độ dài của nó là thời gian message chờ gửi. Consumer Kafka bật observation (`spring.kafka.listener.observation-enabled`) để nối tiếp trace từ header. "Thanh toán" và "Xác nhận" là request riêng, có trace riêng mang tag `order.id`. Tìm trace của một đơn:

```bash
docker compose exec postgres psql -U orders -d orders -tc "SELECT trace_context FROM orders WHERE id = '<orderId>'"
docker compose logs | grep <traceId>   # log của đơn đó trên mọi service (log có trace id, chưa đưa vào Loki)
```

| Biến | Mặc định | Ý nghĩa |
|---|---|---|
| `TELEMETRY_ENABLED` | `false` | Gửi trace và metrics qua OTLP. Tắt thì chỉ tắt việc gửi: span và ngữ cảnh trace vẫn được tạo và lưu (`trace_context` luôn có) |
| `TRACING_SAMPLING` | `1.0` | Tỉ lệ lấy mẫu trace; 100% để tìm được mọi đơn |
| `OTLP_URL` | `http://localhost:4318` (Compose đặt `http://lgtm:4318`) | Nơi nhận OTLP |
| `GATEWAY_CATALOG_TIMEOUT` | `2s` | Read timeout của route Catalog ở gateway |
| `GATEWAY_CART_TIMEOUT` | `5s` | Read timeout của route Cart ở gateway |
| `GATEWAY_BREAKER_ENABLED` | `true` | Tắt thì gateway không dùng breaker ở mọi route (chỉ để thử; Catalog không kết nối được khi đó trả `502`) |

App gửi metrics mỗi 10 s. Ngoài metrics của Boot (HTTP, HikariCP, Tomcat, JVM, Kafka client, Resilience4j), có metrics nghiệp vụ: `marketplace.outbox.unsent`, `marketplace.outbox.oldest.age`, `marketplace.dead.letters{topic}`, `marketplace.order.events{type}`, `marketplace.orders.waiting{status}`, `marketplace.order.reservation` (histogram), `marketplace.payments.open{status}` (trong Prometheus: `marketplace_outbox_unsent`...).

Hai script kiểm tra, chạy trên stack đã bật telemetry:

- `bash scripts/trace-order.sh [ORDER_ID]`: không có tham số thì tạo, trả tiền và xác nhận một đơn mới, chờ `DELIVERED`, rồi kiểm tra trace của đơn trong Tempo có đủ tám service (gateway, order, inventory, payment, wallet-provider, shipping, cart, notification). In số span, lần chờ outbox lâu nhất, link Grafana và `TRACE OK`. Lên stack với `SHIPPING_DISPATCH_DELAY=2s SHIPPING_DELIVERY_DELAY=2s` cho nhanh, nếu không script chờ tới 2 phút.
- `bash scripts/check-dashboards.sh`: chạy mọi truy vấn của hai dashboard trên Prometheus, trượt ở truy vấn đầu tiên lỗi hoặc không có dữ liệu, in `DASHBOARDS OK: <n> queries`. **Cần traffic trong phút vừa qua**: chạy `seed-demo.sh` và `smoke.sh` hay `trace-order.sh` trước.

Telemetry bật mà `lgtm` không chạy thì nghiệp vụ không bị ảnh hưởng (`smoke.sh` xanh); log của exporter OTLP bị hạ mức để không ghi stack trace mỗi 10 s, nên exporter hỏng chỉ thấy được qua việc Grafana thiếu dữ liệu.

Ảnh dưới đây chụp từ lần chạy trên runner GitHub Actions (4 lõi, 15 GiB), giờ UTC ([journal giai đoạn 6](docs/journal/phase-6-observability-and-resilience.md)):

- K4 trên "Đơn hàng và Saga": payment chết rồi ví mất kết nối, thấy qua đơn `PAYING` và lần thử thanh toán đang mở.

  ![K4 trên dashboard Đơn hàng và Saga](docs/images/phase-6-k4.png)

- K5 trên "Service": inventory chậm 5 s, breaker `gateway / inventory` mở, lời gọi bị từ chối tăng.

  ![K5 trên dashboard Service](docs/images/phase-6-k5.png)

- Trace của một đơn từ `trace-order.sh`: 9 service, 60 span, khoảng 1 phút 33 giây với độ trễ giao hàng mặc định.

  ![Trace của một đơn trong Grafana](docs/images/phase-6-trace.png)

Chi phí của telemetry, đo trên runner đó (máy 4 lõi đã bão hoà CPU, `lgtm` chạy cùng máy, ba lần mỗi bên): checkout p95 tăng 8%, p50 tăng 56%, throughput giảm 24%. Chưa đo trên máy local; chi tiết và độ phân tán ở journal.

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

Mỗi lượt chạy mang tên `Execute plan · <branch> · <plan>`, nên `gh run list -w execute-plan.yml` cho biết lượt nào đang chạy plan nào.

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
- **Giai đoạn 4, mốc 4a:** Kafka; Transactional Outbox tự viết và consumer idempotent có dead-letter topic trong `common`; tách Order thành service; checkout chạy bằng Saga, người mua bấm thanh toán trước hạn chót, ví giả trong process ([ADR-003](docs/adr/0003-transactional-outbox.md), [ADR-004](docs/adr/0004-split-order-in-phase-4.md), [journal](docs/journal/phase-4-event-driven-saga.md)). Checkout qua gateway: p50 13,3 ms, p95 25,0 ms, p99 51,1 ms (giai đoạn 3: 66,7 / 120,8 / 174,3 ms; throughput không so được vì vòng đo giờ chờ giỏ được xoá). `PENDING` → `RESERVED` lúc không tải: p50 khoảng 220 ms, p95 351–365 ms. M2–M4 có test và script chứng minh không còn xảy ra; đọc lại toàn bộ topic từ đầu không đổi gì (K6).
- **Giai đoạn 4, mốc 4b:** `wallet-provider` (ví giả lập ngoài sàn, API key, giao dịch idempotent theo `merchantTxnId`); Payment gọi ví và gửi lại cùng `merchantTxnId` tới khi ví trả lời, ghi kết quả có điều kiện nên mỗi lần thử chỉ phát một kết quả; proxy `wallet` trong Toxiproxy. K1 và K4 đạt, M1 đã giải ([journal](docs/journal/phase-4-event-driven-saga.md)).
- **Giai đoạn 4, mốc 4c — giai đoạn 4 hoàn thành:** `shipping-service` (giả lập hãng vận chuyển, choreography qua `shipping-events`; đơn tới `SHIPPING` rồi `DELIVERED`), `notification-service` (email tiếng Việt tới Mailpit, tra email người nhận qua Admin API của Keycloak bằng client `marketplace-notification`), nhãn giao hàng trên web. `smoke.sh` đi tới `DELIVERED` và kiểm tra email; `k6-duplicate-replay.sh` đọc lại cả shipping và notification mà không tạo vận đơn hay email mới. Orchestration cho thanh toán, choreography cho giao hàng, email và giỏ: [ADR-005](docs/adr/0005-orchestration-and-choreography.md). Giới hạn đã biết (email trùng, email người nhận được nhớ mãi...) ở [journal](docs/journal/phase-4-event-driven-saga.md). CI xanh (gồm `compose-smoke`); kiểm tra bằng mắt trên trình duyệt (giao diện web, `http://localhost:8025`) chờ người kiểm tra.
- **Giai đoạn 5, mốc 5a:** Redis (AOF, ACL); `cart-service` giữ giỏ trong Redis với số phiên bản tăng mỗi lần giỏ đổi (không bao giờ lùi, kể cả khi Redis mất dữ liệu); monolith chỉ còn Catalog; Order ghi `(người mua, phiên bản giỏ)` và `Idempotency-Key` vào bảng `checkouts`, nên checkout trùng nhận lại đúng bộ đơn cũ; dòng người mua thêm lại ngay sau checkout không còn bị xoá ([ADR-007](docs/adr/0007-what-counts-as-a-duplicate-checkout.md), [journal](docs/journal/phase-5-concurrency-and-load.md)). K3: 300 vòng, mỗi vòng một bộ đơn. Baseline checkout chậm hơn giai đoạn 4 (p50 48,1 ms, p95 105,0 ms, p99 136,8 ms so với 13,3 / 25,0 / 51,1 ms; khác máy đo, chưa tách nguyên nhân). CI xanh (gồm `compose-smoke`); xem giao diện web bằng mắt chờ người kiểm tra.
- **Giai đoạn 5, mốc 5b:** flash sale: đợt sale có ngăn hàng riêng, "Mua ngay" giành suất ở Inventory trước khi tạo đơn (người thua bị từ chối sau một lời gọi, không tạo đơn), hạn thanh toán 5 phút và mở lại suất trong giờ sale; bốn chiến lược giành suất (`redis`, `pg-pessimistic`, `pg-optimistic`, `pg-atomic`) cùng ngữ nghĩa; rate limit tự viết trên Redis ở gateway; khung sale và nút "Mua ngay" ở web ([ADR-006](docs/adr/0006-redis-as-the-flash-sale-gate.md), [journal](docs/journal/phase-5-concurrency-and-load.md)). K2: đúng 10 đơn `PAID` và không bán vượt ở cả bốn chiến lược (5 trong 6 lần chạy; lần còn lại với virtual threads chỉ bán 5, nghi suất bị rơi), nhưng mục tiêu độ trễ của `redis` không đạt trên runner 2 vCPU, nên bảng so sánh chưa cho biết chiến lược nào nhanh hơn. Giao diện web của 5b chờ người kiểm tra bằng mắt.
- **Giai đoạn 5, mốc 5c — giai đoạn 5 hoàn thành:** monolith thành `catalog-service` với database `catalog` riêng (một migration viết gọn), Spring Modulith và bảng `event_publication` bị bỏ; gateway chỉ định tuyến đường dẫn đã biết, đường dẫn lạ trả `404`. Trên máy 16 nhân: K3 300 vòng, mỗi vòng một bộ đơn; K2 với `redis` đúng 10 đơn `PAID`, không bán vượt, nhưng mục tiêu độ trễ chưa đạt ([journal](docs/journal/phase-5-concurrency-and-load.md)). Giao diện web chờ người kiểm tra bằng mắt.
- **Giai đoạn 6 — đã xây xong, chờ đo trên máy local:** trace và metrics qua `spring-boot-starter-opentelemetry` (OTLP), bật bằng `TELEMETRY_ENABLED`, Grafana LGTM trong profile `observability`; một trace cho cả hành trình của một đơn nhờ lưu ngữ cảnh trace cùng dòng đang chờ trong database ([ADR-008](docs/adr/0008-traces-across-database-waits.md)); hai dashboard có SLO; breaker cho route Catalog và Cart ở gateway (không phản hồi thì `503`); lời gọi lấy token service có timeout. Dùng chúng để điều tra bốn số liệu bỏ ngỏ ([journal](docs/journal/phase-6-observability-and-resilience.md)): Order bị `kill` chờ khoảng 30 s vì session timeout của consumer Kafka cũ (5 lần, 42,2–43,2 s); request treo khoảng 10 s trên runner là JVM dừng trong Full GC khi container sát `mem_limit` và đã dùng swap; hàng đợi outbox không phải nguyên nhân của p99 `PENDING` → `RESERVED`; độ trễ K2 chưa kết luận. Mọi số đo của giai đoạn này mới có trên runner GitHub Actions (4 lõi, 15 GiB, quá tải khi đo tải), trong đó K2 và một lần K3 trượt; cần đo lại trên máy local trước khi coi giai đoạn 6 là hoàn thành.
- **Giai đoạn 7, mốc 7a — tách phần đọc đơn:** `order-query-service` dựng read model (đơn, dòng hàng, dòng thời gian) chỉ từ `order-events` và trả lời mọi truy vấn đơn; gateway gửi `GET` tới nó, `POST` tới Order, mỗi bên một breaker; Order bỏ phần đọc; web hiện trang chờ cho đơn vừa đặt mà read model chưa có; `rebuild-order-query.sh` xoá rồi dựng lại read model và so với trước. Order chết vẫn xem được đơn. Trên runner GitHub Actions (4 lõi, 15 GiB, cần đo lại trên máy local): K1, K3, K4, `smoke.sh`, K6 và `REBUILD OK` đạt; K2 đúng 10 `PAID`, chỉ trượt ngưỡng độ trễ như trước; checkout baseline p95 trung vị 33,3 ms trước và 36,4 ms sau (+9%, nằm trong dao động giữa các lần cùng bên), throughput không đổi ([journal](docs/journal/phase-7-cqrs-read-model.md)). "Mua ngay" trên trình duyệt chờ người kiểm tra.
- **Giai đoạn 7, mốc 7b — dòng thời gian, tổng quan, tìm kiếm:** dòng thời gian của đơn ở trang người mua; người bán tìm đơn theo tên sản phẩm (gõ không dấu vẫn ra), khoảng ngày và khoảng tiền, và có trang tổng quan (số đơn theo trạng thái, doanh thu theo ngày trả tiền, sản phẩm bán chạy). Read model ở lại PostgreSQL, không giữ index thêm nào ([ADR-009](docs/adr/0009-postgresql-for-the-order-read-model.md)). Đo trên runner GitHub Actions (4 CPU, 15 GB, chạy lần lượt, cần đo lại trên máy local), 1.000.000 đơn với shop lớn 100.000 đơn: độ trễ đọc p95 230 ms (mục tiêu 1 s, đạt); tìm kiếm p95 từ 68,5 đến 181,3 ms (mục tiêu 200 ms, đạt); tổng quan 30 ngày p95 221,2 ms (mục tiêu 500 ms, đạt); **tổng quan 366 ngày p95 1079,0 ms (mục tiêu 500 ms, trượt)**; dựng lại 84.962 message mất 102,3 s với 1 consumer và 63,8 s với 3 (mặc định 3). Checkout baseline p95 trung vị 53,3 ms trước giai đoạn 7 và 62,1 ms sau (khoảng +16%, chưa rõ nguyên nhân, hai bên chạy lần lượt nên chưa loại được nhiễu). Giao diện web của 7b và "Mua ngay" chờ người kiểm tra trên trình duyệt ([journal](docs/journal/phase-7-cqrs-read-model.md)).
