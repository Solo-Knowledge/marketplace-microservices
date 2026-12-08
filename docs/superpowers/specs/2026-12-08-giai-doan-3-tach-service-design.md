# Thiết kế: Giai đoạn 3 — Tách Inventory, Payment và giao tiếp đồng bộ

- Ngày: 2026-12-08
- Trạng thái: đã duyệt
- Liên quan: [thiết kế tổng](2026-12-08-marketplace-microservices-design.md), mục 7 "Giai đoạn 3"; mốc xuất phát là tag `phase-2` (commit `9ea320f`)

## 1. Mục đích và lý do

Giai đoạn 2 kết thúc với một modular monolith: checkout giữ hàng, thu tiền và chốt/trả hàng **trong một transaction** ([OrderPlacer](../../../monolith/src/main/java/com/marketplace/order/OrderPlacer.java)). Giai đoạn 3 tách **Inventory** và **Payment** thành hai service có database riêng, để hệ thống lần đầu gặp các vấn đề của gọi qua mạng:

1. Một service **chậm** kéo cả hệ thống chậm theo (lỗi dây chuyền) → giải bằng Resilience4j, chứng minh bằng **K5**.
2. Không còn transaction chung → **mất nhất quán** khi lỗi giữa chừng. Giai đoạn 3 **cố ý không vá** vấn đề này mà tái hiện và ghi lại nó; đây là lý do dẫn sang Saga ở giai đoạn 4.

Câu chuyện portfolio của giai đoạn: "đồng bộ qua REST thì đau ở đâu, đo được bao nhiêu".

## 2. Mục tiêu, phi mục tiêu, phản mục tiêu

**Mục tiêu**
- `inventory-service` và `payment-service` là hai app Spring Boot riêng, mỗi app một database + user riêng.
- `gateway` (Spring Cloud Gateway) là cửa vào duy nhất từ bên ngoài, cổng 8080.
- Monolith (catalog, cart, order) gọi hai service bằng REST, có timeout, circuit breaker, bulkhead và retry có chọn lọc.
- Gọi giữa service dùng danh tính service (OAuth2 client credentials), không dùng token người dùng.
- **K5** chạy được bằng script, có số liệu so sánh có/không có Resilience4j.
- Kịch bản **mất nhất quán khi Payment timeout** tái hiện được bằng test và bằng script demo.
- Toàn bộ vẫn chạy bằng `docker compose up --build`; `scripts/smoke.sh` vẫn xanh trong CI.

**Phi mục tiêu** (thuộc giai đoạn sau)
- Kafka, Transactional Outbox, Saga, reservation TTL (giai đoạn 4).
- Idempotency key cho Payment, rate limit ở Gateway, tách Catalog/Cart (giai đoạn 5).
- Tracing, dashboard (giai đoạn 6). Contract test (giai đoạn 8).
- Load balancing nhiều instance, service discovery (Eureka/Consul): không dùng, theo mục 6.2 của thiết kế tổng.
- Chuyển dữ liệu tồn kho/thanh toán cũ từ DB monolith sang DB mới: không làm, dữ liệu demo tạo lại bằng `seed-demo.sh`.

**Phản mục tiêu**
- Che giấu mất nhất quán bằng cách vá tạm (retry charge, idempotency sớm) khiến giai đoạn 4–5 không còn vấn đề để giải.
- Gateway chứa logic nghiệp vụ, đọc/ghi database hay điều phối checkout.
- Một module Java chứa DTO dùng chung buộc các service deploy cùng lúc (distributed monolith).
- Người dùng (buyer/seller) gọi được endpoint nội bộ.

## 3. Ràng buộc

- Giữ ràng buộc của thiết kế tổng: một container PostgreSQL, mỗi service một database + user; Docker Compose; vừa RAM máy cá nhân (đặt `mem_limit` cho mỗi container mới, khoảng 384 MB cho service, 256–384 MB cho gateway).
- Repo công khai: không commit secret thật. Secret của client Keycloak là giá trị dev, ghi rõ chỉ dùng cục bộ, giống cách đang làm với `admin`/`admin`.
- Không đổi các URL `/api/**` mà `web`, script và file `.http` đang dùng.
- Phiên bản Spring Cloud (2025.1.x, ≥ 2025.1.2 cho Boot 4.1), Resilience4j, springdoc, Toxiproxy phải xác minh tương thích với Spring Boot 4.1.3 khi lập kế hoạch.

## 4. Các hướng đã cân nhắc

### 4.1 Inventory biết sản phẩm mới bằng cách nào (không còn event nội bộ)

Hiện `ProductCreated` đi từ Catalog sang Inventory bằng event Spring Modulith **trong cùng JVM**; sau khi tách thì kênh này không còn.

| Hướng | Đánh đổi |
|---|---|
| **A. Inventory tạo dòng tồn kho khi cần** *(người làm dự án chọn)* | Không có gì để lệch, không cần retry; phụ thuộc đồng bộ vào Catalog khi người bán sửa tồn kho |
| B. Catalog gọi REST sang Inventory sau khi tạo sản phẩm | Minh hoạ dual write nhưng có thể mất dữ liệu; muốn đúng phải tự viết retry |
| C. Outbox trong Catalog + relay HTTP | Đúng nhưng là nội dung giai đoạn 4 |
| D. Đưa Kafka vào sớm cho riêng event này | Trái ràng buộc "một nhóm công nghệ mỗi giai đoạn" |

### 4.2 Danh tính khi service gọi nhau

| Hướng | Đánh đổi |
|---|---|
| Chuyển tiếp token người dùng | Đơn giản, nhưng endpoint nội bộ phải chấp nhận vai trò buyer → người mua tự gọi được; không dùng được cho Saga chạy nền ở giai đoạn 4 |
| **Client credentials, vai trò `service`** *(chọn)* | Thêm client Keycloak và cấu hình; chặn được người dùng gọi endpoint nội bộ |
| Tin mạng nội bộ / mTLS | Cái đầu chỉ dựa vào vành đai; cái sau quá nặng |

### 4.3 Giao thức gọi giữa service

REST + JSON qua HTTP interface của Spring *(chọn, theo thiết kế tổng)*. gRPC cho hợp đồng chặt và nhanh hơn nhưng thêm protobuf/sinh code, khó demo bằng `curl`, và không đổi câu chuyện đồng bộ → bất đồng bộ.

### 4.4 Hợp đồng API

| Hướng | Quyết định |
|---|---|
| OpenAPI do từng service sinh, Gateway gom Swagger UI | Làm |
| Bên gọi tự định nghĩa client + DTO chỉ gồm field mình dùng (tolerant reader) | Làm |
| Module DTO dùng chung | Không làm (distributed monolith) |
| Contract test | Giai đoạn 8; tạm thay bằng test với response giả và `smoke.sh` trong CI |

### 4.5 Gateway

Module riêng, biến thể **Spring Cloud Gateway Server Web MVC** *(chọn: cùng kiểu servlet với cả dự án)*. WebFlux là phương án dự phòng nếu giai đoạn 5 thấy bản Web MVC thiếu rate limit cần thiết; đổi rẻ vì Gateway gần như chỉ có cấu hình. Không gộp vào monolith vì monolith sẽ biến mất ở giai đoạn 5 và Gateway phải sống độc lập với backend.

## 5. Kiến trúc sau giai đoạn 3

```
Trình duyệt ──► web :8081 ──(token người dùng)──► gateway :8080
                                                    ├─ /api/inventory/**  ──► inventory-service :8082 ── DB inventory
                                                    ├─ /api/**            ──► monolith :8090 ─────────── DB marketplace
                                                    └─ /internal/**       ──► (không có route → 404)

Gọi nội bộ (không qua gateway, token service):
  monolith(order)  ──► inventory-service /internal/reservations...
  monolith(order)  ──► payment-service   /internal/payments
  inventory-service ──► monolith         /internal/products/{id}
```

| App | Module Maven | Cổng | Database | Ghi chú |
|---|---|---|---|---|
| gateway | `gateway` | 8080 | — | chỉ định tuyến, gom Swagger UI |
| monolith | `monolith` | 8090 (đổi từ 8080) | `marketplace` | catalog, cart, order |
| inventory-service | `inventory-service` | 8082 | `inventory` | tồn kho, giữ hàng |
| payment-service | `payment-service` | 8083 | `payment` | thanh toán giả lập |
| web | `web` | 8081 | — | trỏ `MARKETPLACE_API_URL` sang gateway |

Monolith và các service vẫn publish cổng ra host để debug; mọi tài liệu và script dùng cổng 8080 (gateway).

### 5.1 Việc Gateway làm và không làm

Làm: định tuyến theo path; không định tuyến `/internal/**`; chuyển nguyên header `Authorization`; gom tài liệu OpenAPI của monolith và inventory-service vào một Swagger UI; **tự bảo vệ trước backend chậm**: timeout cho từng route, và circuit breaker cho route inventory nếu Gateway Server Web MVC hỗ trợ (xác minh khi lập kế hoạch; không có thì ít nhất timeout). Lý do: Gateway cũng chạy 200 thread thường và mọi request đều đi qua nó, nên một backend chậm có thể làm Gateway hết thread trước cả monolith — cửa vào chung là điểm sập chung. Khi route bị từ chối nhanh, Gateway trả `503`/`504` dạng ProblemDetail.

Không làm: kiểm tra JWT (mỗi service tự kiểm tra), load balancing (chỉ một instance mỗi service; giai đoạn 8 do Kubernetes Service lo), ghi database, điều phối checkout, gộp response (việc của `web`). Lý do ghi trong ADR-002.

## 6. Thiết kế chi tiết

### 6.1 Endpoint

**Công khai (qua gateway), giữ nguyên URL hiện tại:**

| Endpoint | Service | Quyền |
|---|---|---|
| `GET /api/inventory/{productId}` | inventory | công khai |
| `PUT /api/inventory/{productId}` | inventory | `seller`, phải là chủ shop của sản phẩm |
| mọi `/api/**` khác | monolith | như giai đoạn 2 |

**Nội bộ** (chỉ vai trò `service`; người dùng có token hợp lệ vẫn nhận 403):

| Endpoint | Service | Bên gọi | Ý nghĩa |
|---|---|---|---|
| `POST /internal/reservations` body `{orderId, lines[{productId, quantity}]}` | inventory | order | giữ hàng; trả `RESERVED` hoặc `INSUFFICIENT` kèm `shortOf[]`; `409` khi tranh chấp vượt số lần thử |
| `POST /internal/reservations/{orderId}/commit` | inventory | order | chốt bán; idempotent |
| `POST /internal/reservations/{orderId}/release` | inventory | order | trả hàng; idempotent; đơn không có reservation thì không làm gì |
| `POST /internal/payments` body `{orderId, buyerId, amount}` | payment | order | thu tiền; trả `SUCCEEDED` hoặc `DECLINED` kèm lý do; trùng `orderId` → `409` |
| `GET /internal/products/{productId}` | monolith | inventory | trả `{productId, shopId, ownerId}`; không có → 404 |

Tên field cụ thể và dạng ProblemDetail của lỗi để người lập kế hoạch chốt, miễn bên gọi chỉ phụ thuộc vào field nó dùng.

### 6.2 Inventory service

- Chuyển `StockItem`, `Reservation`, `InventoryService`, `InventoryController` từ monolith sang; Flyway V1 của service tạo `stock_items` và `reservations` (giống V5, V6 hiện tại).
- **Tạo dòng tồn kho khi cần (hướng A):** `PUT /api/inventory/{id}` gọi `GET /internal/products/{id}` sang monolith → 404 thì trả 404; người gọi không phải `ownerId` thì 403; chưa có dòng `stock_items` thì tạo với `shopId` lấy từ Catalog rồi đặt số lượng. Mỗi lần PUT đều kiểm tra chủ shop qua Catalog (giữ hành vi hiện tại, không cache).
- `GET /api/inventory/{id}` khi chưa có dòng: **404 như hiện tại**. Không có dòng tồn kho nghĩa là "chưa đặt tồn kho", và khi giữ hàng thì coi như còn 0 (logic `reserve` hiện có đã làm vậy).
- **Reserve idempotent theo `orderId`:** nếu đơn đã có reservation thì trả lại `RESERVED`, không giữ thêm. `INSUFFICIENT` không lưu gì nên gọi lại chỉ đánh giá lại.
- **Tranh chấp (optimistic lock):** vòng thử lại đang nằm ở `CheckoutService` của monolith chuyển vào inventory-service: thử lại reserve tối đa 4 lần trong service; vẫn thua thì trả `409`, Order huỷ đơn với lý do `CONTENTION` như hiện tại.
- Lời gọi sang Catalog có timeout; Catalog không phản hồi thì PUT trả `503`.

### 6.3 Payment service

- Chuyển `Payment`, `PaymentService`, `FakePaymentGateway`, `PaymentProperties` sang; Flyway V1 tạo `payments` (giống V7). Quy tắc giả lập giữ nguyên (`decline-above: 10000.00`).
- Không có endpoint công khai. Không idempotent: gọi lại với cùng `orderId` → `409` (ràng buộc `UNIQUE(order_id)` hiện có). Đây là chủ ý, xem 6.5.

### 6.4 Monolith

- Bỏ module `inventory` và `payment`; `ModularityTests` còn kiểm tra catalog, cart, order, common.
- Migration Flyway mới xoá `stock_items`, `reservations`, `payments` khỏi DB `marketplace`.
- `ProductCreated` vẫn được Catalog phát (giai đoạn 4 sẽ đưa nó ra Kafka) nhưng không còn listener; nếu Spring Modulith cảnh báo hay ghi rác vào `event_publication` vì vậy thì người lập kế hoạch chọn: bỏ phát tạm thời, hoặc giữ kèm ghi chú.
- Thêm `GET /internal/products/{id}` cho inventory-service.
- `InventoryApi`/`PaymentApi` trong Order được thay bằng HTTP interface (`@HttpExchange`) do **Order tự định nghĩa**, kèm DTO riêng của Order. Không dùng module DTO chung.
- Thêm lý do huỷ mới: `INVENTORY_UNAVAILABLE`, `PAYMENT_UNAVAILABLE`.

### 6.5 Luồng checkout mới (mỗi shop một đơn, không còn transaction chung)

```
1. [TX monolith] lưu Order PENDING
2. reserve ─┬─ RESERVED       → [TX] Order RESERVED, sang bước 3
            ├─ INSUFFICIENT   → [TX] CANCELLED(OUT_OF_STOCK)
            ├─ 409 tranh chấp → [TX] CANCELLED(CONTENTION)
            └─ lỗi/timeout/breaker mở → release (cố gắng, bỏ qua lỗi) → [TX] CANCELLED(INVENTORY_UNAVAILABLE)
3. charge  ─┬─ SUCCEEDED → commit (có retry) → [TX] PAID
            ├─ DECLINED  → release → [TX] CANCELLED(PAYMENT_DECLINED)
            └─ lỗi/timeout/breaker mở → release → [TX] CANCELLED(PAYMENT_UNAVAILABLE)
```

- Mỗi lần đổi trạng thái đơn là một transaction ngắn của monolith; **không giữ transaction DB trong lúc gọi mạng**.
- Phản hồi checkout vẫn là `200` kèm trạng thái từng đơn như giai đoạn 2. Inventory chậm/chết làm đơn bị huỷ với lý do `INVENTORY_UNAVAILABLE` và trả về **nhanh** khi breaker mở; không trả `503` cho cả checkout (mỗi đơn độc lập, theo mục 6.3.1 của thiết kế tổng).
- Giỏ hàng: chỉ xoá sản phẩm của đơn `PAID`, như hiện tại.

**Các điểm mất nhất quán được biết trước (ghi vào journal, không vá):**

| # | Tình huống | Kết quả |
|---|---|---|
| M1 | Payment đã thu tiền nhưng response quá timeout | Payment `SUCCEEDED`, đơn `CANCELLED(PAYMENT_UNAVAILABLE)`, hàng đã trả kho → **khách mất tiền, không có hàng** |
| M2 | Thu tiền xong, gọi commit thất bại sau hết số lần retry | Đơn `PAID` nhưng hàng kẹt ở `reserved` mãi (chưa có TTL) |
| M3 | Release thất bại sau khi huỷ đơn | Hàng kẹt ở `reserved` |
| M4 | Monolith chết giữa bước 2 và 3 | Đơn kẹt `PENDING`/`RESERVED`, hàng kẹt |

M1 bắt buộc có **test tự động** tái hiện (stub Payment trả chậm hơn timeout) và **script demo** trên Compose. M2–M4 ít nhất được mô tả trong journal; có test thì tốt.

### 6.6 Resilience4j (ở monolith, cho lời gọi sang inventory và payment)

| Lời gọi | Timeout | Circuit breaker | Bulkhead | Retry |
|---|---|---|---|---|
| reserve | có | có | có | có (idempotent theo `orderId`) |
| commit / release | có | có | có | có (idempotent) |
| charge | có | có | có | **không** |

- Timeout đặt ở **HTTP client** (connect + read timeout của `RestClient`) thay vì `TimeLimiter`, vì lời gọi là đồng bộ *(quyết định của người viết)*.
- Một breaker và một bulkhead riêng cho mỗi service đích (inventory, payment). Thứ tự bọc: `Retry(CircuitBreaker(Bulkhead(gọi HTTP)))`. Retry không thử lại khi breaker từ chối.
- Giá trị khởi điểm *(của người viết, chỉnh sau khi đo)*: timeout đọc 2 s; breaker mở khi ≥ 50% lỗi hoặc chậm trong 20 lời gọi gần nhất, mở 10 s; bulkhead 20 lời gọi đồng thời; retry 3 lần, chờ 100 ms. Tất cả nằm trong `application.yml`.
- Có **ba công tắc cấu hình độc lập** để chạy thang đo K5 (6.13): (1) timeout HTTP, có thể đặt về "không giới hạn" như một client chưa cấu hình gì; (2) bật/tắt Resilience4j (breaker, bulkhead, retry); (3) virtual threads (`spring.threads.virtual.enabled`). Công tắc là biến môi trường để script đổi được mà không build lại. Gateway có các công tắc tương ứng (timeout route, breaker route inventory, virtual threads) để cả hai app cùng chạy một mức.
- Trạng thái breaker xem được qua actuator (`/actuator/circuitbreakers` hoặc tương đương).
- Inventory-service gọi Catalog: chỉ timeout, không cần breaker *(quyết định của người viết)*.

### 6.7 Bảo mật

- Keycloak realm thêm vai trò realm `service` và hai **confidential client** bật service account: `marketplace-monolith` (gọi inventory, payment) và `marketplace-inventory` (gọi monolith). Mỗi client được gán vai trò `service`. Secret là giá trị dev trong `keycloak/marketplace-realm.json`, ghi chú chỉ dùng cục bộ.
- Bên gọi dùng OAuth2 client của Spring Security (client credentials) gắn vào `RestClient`: tự lấy, cache và làm mới token.
- Mỗi service là resource server, kiểm tra JWT như monolith hiện nay. `/internal/**` yêu cầu `hasRole("service")`; endpoint công khai giữ quy tắc vai trò hiện có.
- Dữ liệu về người mua (`buyerId`) đi trong body lời gọi nội bộ, không lấy từ token.
- Code bảo mật/lỗi dùng chung (chuyển vai trò Keycloak, ProblemDetail cho 401/403, xử lý lỗi API) được đặt vào **một module thư viện nhỏ** dùng chung giữa monolith và hai service *(quyết định của người viết)*. Module này chỉ chứa hạ tầng, **không chứa DTO nghiệp vụ**, nên không mâu thuẫn với mục 4.4. Nếu người lập kế hoạch thấy chép lại ít hơn thì có thể chép, ghi lý do.

### 6.8 Docker Compose

- Postgres: script khởi tạo (mount vào `/docker-entrypoint-initdb.d`) tạo database + user `inventory`, `payment`. Script chỉ chạy khi volume mới → README ghi rõ phải `docker compose down -v` khi nâng từ giai đoạn 2.
- Thêm service `gateway`, `inventory`, `payment`; đổi `app` thành monolith ở cổng 8090; `web` trỏ sang gateway.
- **Profile `chaos`:** thêm `toxiproxy` với hai proxy, `inventory` và `payment`. Khi chạy chế độ chaos, **mọi bên gọi** inventory/payment đều đi qua Toxiproxy: monolith gọi inventory/payment và gateway gọi inventory (route `/api/inventory/**`), vì một Inventory chậm thật thì chậm với mọi bên gọi; chế độ mặc định không chạy Toxiproxy và gọi thẳng. Cơ chế chuyển (biến môi trường nội suy trong `compose.yaml` hay file `compose.chaos.yaml` ghi đè) để người lập kế hoạch chọn, miễn là **một lệnh** bật được chế độ chaos và được ghi trong README.

### 6.9 Web

- `MARKETPLACE_API_URL` trỏ sang gateway; không đổi code gọi API.
- Trang sản phẩm của người bán: tồn kho 404 hiện là "đang tạo" → đổi thành "chưa đặt tồn kho" kèm ô nhập, vì với hướng A dòng tồn kho chỉ xuất hiện khi người bán đặt lần đầu.
- `OrderLabels` thêm nhãn cho `INVENTORY_UNAVAILABLE` ("Kho hàng tạm thời không phản hồi, vui lòng thử lại") và `PAYMENT_UNAVAILABLE` ("Thanh toán tạm thời không phản hồi").

### 6.10 Script và CI

- `scripts/lib.sh`: `set_stock` không còn chờ `GET /api/inventory` thành công trước khi PUT (dòng tồn kho không tự xuất hiện nữa).
- `scripts/smoke.sh` thêm kiểm tra: `/internal/...` qua gateway → 404; token buyer gọi thẳng `/internal/reservations` của inventory-service → 403.
- `scripts/k5-slow-inventory.sh` + script k6: tải trộn khoảng 70% xem sản phẩm, 20% checkout, 10% xem tồn kho qua gateway; ba pha 60 s (bình thường → Toxiproxy +5 s vào inventory → gỡ). Ghi p95 và tỉ lệ lỗi riêng cho từng loại request, tỉ lệ đơn `INVENTORY_UNAVAILABLE`, trạng thái các breaker (monolith và gateway) theo thời gian. Chạy lần lượt các mức ở 6.13. "Xem sản phẩm" là `GET /api/products...` (monolith, không chạm inventory); "xem tồn kho" là `GET /api/inventory/{id}` qua gateway. Độ trễ áp lên **cả hai đường** vào inventory (người làm dự án chọn, xem 6.8).
- `scripts/demo-payment-timeout.sh`: bật độ trễ trên proxy payment lớn hơn timeout, checkout một đơn, in ra trạng thái đơn (`CANCELLED`) cạnh bản ghi thanh toán (`SUCCEEDED`) để thấy M1. Đọc bản ghi thanh toán bằng `psql` trong container postgres (chỉ cho demo).
- Chạy lại `checkout-baseline.js` qua gateway để so độ trễ checkout với giai đoạn 2 (p50 15,6 ms, p95 27,6 ms, p99 128,5 ms, ≈ 645 checkout/giây).
- CI: `./mvnw verify` build cả các module mới; job `compose-smoke` giữ nguyên lệnh (chế độ mặc định). Dockerfile đã nhận `MODULE`, chỉ cần thêm các `pom.xml` mới vào bước tải dependency.

### 6.11 Kiểm thử

- inventory-service, payment-service: chuyển các test hiện có (`InventoryServiceTests`, `InventoryApiTests`, `PaymentServiceTests`, phần chống bán vượt của `ConcurrentCheckoutTests`) sang, chạy với Postgres thật (Testcontainers). Thêm test: `/internal/**` từ chối buyer/seller; reserve gọi hai lần cùng `orderId` không giữ hàng hai lần; PUT tạo dòng tồn kho khi chưa có và từ chối người không phải chủ shop (Catalog được stub).
- monolith: test checkout với inventory/payment được stub bằng HTTP server giả (WireMock hoặc tương đương, xác minh hỗ trợ Boot 4), bao gồm: các nhánh ở 6.5; breaker mở sau chuỗi lỗi và trả nhanh; retry reserve/commit nhưng **không** retry charge; **M1**.
- Test K3 đang tắt (`@Disabled`) đi theo nơi tái hiện được nó, vẫn tắt, chờ giai đoạn 5.
- `ModularityTests` vẫn chạy cho monolith.

### 6.12 Tài liệu

- **ADR-002 — Ranh giới service và giao tiếp đồng bộ:** tách Inventory/Payment trước; database-per-service trong một container Postgres; không Eureka/Config Server; Gateway là module riêng, làm gì/không làm gì; client credentials cho gọi nội bộ; hợp đồng do bên gọi giữ, không module DTO chung.
- **Journal giai đoạn 3** (`docs/journal/phase-3-...md`): bảng thang đo K5 (6.13) kèm giải thích vì sao mỗi mức khác mức trước; so sánh độ trễ checkout với giai đoạn 2; M1–M4 kèm cách tái hiện; virtual threads thay đổi bản chất lỗi dây chuyền như thế nào (mức 4 so với mức 3).
- README: sơ đồ mới, cổng mới, cách bật chaos, ghi chú `down -v` khi nâng cấp; cập nhật dòng "Trạng thái".
- Thiết kế tổng mục 9: cập nhật tiến độ, bảng K1–K6 (K5 đạt), các khoản nợ đã trả (Compose profiles) và nợ mới (M1–M4 chờ giai đoạn 4).

### 6.13 Thang đo K5: thread thường → Resilience4j → virtual threads

*(Người làm dự án chọn: giữ thread thường làm mặc định ở giai đoạn 3, đo từng mức tăng dần.)* Cùng một tải k6, cùng độ trễ +5 s vào inventory trên mọi đường, chỉ đổi cấu hình của **monolith và gateway** (cả hai cùng mức):

| Mức | Thread | Timeout HTTP | Resilience4j / breaker gateway | Kỳ vọng ở pha Inventory chậm |
|---|---|---|---|---|
| 1 | thường (Tomcat 200) | không giới hạn | tắt | checkout và xem tồn kho chiếm hết thread (ở gateway, monolith hoặc cả hai) → **xem sản phẩm cũng treo** (lỗi dây chuyền); ghi lại app nào hết thread trước |
| 2 | thường | 2 s | tắt | mỗi thread chỉ bị giữ 2 s → cần tải lớn hơn mới treo; checkout vẫn chờ 2 s |
| 3 | thường | 2 s | bật | bulkhead + breaker giữ thread cho phần còn lại; xem sản phẩm gần baseline; checkout và xem tồn kho trả nhanh khi breaker mở |
| 4 | **virtual** | 2 s | bật | không còn trần 200 thread; ghi lại khác biệt so với mức 3 |

- Mức tải k6 (số VU, tốc độ request) do người triển khai chỉnh **sao cho mức 1 thấy rõ lỗi dây chuyền**, rồi giữ nguyên tải đó cho mọi mức. Mức tải và cách chọn ghi trung thực vào journal. Không đạt được lỗi dây chuyền rõ ở mức 1 thì báo lại, không tự đổi tiêu chí.
- Có thể đo thêm "virtual + tắt Resilience4j" để thấy virtual threads tự nó che lỗi dây chuyền đến đâu; nên có nếu chi phí nhỏ.
- **Mặc định sau giai đoạn 3 vẫn là mức 3** (thread thường). Mức 4 chỉ là phép đo; bật virtual threads làm mặc định và đo dưới tải flash sale là việc của giai đoạn 5.
- Script chạy được từng mức riêng (`scripts/k5-slow-inventory.sh <mức>`) và in bảng tóm tắt.

## 7. Tiêu chí hoàn thành

1. `docker compose up --build` chạy gateway, monolith, inventory-service, payment-service, web, postgres, keycloak; `seed-demo.sh` và `smoke.sh` xanh, cả trong CI.
2. Người bán đặt tồn kho cho sản phẩm mới qua web; người mua checkout được qua web như giai đoạn 2.
3. Endpoint nội bộ không gọi được từ ngoài gateway và không gọi được bằng token người dùng.
4. K5: trong pha Inventory chậm, p95 xem sản phẩm gần baseline, checkout và xem tồn kho trả nhanh khi breaker mở; sau khi gỡ độ trễ, checkout thành công trở lại mà không khởi động lại gì. Có bảng thang đo K5 đủ các mức ở 6.13, trong đó mức 1 cho thấy rõ trang xem sản phẩm bị kéo chậm.
5. M1 tái hiện được bằng test tự động và bằng script.
6. ADR-002, journal giai đoạn 3, README và mục 9 của thiết kế tổng đã cập nhật.

## 8. Để lại cho người lập kế hoạch

- Phiên bản Spring Cloud, Resilience4j (starter Spring Cloud CircuitBreaker hay starter Resilience4j trực tiếp), springdoc, WireMock, image Toxiproxy.
- Tên package của các module mới, tên field DTO nội bộ, dạng ProblemDetail của lỗi nội bộ.
- Cơ chế bật chế độ chaos trong Compose (6.8).
- Xử lý `ProductCreated` không còn listener (6.4).
- Chép hay dùng module thư viện cho code bảo mật chung (6.7).
- Thứ tự task: nên tách Payment trước (đơn giản, không phụ thuộc Catalog), rồi Inventory, rồi Gateway, rồi Resilience4j và K5.
