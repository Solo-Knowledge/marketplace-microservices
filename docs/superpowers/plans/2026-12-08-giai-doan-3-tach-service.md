# Giai đoạn 3 — Tách Inventory, Payment và giao tiếp đồng bộ Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Tách `inventory` và `payment` khỏi monolith thành hai service có database riêng, đặt `gateway` làm cửa vào duy nhất, bảo vệ lời gọi đồng bộ bằng Resilience4j và đo K5 theo thang 4 mức.

**Architecture:** Monolith (catalog, cart, order) gọi `inventory-service` và `payment-service` qua REST (HTTP interface của Spring), danh tính service lấy bằng OAuth2 client credentials từ Keycloak (vai trò `service`). Checkout không còn transaction chung: mỗi bước đổi trạng thái đơn là một transaction ngắn, giữa các bước là lời gọi mạng. `gateway` (Spring Cloud Gateway Server Web MVC) định tuyến `/api/**`, không định tuyến `/internal/**`, có timeout và circuit breaker cho route inventory. Code hạ tầng dùng chung (ProblemDetail, chuyển vai trò Keycloak) nằm trong module thư viện `common`.

**Tech Stack:** Java 25, Spring Boot 4.1.3, Spring Cloud 2025.1.5 (Gateway Server Web MVC, CircuitBreaker Resilience4j), Resilience4j 2.4.0 (`resilience4j-spring-boot4`), springdoc-openapi 3.2.1, Spring Security OAuth2 Client + Resource Server, Keycloak 26.8, PostgreSQL 18, Flyway, Testcontainers, WireMock (`org.wiremock.integrations:wiremock-spring-boot` 4.4.3), Toxiproxy, k6.

**Spec:** `docs/superpowers/specs/2026-12-08-giai-doan-3-tach-service-design.md` (mọi mục); bối cảnh: `docs/superpowers/specs/2026-12-08-marketplace-microservices-design.md` mục 4, 6, 7.

## Global Constraints

- Giữ mọi ràng buộc của giai đoạn 1–2: Java 25, Maven Wrapper, Postgres thật qua Testcontainers, lỗi API luôn `application/problem+json`, ID `UUID`, người dùng định danh bằng claim `sub`, `docker compose up --build` là chạy.
- Một container PostgreSQL; mỗi service một database + user riêng (`marketplace`, `inventory`, `payment`). Không service nào đọc database của service khác.
- Không thêm Kafka, outbox, idempotency key cho Payment, reservation TTL, Redis, tracing, service discovery.
- Cổng: gateway **8080**, web 8081, inventory-service **8082**, payment-service **8083**, monolith **8090**, Keycloak 8180, Postgres 5432. Mọi script, file `.http`, README dùng **8080** (gateway).
- URL `/api/**` hiện có không đổi. Endpoint nội bộ nằm dưới `/internal/**`, chỉ vai trò `service` (`ROLE_SERVICE`) gọi được; buyer/seller có token hợp lệ vẫn nhận **403**; qua gateway là **404**.
- Gọi giữa service đi thẳng (DNS của Compose), **không** qua gateway.
- Bên gọi tự định nghĩa HTTP interface + DTO chỉ gồm field nó dùng; **không** có module DTO nghiệp vụ dùng chung. Module `common` chỉ chứa hạ tầng.
- Secret client Keycloak là giá trị dev (`monolith-dev-secret`, `inventory-dev-secret`), ghi chú "local development only"; ghi đè được bằng biến môi trường.
- Mặc định sau giai đoạn này: **thread thường** (không bật virtual threads), Resilience4j bật, timeout đọc 2 s.
- Giá trị Resilience4j khởi điểm (spec 6.6): breaker mở khi ≥ 50% lỗi/chậm trong 20 lời gọi gần nhất (`slow-call-duration-threshold` 2 s), mở 10 s; bulkhead 20 lời gọi đồng thời, `max-wait-duration` 0; retry 3 lần, chờ 100 ms. **Charge không bao giờ retry.**
- Lý do huỷ mới: `INVENTORY_UNAVAILABLE`, `PAYMENT_UNAVAILABLE`. Checkout vẫn trả `200` với trạng thái từng đơn.
- Không vá các điểm mất nhất quán M1–M4 (spec 6.5); chỉ tái hiện và ghi lại.
- Mỗi container mới có `mem_limit`: service 384m, gateway 320m.

## Review Focus

- **Người bán đặt tồn kho cho sản phẩm không có (hoặc đã xoá) trong catalog**: 404, không tạo dòng `stock_items` → test `setStock_unknownProduct_returns404AndCreatesNothing` (Task 3).
- **Order retry reserve sau timeout trong khi lần đầu đã giữ hàng thành công**: không giữ hàng hai lần → test `reserve_sameOrderTwice_reservesOnce` (Task 3) và `reserve_retriedAfter503_succeedsOnce` (Task 6).
- **Inventory chết hẳn (connection refused) lúc checkout**: `200`, đơn `CANCELLED(INVENTORY_UNAVAILABLE)`, giỏ hàng giữ nguyên, không 500 → test `checkout_inventoryDown_cancelsWithInventoryUnavailableAndKeepsCart` (Task 5).
- **Token buyer/seller gọi thẳng endpoint nội bộ của từng service**: 403 → test `internalEndpoints_rejectUserTokens` (Task 2, 3, 4).
- **Đường dẫn lách qua gateway** (`/api/../internal/...`, `/api/%2e%2e/internal/...`): không bao giờ tới endpoint nội bộ → test `pathTraversalToInternal_isNotForwarded` (Task 7).

---

## Cấu trúc file

```
pom.xml                                         # + modules common, payment-service, inventory-service, gateway; BOM Spring Cloud; version props
Dockerfile                                      # + COPY các pom mới
common/pom.xml
common/src/main/java/com/marketplace/common/
  error/{NotFoundException,ConflictException,UnprocessableException}.java      # chuyển từ monolith, public
  web/{ApiExceptionHandler,PageResponse,SortAllowList}.java                     # chuyển từ monolith, public
  security/{KeycloakRealmRoleConverter,ProblemDetailAuthHandlers,CurrentUser}.java  # chuyển, public; + "service" → ROLE_SERVICE
payment-service/src/main/java/com/marketplace/payment/
  PaymentApplication.java, SecurityConfig.java, PaymentController.java, PaymentDtos.java
  Payment.java, PaymentRepository.java, PaymentService.java, FakePaymentGateway.java, PaymentProperties.java
payment-service/src/main/resources/{application.yml, db/migration/V1__create_payments.sql}
inventory-service/src/main/java/com/marketplace/inventory/
  InventoryApplication.java, SecurityConfig.java, CatalogClient.java, CatalogClientConfig.java
  InventoryController.java, ReservationController.java, InventoryDtos.java
  StockItem.java, StockItemRepository.java, Reservation.java, ReservationRepository.java
  InventoryService.java, ReservationService.java
inventory-service/src/main/resources/{application.yml, db/migration/V1__create_stock_items.sql, V2__create_reservations.sql}
monolith/src/main/java/com/marketplace/
  catalog/InternalProductController.java        # GET /internal/products/{id}
  order/remote/{InventoryClient,PaymentClient,RemoteDtos,RemoteClientsConfig,RemoteInventory,RemotePayment,ReserveOutcome,ChargeOutcome}.java
  order/{OrderPlacer,CheckoutService,CancelReason}.java   # sửa
  (xoá) inventory/**, payment/**, catalog/ProductCreated listener phía inventory
monolith/src/main/resources/db/migration/V10__drop_inventory_and_payment.sql
gateway/src/main/java/com/marketplace/gateway/{GatewayApplication,Routes,FallbackController}.java
gateway/src/main/resources/application.yml
postgres/init/01-databases.sh
keycloak/marketplace-realm.json                 # + role service, 2 confidential clients, 2 service-account users
toxiproxy/toxiproxy.json
compose.yaml, .env.example
web/src/main/java/com/marketplace/web/{seller/SellerProductController.java, api/OrderLabels.java}, web/src/main/resources/templates/seller/products.html
scripts/{lib.sh, smoke.sh, k5-slow-inventory.sh, demo-payment-timeout.sh}, scripts/k6/k5-slow-inventory.js
http/*.http
docs/adr/0002-service-boundaries-and-sync-calls.md
docs/journal/phase-3-service-split.md
README.md, docs/superpowers/specs/2026-12-08-marketplace-microservices-design.md (mục 9)
```

---

### Task 1: Module thư viện `common` và BOM

**Files:**
- Create: `common/pom.xml`; Move: `monolith/src/main/java/com/marketplace/common/{error,web}/**`, `common/security/{KeycloakRealmRoleConverter,ProblemDetailAuthHandlers,CurrentUser}.java` → `common/src/main/java/com/marketplace/common/...`
- Modify: `pom.xml`, `monolith/pom.xml`, `Dockerfile`
- Test: `common/src/test/java/com/marketplace/common/security/KeycloakRealmRoleConverterTests.java`; giữ `monolith/.../ModularityTests.java`, `SecurityTests.java`, `ApiExceptionHandlerTests.java`

**Interfaces:**
- Produces:
  - Artifact `com.marketplace:common` (jar thường, không có `spring-boot-maven-plugin` repackage).
  - `public class KeycloakRealmRoleConverter implements Converter<Jwt, Collection<GrantedAuthority>>`: `buyer`→`ROLE_BUYER`, `seller`→`ROLE_SELLER`, `service`→`ROLE_SERVICE`.
  - `public class ProblemDetailAuthHandlers`, `public final class CurrentUser`, `public class ApiExceptionHandler` (`@RestControllerAdvice`), các exception — đều `public`, giữ nguyên package `com.marketplace.common.*`.
  - Parent `pom.xml`: import BOM `org.springframework.cloud:spring-cloud-dependencies:2025.1.5`; properties `springdoc.version=3.2.1`, `resilience4j.version=2.4.0`, `wiremock-spring-boot.version=4.4.3`; managed deps cho ba artifact này.
- `SecurityConfig` của monolith **ở lại monolith** cùng package `com.marketplace.common.security` (split package trên classpath là hợp lệ).

- [ ] **Step 1: Viết test thất bại**

```java
@Test void mapsServiceRole()        // realm_access.roles=["service"] → [ROLE_SERVICE]
@Test void mapsBuyerAndSeller()     // ["buyer","seller","offline_access"] → [ROLE_BUYER, ROLE_SELLER]
@Test void noRealmAccess_isEmpty()
```
- [ ] **Step 2: Chạy** `./mvnw -B -pl common test` — Expected: FAIL (module chưa có).
- [ ] **Step 3: Tạo module, chuyển file, thêm BOM.** Spring Cloud có compatibility verifier: chạy `./mvnw -B -pl monolith -am verify` ở bước sau sẽ không đụng tới Spring Cloud, nhưng ghi chú ở đây: nếu Task 7 báo Boot 4.1.3 không được 2025.1.5 hỗ trợ thì thử `2026.0.0` (built trên Boot 4.2) và ghi lại; **không** tắt verifier khi chưa ghi lý do.
- [ ] **Step 4: Chạy** `./mvnw -B verify` — Expected: mọi test pass, gồm `ModularityTests` (module `common` vẫn là module mở dù nằm trong jar; nếu Modulith không còn thấy `package-info` OPEN thì chuyển `package-info.java` sang jar cùng package).
- [ ] **Step 5: Commit** — `build: extract shared error and security support into a common library`

---

### Task 2: `payment-service`

**Files:**
- Create: `payment-service/pom.xml`, các file trong `payment-service/src/main/...` (xem Cấu trúc file), `V1__create_payments.sql` (chép nguyên `monolith/.../V7__create_payments.sql`)
- Test: `payment-service/src/test/java/com/marketplace/payment/{PaymentServiceTests,PaymentApiTests,TestcontainersConfiguration}.java`

**Interfaces:**
- Consumes: `common` (Task 1).
- Produces:
  - `POST /internal/payments` body `{"orderId": UUID, "buyerId": String, "amount": decimal}` → `200 {"paymentId": UUID, "status": "SUCCEEDED"|"DECLINED", "declineReason": String|null}`; trùng `orderId` → `409` ProblemDetail; body sai → `400`.
  - `PaymentService.charge(UUID orderId, String buyerId, BigDecimal amount): PaymentResult` — `@Transactional` thường (không còn `MANDATORY`).
  - App: `@SpringBootApplication(scanBasePackages = {"com.marketplace.payment", "com.marketplace.common"})`, `server.port: 8083`, datasource `jdbc:postgresql://localhost:5432/payment`, user `payment`, password `${PAYMENT_DB_PASSWORD:payment}`; resource server như monolith (`issuer-uri`, `jwk-set-uri` từ `KEYCLOAK_ISSUER`, `KEYCLOAK_JWKS`); `marketplace.payment.fake.decline-above: 10000.00`.
  - Security: `/actuator/health/**` permitAll; `/internal/**` `hasRole("SERVICE")`; còn lại `denyAll`.

- [ ] **Step 1: Viết test thất bại.** Chép `PaymentServiceTests` từ monolith, bỏ `charge_outsideTransaction_fails`, đổi `charge_sameOrderTwice_violatesUniqueConstraint` thành mong đợi `DataIntegrityViolationException` từ `PaymentService`. Thêm `PaymentApiTests` (MockMvcTester, jwt với `ROLE_SERVICE`):

```java
@Test void charge_asService_returnsSucceeded()          // amount 19.99 → 200, status SUCCEEDED, paymentId != null
@Test void charge_overLimit_returnsDeclinedWithReason()  // 10000.01 → 200, DECLINED, "Amount exceeds fake card limit"
@Test void charge_sameOrderTwice_returns409()
@Test void internalEndpoints_rejectUserTokens()          // ROLE_BUYER → 403, ROLE_SELLER → 403
@Test void charge_withoutToken_returns401()
```
- [ ] **Step 2: Chạy** `./mvnw -B -pl payment-service -am test` — Expected: FAIL.
- [ ] **Step 3: Cài đặt** (chép domain class từ monolith; **chưa xoá** khỏi monolith — Task 5 xoá).
- [ ] **Step 4: Chạy** lại — Expected: PASS.
- [ ] **Step 5: Commit** — `feat(payment): run payment as its own service with its own database`

---

### Task 3: `inventory-service`

**Files:**
- Create: `inventory-service/pom.xml`, các file trong `inventory-service/src/main/...`, `V1__create_stock_items.sql` (= V5 monolith), `V2__create_reservations.sql` (= V6 monolith)
- Test: `inventory-service/src/test/java/com/marketplace/inventory/{ReservationServiceTests,ReservationApiTests,StockApiTests,ConcurrentReserveTests,TestcontainersConfiguration}.java`

**Interfaces:**
- Consumes: `common` (Task 1); `GET /internal/products/{id}` của monolith (Task 4 cài phía monolith; ở đây stub bằng WireMock).
- Produces:
  - `POST /internal/reservations` body `{"orderId": UUID, "lines": [{"productId": UUID, "quantity": int}]}` → `200 {"status": "RESERVED"}` hoặc `200 {"status": "INSUFFICIENT", "shortOf": [UUID]}`; tranh chấp sau 4 lần thử → `409` ProblemDetail.
  - `POST /internal/reservations/{orderId}/commit` → `204`; `POST /internal/reservations/{orderId}/release` → `204`. Không có reservation mở → vẫn `204`, không đổi gì.
  - `GET /api/inventory/{productId}` (permitAll) → `200 {"productId","shopId","available"}` hoặc `404`. `PUT /api/inventory/{productId}` (`ROLE_SELLER`) body `{"available": 0..1000000}`.
  - `interface CatalogClient { @GetExchange("/internal/products/{id}") ProductOwner product(@PathVariable UUID id); }`, `record ProductOwner(UUID productId, UUID shopId, String ownerId)`. 404 từ catalog → `NotFoundException`; timeout/5xx/không kết nối → `503` ProblemDetail "Catalog is not responding".
  - `CatalogClientConfig`: `RestClient` base `${CATALOG_URL:http://localhost:8090}`, read timeout 2 s, `OAuth2ClientHttpRequestInterceptor` với registration `marketplace-inventory` (client credentials, `token-uri: ${KEYCLOAK_TOKEN_URI:http://localhost:8180/realms/marketplace/protocol/openid-connect/token}`, `client-secret: ${INVENTORY_CLIENT_SECRET:inventory-dev-secret}`). Dùng `AuthorizedClientServiceOAuth2AuthorizedClientManager` (gọi ngoài request của người dùng cũng phải chạy).
  - `ReservationService.reserve(UUID orderId, List<ReservationLine> lines): ReservationResult` — mỗi lần thử một transaction riêng; bắt `OptimisticLockingFailureException`, thử tối đa **4** lần rồi ném `ConflictException`. Đơn đã có reservation (bất kỳ trạng thái) → trả `Reserved` không đổi gì.
  - App: cổng 8082, DB `inventory`/user `inventory`/`${INVENTORY_DB_PASSWORD:inventory}`. Security: `GET /api/inventory/**` permitAll, `PUT /api/inventory/**` `SELLER`, `/internal/**` `SERVICE`, `/actuator/health/**` permitAll, còn lại `denyAll`.
- Bỏ `ProductCreatedListener` và `createIfAbsent`; `setAvailable` tạo `StockItem(productId, shopId)` khi chưa có (shopId lấy từ `ProductOwner`).

- [ ] **Step 1: Viết test thất bại.** `ReservationServiceTests` chép các test reserve/commit/release từ `monolith/.../InventoryServiceTests` (bỏ test `outsideTransaction`), thêm:

```java
@Test void reserve_sameOrderTwice_reservesOnce()       // stock 5, reserve 2 hai lần cùng orderId → cả hai lần Reserved, available 3, đúng 1 dòng reservation
@Test void release_unknownOrder_isNoOp()
```
`ConcurrentReserveTests`: `concurrentReserves_neverOversell` — stock 3, 10 thread mỗi thread một orderId reserve 1 → đúng 3 `Reserved`, 7 `Insufficient` hoặc `ConflictException`, `available == 0`, không âm.

`StockApiTests` (WireMock stub `/internal/products/{id}` và token endpoint `/realms/marketplace/protocol/openid-connect/token` trả `{"access_token":"t","token_type":"Bearer","expires_in":300}`):
```java
@Test void setStock_firstTime_createsStockItemWithShopFromCatalog() // owner "seller-1" → 200, GET trả shopId của catalog
@Test void setStock_ofAnotherSellersProduct_returns403()
@Test void setStock_unknownProduct_returns404AndCreatesNothing()    // catalog 404 → 404, bảng stock_items rỗng
@Test void setStock_catalogSlow_returns503()                         // stub trễ 3 s
@Test void setStock_sendsServiceTokenToCatalog()                     // WireMock verify header Authorization: Bearer t
@Test void getStock_neverSet_returns404()
@Test void setStock_negative_returns400WithFieldError()
```
`ReservationApiTests`: `reserve_asService_returnsReservedThenInsufficient`, `commitAndRelease_return204`, `internalEndpoints_rejectUserTokens` (buyer, seller → 403), `reserve_withoutToken_returns401`.
- [ ] **Step 2: Chạy** `./mvnw -B -pl inventory-service -am test` — Expected: FAIL.
- [ ] **Step 3: Cài đặt.**
- [ ] **Step 4: Chạy** lại — Expected: PASS.
- [ ] **Step 5: Commit** — `feat(inventory): run inventory as its own service; stock rows are created on first update`

---

### Task 4: Monolith cung cấp `GET /internal/products/{id}`

**Files:**
- Create: `monolith/src/main/java/com/marketplace/catalog/InternalProductController.java`
- Modify: `common/security/SecurityConfig.java` (monolith), `catalog/CatalogApi.java` nếu cần thêm truy vấn chủ shop
- Test: `monolith/src/test/java/com/marketplace/catalog/InternalProductApiTests.java`

**Interfaces:**
- Produces: `GET /internal/products/{id}` → `200 {"productId": UUID, "shopId": UUID, "ownerId": String}`; không có → `404` ProblemDetail. Security monolith thêm `requestMatchers("/internal/**").hasRole("SERVICE")` trước `denyAll`.

- [ ] **Step 1: Viết test thất bại**

```java
@Test void product_asService_returnsShopAndOwner()   // tạo shop bởi seller-1 + product → ownerId "seller-1"
@Test void unknownProduct_returns404()
@Test void internalEndpoints_rejectUserTokens()      // buyer, seller → 403
```
- [ ] **Step 2: Chạy** `-Dtest=InternalProductApiTests` — Expected: FAIL.
- [ ] **Step 3: Cài đặt.**
- [ ] **Step 4: Chạy** `./mvnw -B -pl monolith -am verify` — Expected: PASS.
- [ ] **Step 5: Commit** — `feat(catalog): internal product lookup for the inventory service`

---

### Task 5: Checkout gọi Inventory và Payment qua HTTP; bỏ hai module khỏi monolith

**Files:**
- Create: `monolith/src/main/java/com/marketplace/order/remote/*` (xem Cấu trúc file), `monolith/src/main/resources/db/migration/V10__drop_inventory_and_payment.sql`
- Modify: `order/OrderPlacer.java`, `order/CheckoutService.java`, `order/CancelReason.java`, `monolith/pom.xml` (+ `spring-boot-starter-security-oauth2-client`, `spring-boot-starter-restclient`, test `wiremock-spring-boot`), `application.yml`
- Delete: `monolith/src/main/java/com/marketplace/{inventory,payment}/**`, test tương ứng
- Test: `order/{CheckoutTests,ConcurrentCheckoutTests,Shopping}.java` viết lại với WireMock; `order/RemoteStubs.java` (helper stub)

**Interfaces:**
- Consumes: hợp đồng HTTP của Task 2, Task 3.
- Produces:
  - `RemoteDtos`: `record ReserveRequest(UUID orderId, List<Line> lines)`, `record Line(UUID productId, int quantity)`, `record ReserveResponse(String status, List<UUID> shortOf)`, `record ChargeRequest(UUID orderId, String buyerId, BigDecimal amount)`, `record ChargeResponse(UUID paymentId, String status, String declineReason)` — Jackson bỏ qua field lạ.
  - `sealed interface ReserveOutcome permits Reserved, Insufficient, Contended, Unavailable`; `sealed interface ChargeOutcome permits Succeeded, Declined, Unavailable` (`Declined(String reason)`).
  - `class RemoteInventory { ReserveOutcome reserve(UUID orderId, List<OrderLine> lines); boolean commit(UUID orderId); boolean release(UUID orderId); }` — mọi lỗi mạng/timeout/5xx thành `Unavailable` hoặc `false` + log WARN; `409` → `Contended`. **Task 6 thêm Resilience4j vào chính hai class này.**
  - `class RemotePayment { ChargeOutcome charge(UUID orderId, String buyerId, BigDecimal amount); }` — `409` cũng là `Unavailable` (không biết kết quả lần trước).
  - Hai nhóm HTTP service: `inventory` (`base-url: ${INVENTORY_URL:http://localhost:8082}`, `read-timeout: ${INVENTORY_READ_TIMEOUT:2s}`), `payment` (`${PAYMENT_URL:http://localhost:8083}`, `${PAYMENT_READ_TIMEOUT:2s}`), `connect-timeout: 1s`; interceptor client credentials registration `marketplace-monolith` (`${MONOLITH_CLIENT_SECRET:monolith-dev-secret}`, `token-uri` như Task 3).
  - `CancelReason`: thêm `INVENTORY_UNAVAILABLE`, `PAYMENT_UNAVAILABLE`.
  - `OrderPlacer.place(UUID checkoutId, String buyerId, UUID shopId, List<OrderLine> lines): Order` theo đúng luồng spec 6.5; mỗi lần đổi trạng thái một `TransactionTemplate` riêng; **không** gọi HTTP bên trong transaction. Bỏ `placeWithRetry`/`recordContention` của `CheckoutService` (tranh chấp do inventory-service lo).
  - `V10`: `DROP TABLE reservations, stock_items, payments;` và `DELETE FROM event_publication WHERE listener_id LIKE '%inventory%';`.
  - `server.port: 8090`. `ProductCreated` vẫn được phát; không listener.

- [ ] **Step 1: Viết test thất bại.** `CheckoutTests` dùng WireMock cho inventory + payment + token; `Shopping.product(...)` chỉ tạo sản phẩm (không còn PUT tồn kho); stub quyết định kết quả:

```java
@Test void checkout_singleShop_paysAndEmptiesCart()            // reserve RESERVED, charge SUCCEEDED → PAID; verify commit gọi 1 lần
@Test void checkout_twoShops_createsOneOrderPerShopWithSameCheckoutId()
@Test void checkout_oneShopOutOfStock_otherShopStillPaid()      // INSUFFICIENT → CANCELLED(OUT_OF_STOCK), charge không gọi
@Test void checkout_paymentDeclined_releasesStockAndCancels()   // verify release gọi 1 lần
@Test void checkout_reserveContended_cancelsWithContention()    // 409 → CANCELLED(CONTENTION)
@Test void checkout_inventoryDown_cancelsWithInventoryUnavailableAndKeepsCart() // stub fault CONNECTION_RESET → 200, CANCELLED(INVENTORY_UNAVAILABLE), giỏ còn nguyên
@Test void checkout_paymentError_releasesAndCancelsWithPaymentUnavailable()     // charge 500 → release gọi, CANCELLED(PAYMENT_UNAVAILABLE)
@Test void checkout_sendsServiceTokenAndBuyerIdInBody()         // Authorization: Bearer <token stub>; body charge có buyerId
@Test void checkout_usesPriceAtCheckoutTime()
@Test void checkout_withDeletedProduct_returns422AndCreatesNoOrder()
@Test void createProduct_recordsNoEventPublication()            // bảng event_publication không có dòng mới
```
`ConcurrentCheckoutTests`: bỏ `concurrentCheckouts_neverOversell` (đã chuyển sang Task 3); giữ `sameBuyerCheckingOutTwiceAtOnce_paysOnce` `@Disabled("Known issue: scenario K3, planned for phase 5")`, viết lại để đếm số lần stub charge được gọi.
- [ ] **Step 2: Chạy** `./mvnw -B -pl monolith -am test -Dtest='CheckoutTests,ConcurrentCheckoutTests'` — Expected: FAIL.
- [ ] **Step 3: Cài đặt, xoá module cũ.**
- [ ] **Step 4: Chạy** `./mvnw -B verify` — Expected: PASS toàn repo, gồm `ModularityTests` (còn catalog, cart, order, common).
- [ ] **Step 5: Commit** — `feat(order): check out over HTTP to the inventory and payment services`

---

### Task 6: Resilience4j cho lời gọi từ Order

**Files:**
- Modify: `order/remote/{RemoteInventory,RemotePayment}.java`, `monolith/pom.xml` (+ `io.github.resilience4j:resilience4j-spring-boot4`), `application.yml`
- Test: `order/remote/ResilienceTests.java`, `order/PaymentTimeoutTests.java`

**Interfaces:**
- Consumes: `RemoteInventory`, `RemotePayment` (Task 5).
- Produces:
  - Instance Resilience4j: circuit breaker `inventory`, `payment`; bulkhead `inventory`, `payment`; retry `inventory` (chỉ dùng cho reserve/commit/release). Giá trị theo Global Constraints. Retry chỉ thử lại khi lỗi mạng/timeout/5xx; **không** thử lại khi `CallNotPermittedException`, `BulkheadFullException`, 4xx.
  - Thứ tự: `Retry(CircuitBreaker(Bulkhead(call)))`, ghép bằng `Retry.decorateSupplier(retry, CircuitBreaker.decorateSupplier(cb, Bulkhead.decorateSupplier(bh, call)))` với registry do starter tạo (không dùng annotation, để thứ tự rõ ràng và tắt được).
  - Công tắc `marketplace.resilience.enabled` (`${MARKETPLACE_RESILIENCE_ENABLED:true}`): `false` → gọi thẳng, không decorator.
  - Actuator: `management.endpoints.web.exposure.include: health,circuitbreakers`; `/actuator/circuitbreakers` permitAll trong SecurityConfig (chỉ đọc trạng thái).
  - `CallNotPermittedException`/`BulkheadFullException` → `Unavailable` (như lỗi mạng).

- [ ] **Step 1: Viết test thất bại** (WireMock; cấu hình test thu nhỏ: `minimum-number-of-calls` 4, cửa sổ 4, read timeout 300 ms):

```java
@Test void reserve_retriedAfter503_succeedsOnce()       // scenario: 503 rồi RESERVED → Reserved, đúng 2 request
@Test void charge_isNeverRetried()                       // charge 500 → Unavailable, đúng 1 request
@Test void breakerOpens_afterFailures_andFailsFast()     // 4 lần reserve lỗi → lần 5 Unavailable trong < 50 ms, WireMock không nhận request thứ 5
@Test void breakerCloses_afterBackendRecovers()          // chờ wait-duration (test: 500 ms) → half-open → thành công → CLOSED
@Test void bulkheadFull_rejectsExtraCallsImmediately()   // bulkhead test = 2; 3 lời gọi đồng thời vào stub trễ → 1 Unavailable ngay
@Test void resilienceDisabled_callsDirectly()            // enabled=false, 5 lỗi liên tiếp → cả 5 tới WireMock
```
`PaymentTimeoutTests` — **M1**:
```java
@Test void paymentSlowerThanTimeout_chargedButOrderCancelled()
// stub charge trả SUCCEEDED sau 3× read timeout → đơn CANCELLED(PAYMENT_UNAVAILABLE), release được gọi,
// WireMock ghi nhận 1 request charge (phía payment đã thu tiền). Javadoc của test nói rõ đây là lỗi
// mất nhất quán cố ý giữ lại cho giai đoạn 4.
```
- [ ] **Step 2: Chạy** `-Dtest='ResilienceTests,PaymentTimeoutTests'` — Expected: FAIL.
- [ ] **Step 3: Cài đặt.**
- [ ] **Step 4: Chạy** `./mvnw -B verify` — Expected: PASS.
- [ ] **Step 5: Commit** — `feat(order): timeouts, circuit breakers, bulkheads and safe retries for remote calls`

---

### Task 7: `gateway`

**Files:**
- Create: `gateway/pom.xml` (`spring-cloud-starter-gateway-server-webmvc`, `spring-cloud-starter-circuitbreaker-resilience4j`, actuator, `springdoc-openapi-starter-webmvc-ui`), `gateway/src/main/java/com/marketplace/gateway/{GatewayApplication,Routes,FallbackController}.java`, `application.yml`
- Modify: `monolith/pom.xml`, `inventory-service/pom.xml` (+ `springdoc-openapi-starter-webmvc-ui`); SecurityConfig của hai app: permitAll `/v3/api-docs/**`
- Test: `gateway/src/test/java/com/marketplace/gateway/GatewayRoutingTests.java`

**Interfaces:**
- Produces:
  - Route (khai báo bằng `RouterFunction` trong `Routes`, thứ tự cố định): `/api/inventory/**` → `${INVENTORY_URL:http://localhost:8082}`; `/api/**` → `${MONOLITH_URL:http://localhost:8090}`; `/v3/api-docs/monolith` → monolith `/v3/api-docs`; `/v3/api-docs/inventory` → inventory `/v3/api-docs`. Không route nào khớp `/internal/**` → 404.
  - Timeout HTTP của gateway: route inventory `${GATEWAY_INVENTORY_TIMEOUT:2s}`, route monolith `${GATEWAY_MONOLITH_TIMEOUT:10s}` (lớn hơn đường checkout của monolith). Tên property/cách đặt timeout theo route của Gateway Server Web MVC phải tra tài liệu khi cài; nếu chỉ có timeout chung thì tách client theo route hoặc dùng chung giá trị và ghi lại.
  - Circuit breaker filter `inventory` trên route inventory khi `${GATEWAY_BREAKER_ENABLED:true}`; `fallbackUri: forward:/fallback/inventory` → `FallbackController` trả `503` ProblemDetail `"Inventory is not responding, try again later"`. Hết timeout khi breaker tắt → `504`.
  - Header `Authorization` đi nguyên; gateway không kiểm tra JWT.
  - Swagger UI ở `/swagger-ui.html` với `springdoc.swagger-ui.urls` = hai tài liệu trên.
  - Actuator `health` (permit) ở chính gateway; cổng 8080.

- [ ] **Step 1: Viết test thất bại** (`@SpringBootTest(webEnvironment = RANDOM_PORT)`, hai WireMock làm monolith và inventory):

```java
@Test void inventoryPaths_goToInventory()
@Test void otherApiPaths_goToMonolith()
@Test void internalPaths_return404_andReachNoBackend()          // /internal/reservations, /internal/products/x
@Test void pathTraversalToInternal_isNotForwarded()             // /api/../internal/products/x, /api/%2e%2e/internal/products/x → không backend nào nhận /internal/**
@Test void authorizationHeader_isForwarded()
@Test void slowInventory_withBreaker_returns503ProblemQuickly() // stub trễ > timeout test (300 ms) nhiều lần → breaker mở → 503 trong < 100 ms
@Test void slowInventory_withoutBreaker_returns504AfterTimeout()
@Test void apiDocs_ofBothServices_areServed()                    // /v3/api-docs/monolith, /v3/api-docs/inventory → 200
```
- [ ] **Step 2: Chạy** `./mvnw -B -pl gateway -am test` — Expected: FAIL. Nếu app không khởi động vì compatibility verifier của Spring Cloud thì xử lý theo ghi chú Task 1 trước khi đi tiếp.
- [ ] **Step 3: Cài đặt.**
- [ ] **Step 4: Chạy** `./mvnw -B verify` — Expected: PASS.
- [ ] **Step 5: Commit** — `feat(gateway): single entry point that hides internal endpoints`

---

### Task 8: Web trỏ sang gateway, tồn kho "chưa đặt" và nhãn lý do huỷ mới

**Files:**
- Modify: `web/src/main/java/com/marketplace/web/seller/SellerProductController.java`, `web/src/main/resources/templates/seller/products.html`, `web/src/main/java/com/marketplace/web/api/OrderLabels.java`
- Test: các test hiện có của `SellerProductController` và `OrderLabels` trong `web/src/test/...`

**Interfaces:**
- Produces: `GET /api/inventory/{id}` trả 404 → dòng sản phẩm hiện **"Chưa đặt tồn kho"** kèm ô nhập số lượng (thay cho trạng thái "đang tạo"). Nhãn: `INVENTORY_UNAVAILABLE` → `"Kho hàng tạm thời không phản hồi, vui lòng thử lại"`, `PAYMENT_UNAVAILABLE` → `"Thanh toán tạm thời không phản hồi"`.

- [ ] **Step 1: Viết test thất bại**

```java
@Test void productWithoutStock_showsNotSetWithStockForm()   // API stock 404 → HTML chứa "Chưa đặt tồn kho" và form POST /seller/products/{id}/stock
@Test void labelsForUnavailableReasons()                    // hai nhãn trên đúng từng chữ
```
- [ ] **Step 2: Chạy** `./mvnw -B -pl web test` — Expected: FAIL.
- [ ] **Step 3: Cài đặt** (bỏ chữ/logic "đang tạo" cũ).
- [ ] **Step 4: Chạy** lại — Expected: PASS.
- [ ] **Step 5: Commit** — `feat(web): stock that was never set and the new cancel reasons`

---

### Task 9: Compose, Keycloak, script và CI

**Files:**
- Create: `postgres/init/01-databases.sh`
- Modify: `compose.yaml`, `.env.example`, `keycloak/marketplace-realm.json`, `Dockerfile`, `scripts/lib.sh`, `scripts/smoke.sh`, `http/*.http`, `.github/workflows/ci.yml`

**Interfaces:**
- Produces:
  - `01-databases.sh` (mount `./postgres/init:/docker-entrypoint-initdb.d:ro`): tạo user + database `inventory`, `payment` với mật khẩu `${INVENTORY_DB_PASSWORD:-inventory}`, `${PAYMENT_DB_PASSWORD:-payment}`. Chỉ chạy trên volume mới.
  - Realm: role realm `service`; client `marketplace-monolith`, `marketplace-inventory`: `publicClient: false`, `serviceAccountsEnabled: true`, `standardFlowEnabled: false`, `directAccessGrantsEnabled: false`, `secret` = giá trị dev, mapper `realm roles` giống `marketplace-web`; user `service-account-marketplace-monolith` / `service-account-marketplace-inventory` với `serviceAccountClientId` tương ứng và `realmRoles: ["service"]`.
  - Compose service: `gateway` (8080), `monolith` (đổi tên từ `app`, 8090), `inventory` (8082), `payment` (8083), `web` (`MARKETPLACE_API_URL: http://gateway:8080`). Mọi app có `KEYCLOAK_JWKS`; app gọi service khác có `KEYCLOAK_TOKEN_URI: http://keycloak:8080/realms/marketplace/protocol/openid-connect/token`. URL nội bộ đọc từ biến có mặc định gọi thẳng: `INVENTORY_URL: ${INVENTORY_URL:-http://inventory:8082}`, `PAYMENT_URL: ${PAYMENT_URL:-http://payment:8083}` (monolith), `INVENTORY_URL: ${GATEWAY_INVENTORY_URL:-http://inventory:8082}` (gateway). Công tắc Task 6–7 và `SPRING_THREADS_VIRTUAL_ENABLED: ${VIRTUAL_THREADS:-false}` truyền vào monolith và gateway.
  - `lib.sh`: `set_stock` chỉ còn `request 200 PUT ...` (bỏ vòng chờ).
  - `smoke.sh`: chờ health của gateway (8080), inventory (8082), payment (8083), web; thêm `request 404 POST /internal/reservations "$buyer" '{}'` (qua gateway) và gọi thẳng `http://localhost:8082/internal/reservations` bằng token buyer → `403`.
  - CI: upload thêm `*/target/surefire-reports` của các module mới.

- [ ] **Step 1: Cài đặt** các thay đổi trên.
- [ ] **Step 2: Chạy** `docker compose down -v && docker compose up -d --build && bash scripts/seed-demo.sh && bash scripts/smoke.sh` — Expected: in `SMOKE OK`.
- [ ] **Step 3: Kiểm tra tay trên web** `http://localhost:8081`: seller1 đặt tồn kho cho một sản phẩm mới tạo; buyer1 checkout hai shop (một đơn `PAID`, đơn có "Bộ sách sưu tầm bìa da" bị huỷ "Thanh toán bị từ chối"). `http://localhost:8080/swagger-ui.html` hiện tài liệu hai service.
- [ ] **Step 4: Chạy** `./mvnw -B verify` — Expected: PASS.
- [ ] **Step 5: Commit** — `build: run gateway, inventory and payment services in compose with service accounts`

---

### Task 10: Chế độ chaos, script K5 và demo M1

**Files:**
- Create: `toxiproxy/toxiproxy.json`, `scripts/k6/k5-slow-inventory.js`, `scripts/k5-slow-inventory.sh`, `scripts/demo-payment-timeout.sh`
- Modify: `compose.yaml` (service `toxiproxy`, `profiles: ["chaos"]`, image `ghcr.io/shopify/toxiproxy` ghim một bản 2.x cụ thể, API cổng 8474 ra host)

**Interfaces:**
- Produces:
  - Proxy: `inventory` listen `0.0.0.0:18082` → `inventory:8082`; `payment` listen `0.0.0.0:18083` → `payment:8083`.
  - Bật chaos bằng **một lệnh**, ghi trong README: `INVENTORY_URL=http://toxiproxy:18082 PAYMENT_URL=http://toxiproxy:18083 GATEWAY_INVENTORY_URL=http://toxiproxy:18082 docker compose --profile chaos up -d` (script bọc lệnh này).
  - `k5-slow-inventory.sh <level 1|2|3|4> [extra]`: đặt biến theo bảng dưới, `docker compose --profile chaos up -d` (recreate `monolith`, `gateway`), chờ health, seed, chạy k6 (`grafana/k6` qua Docker, như `run-baseline.sh`) 180 s; ở giây 60 thêm toxic `latency` 5000 ms (upstream + downstream) vào proxy `inventory`, ở giây 120 gỡ; mỗi 5 s ghi trạng thái `/actuator/circuitbreakers` của monolith; cuối cùng in bảng p95 + tỉ lệ lỗi theo loại request và theo pha, lưu `scripts/k6/results/k5-level-<n>.json`.

    | Level | `VIRTUAL_THREADS` | `INVENTORY_READ_TIMEOUT` / `GATEWAY_INVENTORY_TIMEOUT` | `MARKETPLACE_RESILIENCE_ENABLED` / `GATEWAY_BREAKER_ENABLED` |
    |---|---|---|---|
    | 1 | false | `1h` | false |
    | 2 | false | `2s` | false |
    | 3 | false | `2s` | true |
    | 4 | true | `2s` | true |
    `extra=virtual-no-resilience`: virtual + `2s` + tắt, nếu chạy được thì đưa vào journal.
  - `k5-slow-inventory.js`: scenario `constant-arrival-rate`, trộn **70%** `GET /api/products?page=0&size=20` (tag `kind:view_products`), **20%** checkout (thêm 1 sản phẩm vào giỏ rồi `POST /api/checkout`, tag `kind:checkout`, người mua `buyer01`…`buyer20`), **10%** `GET /api/inventory/{id}` (tag `kind:view_stock`); tốc độ, `preAllocatedVUs`, `maxVUs` lấy từ biến môi trường. Timeout request k6 30 s.
  - `demo-payment-timeout.sh`: bật chaos, thêm toxic latency 5000 ms vào proxy `payment`, buyer1 checkout một sản phẩm giá thường, in trạng thái đơn (từ `GET /api/orders/{id}`) và dòng `payments` của đơn đó (`docker compose exec postgres psql -U payment -d payment -c ...`), gỡ toxic. Kết quả mong đợi in ra: đơn `CANCELLED / PAYMENT_UNAVAILABLE`, payment `SUCCEEDED`.

- [ ] **Step 1: Cài đặt.**
- [ ] **Step 2: Chạy** `bash scripts/demo-payment-timeout.sh` — Expected: in ra đúng cặp `CANCELLED`/`PAYMENT_UNAVAILABLE` và `SUCCEEDED`.
- [ ] **Step 3: Hiệu chỉnh tải.** Chạy `bash scripts/k5-slow-inventory.sh 1` với tốc độ tăng dần cho đến khi ở pha 2, p95 `view_products` **≥ 10 lần** pha 1 hoặc tỉ lệ lỗi `view_products` > 5%. Ghi lại tốc độ, VU, và app hết thread trước (theo log/`/actuator/metrics/tomcat.threads.busy` của gateway và monolith). Không đạt được ở tốc độ máy chịu nổi → **dừng và báo lại**, không đổi tiêu chí.
- [ ] **Step 4: Chạy** level 2, 3, 4 với cùng tải. Expected ở level 3: p95 `view_products` pha 2 ≤ 2× pha 1; checkout và `view_stock` pha 2 trả trong < 100 ms khi breaker mở; pha 3 checkout `PAID` trở lại.
- [ ] **Step 5: Commit** — `test: chaos mode with Toxiproxy, K5 load ladder and the payment-timeout demo` (gồm file kết quả JSON).

---

### Task 11: Số liệu, ADR-002, journal, README, tiến độ

**Files:**
- Create: `docs/adr/0002-service-boundaries-and-sync-calls.md`, `docs/journal/phase-3-service-split.md`
- Modify: `README.md`, `docs/superpowers/specs/2026-12-08-marketplace-microservices-design.md` (mục 9), `scripts/k6/checkout-baseline.js` / `run-baseline.sh` nếu cần cho cổng gateway

**Interfaces:**
- Produces:
  - Baseline checkout qua gateway (chạy `scripts/k6/run-baseline.sh` y như giai đoạn 2) so với p50 15,6 ms, p95 27,6 ms, p99 128,5 ms, ≈ 645 checkout/giây.
  - ADR-002 (Context / Decision / Consequences như ADR-001): tách Inventory/Payment trước; database-per-service trong một container; không Eureka/Config Server; gateway là module riêng (Web MVC), làm gì/không làm gì; client credentials cho gọi nội bộ; hợp đồng do bên gọi giữ, không module DTO chung; Inventory tạo dòng tồn kho khi cần.
  - Journal: bảng thang đo K5 (4 mức + extra nếu có) kèm giải thích từng mức khác mức trước; app nào hết thread trước ở mức 1; so sánh baseline; M1 (kèm lệnh tái hiện và test), M2–M4; virtual threads thay đổi lỗi dây chuyền thế nào.
  - README: dòng Trạng thái "Giai đoạn 3/8"; sơ đồ mermaid mới (gateway, monolith, inventory, payment, web, keycloak); bảng cổng; mục "Chế độ chaos" (lệnh, K5, demo M1); ghi chú **`docker compose down -v`** khi nâng từ giai đoạn 2; mục Phát triển: chạy monolith ở 8090, hai service, gateway.
  - Thiết kế tổng mục 9: giai đoạn 3 ✅, tiêu chí hoàn thành giai đoạn 3, K5 đạt, nợ đã trả (Compose profiles), nợ mới (M1–M4 chờ giai đoạn 4), bỏ dòng nợ "Nếu tạo tồn kho từ `ProductCreated` thất bại..." (không còn listener).

- [ ] **Step 1: Chạy baseline qua gateway**, lưu số liệu.
- [ ] **Step 2: Viết ADR-002, journal, README, mục 9.**
- [ ] **Step 3: Kiểm tra** `docker compose down -v && docker compose up -d --build && bash scripts/seed-demo.sh && bash scripts/smoke.sh` theo đúng README — Expected: `SMOKE OK`; mọi link tương đối trong file đã sửa mở được.
- [ ] **Step 4: Commit** — `docs: phase 3 measurements, ADR-002, journal and README`
