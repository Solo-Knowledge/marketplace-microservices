# Thiết kế: Sàn TMĐT nhiều người bán — dự án portfolio microservice & hệ phân tán bằng Java

- Ngày: 2026-12-08
- Trạng thái: chờ duyệt

## 1. Mục đích và lý do

Dự án phục vụ một mục đích, **portfolio**: có một repo công khai thể hiện năng lực thiết kế hệ phân tán, đọc là hiểu, chạy được, có số liệu chứng minh.

Thời gian: khoảng 4–5 giờ/ngày (~30 giờ/tuần). Lộ trình đầy đủ 8 giai đoạn, ước tính 5–6 tháng.

Điểm khác biệt khi đưa vào portfolio không phải là "có nhiều service" mà là **câu chuyện tiến hoá có lý do**: bắt đầu từ monolith, tách service khi cần, gặp vấn đề phân tán thật, giải quyết, ghi lại quyết định (ADR) và đo được kết quả.

## 2. Bài toán nghiệp vụ

Một sàn thương mại điện tử **nhiều người bán**:

- **Người mua** xem sản phẩm, cho vào giỏ hàng (có thể chứa sản phẩm của nhiều shop) và checkout.
- **Hệ thống** tạo **một đơn độc lập cho mỗi shop**; với từng đơn: giữ hàng trong kho, thu tiền, tạo vận đơn (chi tiết ở 6.3.1).
- **Người bán** quản lý sản phẩm, tồn kho và xác nhận đã chuẩn bị hàng cho đơn của shop mình.

### Các kịch bản lỗi phải xử lý (có chủ đích, đây là "phần trình diễn")

| # | Kịch bản | Kỳ vọng |
|---|----------|---------|
| K1 | Thanh toán thất bại sau khi đã giữ hàng | Hàng được trả lại kho, đơn chuyển trạng thái huỷ |
| K2 | Flash sale: 1.000 người cùng mua 10 sản phẩm | Bán đúng 10, không bán vượt, không bán thiếu |
| K3 | Người dùng bấm "Thanh toán" hai lần / client retry | Chỉ trừ tiền một lần |
| K4 | Payment service chết | Order service vẫn nhận đơn; đơn được xử lý tiếp khi Payment sống lại |
| K5 | Một service chậm bất thường | Không gây lỗi dây chuyền toàn hệ thống |
| K6 | Message bị gửi trùng hoặc đến sai thứ tự | Kết quả cuối vẫn đúng |

## 3. Mục tiêu, phi mục tiêu, phản mục tiêu

**Mục tiêu**
- Thể hiện bằng code chạy được các pattern: Saga, Transactional Outbox, idempotent consumer, circuit breaker, CQRS, database-per-service, API Gateway, distributed tracing.
- Mỗi giai đoạn kết thúc ở trạng thái **chạy được, có test, có tài liệu** — dừng ở đâu cũng có giá trị portfolio.
- Có số liệu đo (load test, trace, dashboard) cho các kịch bản K1–K6.

**Phi mục tiêu** (không làm, có thể thêm sau)
- Đánh giá/bình luận, khuyến mãi phức tạp, tìm kiếm nâng cao, chat, gợi ý sản phẩm.
- Tích hợp cổng thanh toán hay đơn vị vận chuyển thật (dùng giả lập).
- Frontend đầy đủ (xem mục 6.8).
- Triển khai production trên cloud trả phí.

**Phản mục tiêu** (nếu xảy ra thì dự án thất bại dù code vẫn chạy)
- Dùng pattern mà không giải thích được vì sao cần — "microservice vì là microservice".
- Repo chỉ chạy được trên máy tác giả (phải `docker compose up` / một lệnh là chạy).
- Sao chép template/tutorial nguyên khối, không có quyết định thiết kế của riêng dự án.
- Hạ tầng phình to đến mức mất phần lớn thời gian vận hành thay vì xây các kịch bản K1–K6.

## 4. Ràng buộc

- Mỗi giai đoạn chỉ đưa vào **một nhóm công nghệ chính** để phạm vi đủ nhỏ, luôn kết thúc ở trạng thái chạy được.
- Chạy trên máy cá nhân (WSL2, ~15 GB RAM, 16 nhân) → toàn bộ hạ tầng chạy bằng Docker Compose, giai đoạn 8 dùng Kubernetes cục bộ (k3d). *(Quyết định của người viết)* Để vừa RAM:
  - **Một container PostgreSQL**, mỗi service một **database + user riêng**, không service nào được đọc database của service khác. Vẫn giữ đúng nguyên tắc database-per-service về mặt logic; ghi thành ADR.
  - Dùng **Compose profiles** (`core`, `observability`, `chaos`) để không phải bật mọi thứ cùng lúc; `docker compose --profile all up` vẫn chạy được toàn bộ.
  - Giới hạn heap JVM cho từng service (ví dụ `-XX:MaxRAMPercentage`).
- Không có chi phí cloud.
- Repo công khai trên GitHub → không commit secret.

## 5. Các hướng tiếp cận đã cân nhắc

| Hướng | Mô tả | Đánh đổi |
|-------|-------|----------|
| **1. Modular monolith → tách dần** *(đã chọn)* | Một app Spring Boot chia module rõ ràng, sau đó tách từng module thành service | Bắt đầu trong môi trường đơn giản; mỗi vấn đề phân tán xuất hiện có lý do; câu chuyện portfolio mạnh. Đổi lại: đến giai đoạn 3 mới có microservice, phải viết lại một phần khi tách |
| 2. Microservice ngay từ đầu | Dựng toàn bộ Spring Cloud, Kafka, 6–7 service từ tuần 1 | Nhanh có kiến trúc "trông đầy đủ" nhưng đưa vào quá nhiều thứ cùng lúc, khó debug, dùng pattern trước khi có lý do |
| 3. Bắt đầu 2 service rồi mở rộng | Order + Inventory gọi REST, mỗi giai đoạn thêm một service | Gặp vấn đề phân tán sớm hơn, nhưng gánh chi phí vận hành từ sớm và không có điểm so sánh với monolith |

**Lựa chọn: Hướng 1**, do người làm dự án chọn. Lý do: tạo câu chuyện tiến hoá có số liệu cho portfolio.

## 6. Kiến trúc và công nghệ

> Các lựa chọn trong mục này là **đề xuất của người viết thiết kế**, không phải do người làm dự án quyết định; có thể thay đổi.

### 6.1 Ngôn ngữ và framework
- **Java 25 (LTS)** — dùng record, sealed interface, pattern matching. Virtual threads chưa bật mặc định: giai đoạn 3 đo K5 với thread thường trước (có thêm một phép đo với virtual threads), giai đoạn 5 mới bật làm mặc định và đo dưới tải.
- **Spring Boot 4.1.x**, **Spring Cloud 2025.1.x (≥ 2025.1.2)** — theo bảng tương thích của Spring Cloud, 2025.1.x hỗ trợ Boot 4.1 từ bản 2025.1.2. Phải xác minh lại trên start.spring.io khi khởi tạo; nếu không khớp thì lùi về Boot 4.0.x.
- **Maven**, repo dạng **monorepo multi-module** (một repo chứa tất cả service + module dùng chung tối thiểu). Lý do: Maven phổ biến trong hệ sinh thái Spring; monorepo dễ đọc cho người xem portfolio.
- **Spring Modulith** cho giai đoạn monolith — kiểm tra ranh giới module bằng test, và có cơ chế event nội bộ giống với event phân tán sau này.

### 6.2 Các bounded context / service đích

| Service | Trách nhiệm chính | Dữ liệu |
|---------|-------------------|---------|
| Catalog | Sản phẩm, shop, giá | PostgreSQL |
| Cart | Giỏ hàng | Redis |
| Order | Đơn cha, đơn con theo shop, điều phối Saga | PostgreSQL |
| Inventory | Tồn kho, giữ hàng (reservation) | PostgreSQL (+ Redis cho flash sale) |
| Payment | Thanh toán giả lập, idempotency | PostgreSQL |
| Shipping | Vận đơn giả lập theo đơn con | PostgreSQL |
| Notification | Gửi thông báo (log/email giả lập) | không/ít |
| Order Query | Read model lịch sử đơn (CQRS) | PostgreSQL hoặc Elasticsearch/OpenSearch — chốt ở giai đoạn 7 |

Hạ tầng chung: **API Gateway** (Spring Cloud Gateway), **Keycloak** (OAuth2/OIDC), **Kafka** (chế độ KRaft), **PostgreSQL**, **Redis**.

Không dùng Eureka/Config Server: trong Docker Compose dùng DNS của Compose, trên Kubernetes dùng Service DNS và ConfigMap. Ghi lý do thành ADR.

### 6.3 Luồng checkout (đích ở giai đoạn 4)
Saga **dạng điều phối (orchestration)** đặt trong Order service, chạy **riêng cho từng đơn (mỗi shop một đơn)**:

```
Order: tạo đơn (PENDING) ──► Inventory: giữ hàng
    ├─ thất bại ──► Order: CANCELLED
    └─ thành công (RESERVED) ──► Payment: thu tiền
          ├─ thất bại / hết TTL ──► Inventory: trả hàng ──► Order: CANCELLED
          └─ thành công ──► Order: PAID ──► người bán xác nhận ──► SELLER_CONFIRMED
                                              └─► (event) Shipping, Notification
```

Giao tiếp giữa các bước qua Kafka, phát message bằng **Transactional Outbox**, consumer **idempotent**. Shipping và Notification nghe event theo kiểu **choreography** — để repo minh hoạ cả hai kiểu và có ADR so sánh.

### 6.3.1 Quy tắc nghiệp vụ của checkout

**Đơn nhiều shop — mỗi shop là một đơn độc lập** *(người làm dự án chọn, lý do: giữ nghiệp vụ đơn giản khi mới bắt đầu)*:
- Một lần checkout giỏ hàng nhiều shop tạo ra **N đơn độc lập, mỗi shop một đơn**. Các đơn chỉ chung một `checkoutId` để người mua xem gộp; ngoài ra không ràng buộc nhau.
- **Mỗi đơn chạy Saga riêng và thanh toán riêng.** Shop A hết hàng thì chỉ đơn của shop A bị huỷ; đơn của shop B vẫn đi tiếp.
- Phản hồi checkout trả về trạng thái từng đơn, để người mua biết đơn nào thành công.

**Xác nhận của người bán** *(quyết định của người viết, để giữ đơn giản)*: chỉ xảy ra **sau khi đã thanh toán** và chỉ có nghĩa "đã chuẩn bị hàng" → kích hoạt Shipping. Người bán **không từ chối đơn** trong phạm vi dự án, nên không cần luồng hoàn tiền. Hoàn tiền/từ chối đơn là ứng viên mở rộng sau giai đoạn 8.

Vòng đời một đơn: `PENDING → RESERVED → PAID → SELLER_CONFIRMED → SHIPPING → DELIVERED`, hoặc `CANCELLED` nếu giữ hàng thất bại, thanh toán thất bại, hay reservation hết hạn.

**Giữ hàng có thời hạn** *(quyết định của người viết)*: mỗi lần giữ hàng có TTL (mặc định 15 phút, cấu hình được). Một job định kỳ giải phóng các reservation hết hạn và Saga huỷ đơn tương ứng. Với K4: Order vẫn nhận đơn khi Payment chết; nếu Payment sống lại trong TTL thì đơn được xử lý tiếp, quá TTL thì đơn bị huỷ và hàng được trả về kho — nhờ vậy K2 (không bán thiếu) và K4 không mâu thuẫn.

**Flash sale** *(quyết định của người viết)*: đi qua **cùng luồng Saga** với checkout thường, không làm đường tắt riêng. Redis đóng vai trò **cổng chặn** (giảm bộ đếm nguyên tử trước khi tạo đơn) để cắt bớt tải; **PostgreSQL vẫn là nguồn sự thật** về tồn kho. Khi reservation bị huỷ/hết hạn, bộ đếm Redis được cộng lại. Tiêu chí K2: **đúng 10 đơn được thanh toán thành công, không hơn**; lượng còn lại bị từ chối rõ ràng.

### 6.3.2 Thiết kế event để dựng lại read model *(quyết định của người viết)*
Ngay từ giai đoạn 4, event nghiệp vụ của Order mang **đầy đủ trạng thái cần cho phía đọc** (event-carried state transfer), không chỉ ID. Topic dùng cho read model đặt retention vô hạn (hoặc compaction theo khoá đơn hàng) để giai đoạn 7 có thể replay từ Kafka.

### 6.4 Kiểm thử
- JUnit 5, AssertJ, **Testcontainers** (Postgres, Kafka, Redis thật trong test).
- Spring Modulith test cho ranh giới module.
- Contract test giữa service (Spring Cloud Contract hoặc Pact — chốt ở giai đoạn 8).
- Load test bằng **k6** cho K2, K3.
- Chaos đơn giản: tắt container, **Toxiproxy** để gây chậm mạng cho K4, K5.

### 6.5 Observability
Micrometer + **OpenTelemetry** → stack Grafana (Prometheus/Tempo/Loki, có thể dùng image `grafana/otel-lgtm` cho gọn). Correlation ID xuyên suốt request và message.

### 6.6 Triển khai
- Giai đoạn 1–7: Docker Compose, một lệnh để chạy toàn bộ.
- Giai đoạn 8: Kubernetes cục bộ (k3d), Helm chart, readiness/liveness probe, HPA.
- CI: GitHub Actions (build, test, build image) từ giai đoạn 1.

### 6.7 Tài liệu trong repo
- `README.md`: giới thiệu, sơ đồ kiến trúc, cách chạy, link demo.
- `docs/adr/`: mỗi quyết định kiến trúc quan trọng một ADR.
- `docs/journal/` hoặc mục "Tiến hoá" trong README: mỗi giai đoạn một bài ngắn — vấn đề gặp phải, cách giải, số liệu trước/sau.
- Sơ đồ C4 (context, container) cập nhật theo từng giai đoạn.

### 6.8 Giao diện demo
Không làm frontend đầy đủ. "Bộ demo" gồm: Swagger/OpenAPI qua Gateway, collection HTTP (Bruno hoặc file `.http`), script kịch bản K1–K6, dashboard Grafana.

**Đã làm (trước giai đoạn 3):** giao diện web cho **người mua và người bán** — app Spring Boot riêng `web` (Thymeleaf + HTMX, cổng 8081), đăng nhập Keycloak phía server và gọi API bằng token của người dùng. Xem [thiết kế web UI](2026-12-08-web-ui-buyer-seller-design.md). Giao diện admin/monitor hệ thống vẫn để sau, cùng giai đoạn 5–6.

## 7. Lộ trình 8 giai đoạn

Thời lượng ước tính với ~30 giờ/tuần. Mỗi giai đoạn có: **công nghệ**, **xây gì**, **tiêu chí hoàn thành**.

### Giai đoạn 1 — Nền tảng dự án & module Catalog (2–3 tuần)
- **Công nghệ:** Maven, Spring Boot, Spring Web, Spring Data JPA, Flyway, Bean Validation, xử lý lỗi (ProblemDetail), test với JUnit + Testcontainers.
- **Xây:** module **Catalog** (shop, sản phẩm) — CRUD, phân trang, validation; Docker Compose với PostgreSQL; GitHub Actions chạy test.
- **Hoàn thành khi:** `docker compose up` chạy app + DB; API Catalog có test tích hợp với Postgres thật; CI xanh.

### Giai đoạn 2 — Modular monolith hoàn chỉnh (3 tuần)
- **Công nghệ:** Spring Modulith, domain event nội bộ, transaction trong JPA, optimistic locking, Spring Security + OAuth2 Resource Server với Keycloak.
- **Xây:** thêm module Cart, Order (checkout tạo một đơn cho mỗi shop), Inventory (giữ hàng), Payment (giả lập); luồng checkout end-to-end trong **một DB** (mỗi đơn một transaction); phân quyền người mua/người bán.
- **Hoàn thành khi:** checkout chạy end-to-end; test Modulith xác nhận ranh giới module; đo baseline (độ trễ checkout, throughput) bằng k6 làm mốc so sánh; ADR-001 "Vì sao bắt đầu bằng modular monolith".

### Giai đoạn 3 — Tách service đầu tiên & giao tiếp đồng bộ (3 tuần)
- **Công nghệ:** database-per-service, REST client (RestClient / HTTP interface), Spring Cloud Gateway, Resilience4j (timeout, retry, circuit breaker, bulkhead), health check.
- **Xây:** tách **Inventory** và **Payment** thành service riêng với DB riêng; Gateway làm cửa vào duy nhất; checkout gọi REST đồng bộ.
- **Hoàn thành khi:** chạy được kịch bản **K5** (Toxiproxy làm chậm Inventory → circuit breaker mở, hệ thống không sập); quan sát và ghi lại vấn đề **mất nhất quán** khi Payment lỗi giữa chừng — đây là "nỗi đau" dẫn tới giai đoạn 4; ADR về ranh giới service.

### Giai đoạn 4 — Event-driven & Saga (3–4 tuần) ⭐ mốc "đủ để đưa vào portfolio"
- **Công nghệ:** Kafka (topic, partition, consumer group, offset), Spring for Apache Kafka, Transactional Outbox, idempotent consumer, Saga orchestration vs choreography, dead-letter topic.
- **Xây:** checkout chuyển sang Saga bất đồng bộ qua Kafka; outbox trong Order/Inventory/Payment; tách **Order** thành service; thêm **Shipping** và **Notification** nghe event.
- **Hoàn thành khi:** chạy được **K1**, **K4**, **K6** bằng script; README có sơ đồ Saga + mô tả các kịch bản lỗi; ADR về outbox và orchestration vs choreography.

### Giai đoạn 5 — Đồng thời & tải cao (3 tuần)
- **Công nghệ:** race condition, pessimistic vs optimistic locking, Redis (atomic operation, Lua script), idempotency key, rate limiting, virtual threads dưới tải.
- **Xây:** chức năng **flash sale** trong Inventory; idempotency key cho Payment API; rate limit ở Gateway; **Cart** chuyển sang service riêng dùng Redis; tách **Catalog** — phần cuối cùng còn lại của monolith — thành service riêng. Từ đây hệ thống hoàn toàn là microservice (quyết định của người viết).
- **Hoàn thành khi:** **K2** và **K3** pass dưới load test k6, có bảng so sánh các chiến lược khoá (độ đúng + throughput); bài journal có số liệu.

### Giai đoạn 6 — Observability & chịu lỗi (2–3 tuần)
- **Công nghệ:** OpenTelemetry, distributed tracing qua HTTP và Kafka, metrics (RED/USE), structured logging, SLO cơ bản.
- **Xây:** stack Grafana; dashboard cho checkout và Saga; trace xuyên suốt từ Gateway qua Kafka tới Shipping; bộ script chaos chạy lại K1–K6 kèm quan sát.
- **Hoàn thành khi:** mở một trace là thấy toàn bộ hành trình một đơn hàng; dashboard thể hiện được K4/K5 khi xảy ra; ảnh chụp đưa vào README.

### Giai đoạn 7 — CQRS & read model (3 tuần)
- **Công nghệ:** CQRS, projection từ event, eventual consistency phía đọc, rebuild read model.
- **Xây:** **Order Query** service — lịch sử đơn cho người mua, dashboard đơn cho người bán, dựng từ event Kafka; khả năng replay để dựng lại read model.
- **Hoàn thành khi:** truy vấn đơn không chạm vào DB của Order service; xoá read model và dựng lại được từ event; ADR chọn kho lưu read model.

### Giai đoạn 8 — Kubernetes, contract test & hoàn thiện portfolio (3 tuần)
- **Công nghệ:** Kubernetes (Deployment, Service, ConfigMap, Secret, probe, HPA), Helm, contract testing, build image (Buildpacks hoặc Jib).
- **Xây:** Helm chart cho toàn hệ thống chạy trên k3d; contract test giữa các service; CI build và đẩy image; hoàn thiện README, sơ đồ C4, video/GIF demo.
- **Hoàn thành khi:** một lệnh dựng toàn bộ hệ thống trên k3d; HPA scale Inventory khi chạy flash sale; README đủ để người lạ hiểu và chạy trong 10 phút.

**Tổng:** khoảng 22–25 tuần (5–6 tháng).

## 8. Để lại cho người triển khai / lập kế hoạch
- Chốt phiên bản cụ thể (Spring Boot 4.1.x patch, Testcontainers, Kafka image) khi khởi tạo.
- Tên package, cấu trúc thư mục chi tiết, quy ước đặt tên topic Kafka.
- Mô hình dữ liệu chi tiết của từng service.
- Kế hoạch chi tiết (task-level) chỉ viết cho **giai đoạn đang làm**; các giai đoạn sau giữ ở mức roadmap và điều chỉnh dựa trên kết quả thực tế.

## 9. Tiến độ triển khai

Cập nhật ngày 2026-12-08, trên nhánh `phase3-split-services` (chờ merge vào `main`). **Đã xong 3/8 giai đoạn.**

| Giai đoạn | Trạng thái | Ghi chú |
|---|---|---|
| 1. Nền tảng & Catalog | ✅ Hoàn thành | |
| 2. Modular monolith hoàn chỉnh | ✅ Hoàn thành | CI xanh trên `main` |
| Giao diện web buyer/seller | ✅ Hoàn thành | Module `web`, [thiết kế](2026-12-08-web-ui-buyer-seller-design.md); admin/monitor để sau |
| 3. Tách service đầu tiên & giao tiếp đồng bộ | ✅ Hoàn thành | [Thiết kế](2026-12-08-giai-doan-3-tach-service-design.md), [ADR-002](../../adr/0002-service-boundaries-and-sync-calls.md), [journal](../../journal/phase-3-service-split.md) |
| 4. Event-driven & Saga ⭐ | ⬜ Tiếp theo | Mốc "đủ để đưa vào portfolio"; giải M1–M4 |
| 5. Đồng thời & tải cao | ⬜ Chưa bắt đầu | |
| 6. Observability & chịu lỗi | ⬜ Chưa bắt đầu | |
| 7. CQRS & read model | ⬜ Chưa bắt đầu | |
| 8. Kubernetes, contract test & hoàn thiện | ⬜ Chưa bắt đầu | |

### Tiêu chí hoàn thành giai đoạn 2

| Tiêu chí | Kết quả |
|---|---|
| Checkout chạy end-to-end | Đạt: `scripts/smoke.sh`, chạy cả trong CI |
| Test Modulith xác nhận ranh giới module | Đạt: `ModularityTests` |
| Đo baseline bằng k6 | Đạt: p50 15,6 ms, p95 27,6 ms, p99 128,5 ms, ≈ 645 checkout/giây ([journal](../../journal/phase-2-modular-monolith.md)) |
| ADR-001 | Đạt: [ADR-001](../../adr/0001-start-with-modular-monolith.md) |

### Tiêu chí hoàn thành giai đoạn 3

| Tiêu chí | Kết quả |
|---|---|
| Inventory và Payment là service riêng, mỗi service một database | Đạt: `inventory-service`, `payment-service`; database `inventory`, `payment` trong cùng container PostgreSQL |
| Gateway là cửa vào duy nhất | Đạt: `gateway` (cổng 8080); `/internal/**` qua gateway trả 404, token người dùng gọi thẳng endpoint nội bộ nhận 403 (`smoke.sh` kiểm tra cả hai) |
| Checkout gọi REST đồng bộ, có timeout, circuit breaker, bulkhead, retry có chọn lọc | Đạt: charge không retry; test bằng WireMock (`CheckoutTests`, `ResilienceTests`) |
| K5: Inventory chậm thì hệ thống không sập | Đạt: xem sản phẩm p95 7 ms trong pha chậm (mức 3), so với 8,5 s ở mức 1; checkout `PAID` trở lại sau khi gỡ độ trễ mà không khởi động lại gì ([journal](../../journal/phase-3-service-split.md)) |
| Mất nhất quán được quan sát và ghi lại | Đạt: M1 tái hiện bằng `PaymentTimeoutTests` và `scripts/demo-payment-timeout.sh`; M2–M4 mô tả trong journal; trường hợp release đến trước reserve bị trễ quan sát được sau K5 và đã sửa |
| ADR về ranh giới service | Đạt: [ADR-002](../../adr/0002-service-boundaries-and-sync-calls.md) |
| Baseline qua gateway | Đo: p50 66,7 ms, p95 120,8 ms, p99 174,3 ms, ≈ 204 checkout/giây (giai đoạn 2: 15,6 / 27,6 / 128,5 ms, ≈ 645) |

### Kịch bản lỗi K1–K6

| # | Trạng thái | Hiện có | Còn thiếu | Giai đoạn đích |
|---|---|---|---|---|
| K1 | Một phần | Thanh toán bị từ chối thì monolith gọi inventory trả hàng rồi huỷ đơn; không có transaction chung, nên lỗi giữa chừng để lại dữ liệu lệch (M1–M4) | Saga có bù trừ, reservation TTL | 4 |
| K2 | Một phần | Không bán vượt: 10 người mua đồng thời, 3 đơn vị, đúng 3 đơn thành công | Flash sale quy mô lớn, cổng chặn Redis, load test | 5 |
| K3 | **Chưa đạt** | Hai checkout đồng thời của cùng người mua bị trừ tiền hai lần; có test tái hiện đang tắt | Idempotency key | 5 |
| K4 | Chưa làm | | | 4 |
| K5 | **Đạt** | Toxiproxy làm chậm inventory 5 s; thang đo 4 mức (+2 mức thêm) bằng `scripts/k5-slow-inventory.sh`; breaker và bulkhead giữ trang xem sản phẩm ở p95 7 ms | Dashboard theo thời gian thực | 3 (6 cho dashboard) |
| K6 | Chưa làm | Reserve, commit, release idempotent theo `orderId` | Kafka, consumer idempotent | 4 |

### Còn nợ so với thiết kế

- **Sơ đồ C4 (context, container)** theo mục 6.7 chưa có; README có sơ đồ container dạng mermaid.
- **Reservation TTL** (mục 6.3.1) chưa có. Từ giai đoạn 3 đã cần: hàng có thể kẹt ở `reserved` (M2–M4). Làm cùng Saga ở giai đoạn 4.
- **Trạng thái `SHIPPING`, `DELIVERED`** chưa có vì chưa có Shipping (giai đoạn 4).
- **Mất nhất quán M1–M4** (nợ mới, cố ý để lại cho giai đoạn 4): payment thu tiền nhưng trả lời quá hạn thì đơn bị huỷ mà tiền vẫn mất (M1); commit hoặc release thất bại thì hàng kẹt ở `reserved` (M2, M3; trường hợp release đến trước reserve bị trễ đã được chặn bằng `released_orders`, còn khe khi hai lời gọi chạy đồng thời); monolith chết giữa chừng thì đơn kẹt `PENDING`/`RESERVED` (M4). Chưa có công cụ dọn hàng kẹt.
- Gateway chưa có circuit breaker cho route monolith; checkout chờ tối đa 30 s trước khi nhận `504`, và giỏ từ ba shop trở lên khi inventory treo vẫn có thể vượt mức này (cần hạn chót cho cả lần checkout).
- Đã trả ở giai đoạn 3: **Compose profiles** (profile `chaos` cho Toxiproxy); lỗi tạo tồn kho từ `ProductCreated` chỉ được thử lại khi khởi động lại và bản ghi `event_publication` không được dọn (không còn listener: inventory tạo dòng tồn kho khi người bán đặt lần đầu).
- Các lỗi nhỏ còn lại của giai đoạn 2:
  - Xoá sản phẩm không xoá dòng tồn kho.
  - Dữ liệu từ giai đoạn 1 không có chủ shop thật và không có tồn kho.
  - Đổi số lượng trong giỏ khi đang checkout thì thay đổi bị mất.
  - Xác nhận đơn trả 403 hoặc 404, nên người bán đoán được ID đơn có tồn tại hay không.
  - Tạo shop báo mọi lỗi ràng buộc dữ liệu là "slug đã được dùng".
  - Lỗi bất ngờ ở một shop giữa chừng trả 500, phản hồi không cho biết các đơn đã thanh toán trước đó.
