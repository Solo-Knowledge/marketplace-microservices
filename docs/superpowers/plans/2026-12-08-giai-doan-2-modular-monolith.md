# Giai đoạn 2 — Modular monolith hoàn chỉnh Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Biến app giai đoạn 1 thành modular monolith có ranh giới được kiểm tra (Spring Modulith), thêm Inventory, Payment (giả lập), Cart, Order với checkout end-to-end (mỗi shop một đơn, mỗi đơn một transaction) trong một database, phân quyền người mua/người bán qua Keycloak, và đo baseline bằng k6.

**Architecture:** Mỗi package cấp một dưới `com.marketplace` là một module Modulith (`catalog`, `inventory`, `payment`, `cart`, `order`, `common` mở). Module gọi nhau đồng bộ chỉ qua kiểu `public` ở package gốc của module; mọi thứ khác package-private. Một domain event nội bộ (`ProductCreated` → Inventory) đi qua event publication registry của Modulith (JDBC) — tiền thân của Transactional Outbox ở giai đoạn 4. Checkout do `order` điều phối: nhóm giỏ theo shop, mỗi nhóm chạy một `TransactionTemplate` (giữ hàng → thu tiền → chốt/trả hàng), xung đột optimistic lock thì chạy lại.

**Tech Stack:** Java 25, Spring Boot 4.1.3, Spring Modulith 2.1.x (BOM), Spring Security OAuth2 Resource Server, Keycloak 26.8, PostgreSQL 18, Flyway, JUnit 5 + Testcontainers + `spring-security-test`, Awaitility, k6 (`grafana/k6` qua Docker).

**Spec:** `docs/superpowers/specs/2026-12-08-marketplace-microservices-design.md` (mục 2, 4, 6.1–6.3.1, 6.4, 6.7, 7 — Giai đoạn 2)

## Global Constraints

- Giữ nguyên mọi ràng buộc chung của giai đoạn 1 (Java 25, Maven Wrapper, Postgres thật qua Testcontainers, không commit secret, lỗi API luôn `application/problem+json`, ID `UUID`, `docker compose up` là chạy).
- Nhóm công nghệ của giai đoạn này: **Spring Modulith, domain event nội bộ, transaction JPA, optimistic locking, Spring Security + OAuth2 Resource Server với Keycloak**. Không thêm Kafka, Redis, Resilience4j, springdoc.
- Spring Modulith: dùng nhánh tương thích Boot 4.1 (**2.1.x**, mới nhất hiện có 2.1.3). Ở Task 1 xác minh bằng bảng tương thích trong tài liệu Spring Modulith; nếu 2.1.x không hỗ trợ Boot 4.1 thì dùng bản ghi trong bảng.
- **Một database** `marketplace` (spec 7, giai đoạn 2). Bảng của module nào chỉ module đó đọc/ghi; **không tạo FK giữa bảng của hai module khác nhau** (để giai đoạn 3 tách DB không phải gỡ).
- Ranh giới module: `ApplicationModules.of(MarketplaceApplication.class).verify()` phải pass; không có vòng phụ thuộc giữa module.
- Người dùng định danh bằng claim `sub` của JWT (kiểu `String`); vai trò lấy từ realm role Keycloak `buyer`, `seller` → `ROLE_BUYER`, `ROLE_SELLER`.
- Mật khẩu người dùng demo trong file realm Keycloak là dữ liệu demo cục bộ, ghi rõ trong README; mật khẩu admin Keycloak lấy từ biến môi trường có mặc định dev (giống `POSTGRES_PASSWORD`).
- Vòng đời đơn ở giai đoạn này: `PENDING → RESERVED → PAID → SELLER_CONFIRMED`, hoặc `CANCELLED` (spec 6.3.1). `SHIPPING`/`DELIVERED` chưa thêm (chưa có Shipping).
- Mỗi checkout tạo **N đơn độc lập, mỗi shop một đơn**, chung `checkoutId`; đơn shop A hỏng không ảnh hưởng đơn shop B; phản hồi trả trạng thái từng đơn (spec 6.3.1).
- Người bán chỉ xác nhận đơn **sau khi đã thanh toán**, không từ chối đơn (spec 6.3.1).

## Review Focus

- **Hai người cùng mua đơn vị hàng cuối cùng**: không được bán vượt, `available` không bao giờ âm → `CHECK (available >= 0)` trong DB + test `concurrentCheckouts_neverOversell` (Task 7).
- **Giá đổi giữa lúc bỏ giỏ và lúc checkout**: đơn dùng giá tại thời điểm checkout và lưu snapshot tên + giá vào dòng đơn → test `checkout_usesPriceAtCheckoutTime` (Task 7).
- **Sản phẩm bị xoá khi đang nằm trong giỏ**: checkout trả 422 nêu rõ sản phẩm, không tạo đơn nào, không 500 → test `checkout_withDeletedProduct_returns422AndCreatesNoOrder` (Task 7).
- **Người bán sửa shop/sản phẩm/tồn kho của shop khác**: 403, không thay đổi dữ liệu → test `updateProduct_ofAnotherSellersShop_returns403` (Task 2), `setStock_ofAnotherSellersProduct_returns403` (Task 3).
- **Người mua xem đơn của người khác**: 404 (không để lộ là đơn tồn tại) → test `getOrder_ofAnotherBuyer_returns404` (Task 8).

---

## Cấu trúc file

```
monolith/pom.xml                                          # + modulith, security, oauth2-resource-server, security-test, awaitility
monolith/src/main/java/com/marketplace/
  common/package-info.java                                # @ApplicationModule(type = OPEN)
  common/error/UnprocessableException.java                # -> 422
  common/security/{SecurityConfig,KeycloakRealmRoleConverter,ProblemDetailAuthHandlers,CurrentUser}.java
  catalog/CatalogApi.java, ProductSnapshot.java, ProductCreated.java   # public API của catalog
  catalog/CatalogApiImpl.java                             # package-private
  inventory/InventoryApi.java, ReservationLine.java, ReservationResult.java   # public
  inventory/{StockItem,StockItemRepository,Reservation,ReservationRepository,InventoryService,InventoryController,InventoryDtos,ProductCreatedListener}.java
  payment/PaymentApi.java, PaymentResult.java             # public
  payment/{Payment,PaymentRepository,PaymentService,FakePaymentGateway,PaymentProperties}.java
  cart/CartApi.java, CartLine.java                        # public
  cart/{CartItem,CartItemRepository,CartService,CartController,CartDtos}.java
  order/{Order,OrderLine,OrderStatus,CancelReason,OrderRepository,CheckoutService,OrderPlacer,OrderService,CheckoutController,OrderController,OrderDtos}.java
monolith/src/main/resources/db/migration/
  V3__add_shop_owner.sql
  V4__create_event_publication.sql
  V5__create_inventory.sql
  V6__create_reservations.sql
  V7__create_payments.sql
  V8__create_cart.sql
  V9__create_orders.sql
monolith/src/test/java/com/marketplace/
  ModularityTests.java
  TestUsers.java                                          # RequestPostProcessor buyer(sub)/seller(sub)
  common/security/SecurityTests.java
  inventory/{InventoryApiTests,InventoryServiceTests}.java
  payment/PaymentServiceTests.java
  cart/CartApiTests.java
  order/{CheckoutTests,ConcurrentCheckoutTests,OrderApiTests}.java
keycloak/marketplace-realm.json
compose.yaml, .env.example, scripts/smoke.sh, http/{catalog,checkout}.http
scripts/k6/checkout-baseline.js, scripts/k6/run-baseline.sh
docs/adr/0001-start-with-modular-monolith.md
docs/journal/phase-2-modular-monolith.md
README.md
```

---

### Task 1: Spring Modulith và kiểm tra ranh giới module

**Files:**
- Modify: `pom.xml` (import `spring-modulith-bom`), `monolith/pom.xml`
- Create: `monolith/src/main/java/com/marketplace/common/package-info.java`
- Test: `monolith/src/test/java/com/marketplace/ModularityTests.java`

**Interfaces:**
- Produces: dependency `spring-modulith-starter-core`, `spring-modulith-starter-jdbc` (registry, dùng từ Task 3), test `spring-modulith-starter-test`; `common` là module OPEN (mọi module được dùng `common.error`, `common.web`, `common.security`).

- [ ] **Step 1: Xác minh phiên bản** — mở bảng tương thích Spring Modulith ↔ Boot, ghi phiên bản chọn vào `<spring-modulith.version>` của `pom.xml` gốc, import `spring-modulith-bom` trong `<dependencyManagement>`.
- [ ] **Step 2: Viết test**

```java
class ModularityTests {
    static final ApplicationModules modules = ApplicationModules.of(MarketplaceApplication.class);

    @Test void verifiesModuleBoundaries() { modules.verify(); }

    @Test void writesModuleDocumentation() {
        new Documenter(modules).writeModulesAsPlantUml().writeIndividualModulesAsPlantUml();
    }
}
```

- [ ] **Step 3: Chạy** `./mvnw -B -pl monolith test -Dtest=ModularityTests` — Expected: FAIL vì `catalog` dùng kiểu trong `common.web`/`common.error` (sub-package bị coi là internal).
- [ ] **Step 4:** Tạo `common/package-info.java` với `@org.springframework.modulith.ApplicationModule(type = ApplicationModule.Type.OPEN)`.
- [ ] **Step 5: Chạy toàn bộ** `./mvnw -B verify` — Expected: mọi test pass; `monolith/target/spring-modulith-docs/` có file `.puml`.
- [ ] **Step 6: Commit** — `build: add Spring Modulith and verify module boundaries`

---

### Task 2: Xác thực, phân quyền và chủ sở hữu shop

**Files:**
- Modify: `monolith/pom.xml` (`spring-boot-starter-security`, `spring-boot-starter-oauth2-resource-server`, test `spring-security-test`), `application.yml`
- Create: `common/security/{SecurityConfig,KeycloakRealmRoleConverter,ProblemDetailAuthHandlers,CurrentUser}.java`
- Create: `db/migration/V3__add_shop_owner.sql`
- Modify: `catalog/{Shop,ShopService,ShopController,ShopDtos,ProductService,ProductController}.java`
- Create: `monolith/src/test/java/com/marketplace/TestUsers.java`, `common/security/SecurityTests.java`
- Modify: `catalog/{ShopApiTests,ProductApiTests,ConcurrentWriteTests}.java` (gửi kèm người dùng)

**Interfaces:**
- Produces:
  - `KeycloakRealmRoleConverter implements Converter<Jwt, Collection<GrantedAuthority>>`: đọc `realm_access.roles`, map `buyer`→`ROLE_BUYER`, `seller`→`ROLE_SELLER`, bỏ role khác.
  - `public final class CurrentUser { public static String id(); }` — trả `sub` của JWT trong `SecurityContextHolder`.
  - `TestUsers.buyer(String sub)`, `TestUsers.seller(String sub)` trả `RequestPostProcessor` (dựa trên `SecurityMockMvcRequestPostProcessors.jwt().jwt(j -> j.subject(sub)).authorities(...)`).
  - `Shop` thêm `ownerId String`; `ShopResponse` thêm `ownerId`. `ShopService.requireOwned(UUID shopId, String userId)` → `NotFoundException` nếu không có, `AccessDeniedException` nếu không phải chủ.
  - Luật truy cập (trong `SecurityConfig`, stateless, tắt CSRF):

    | Đường dẫn | Quyền |
    |---|---|
    | `GET /api/shops/**`, `GET /api/products/**`, `GET /api/inventory/**`, `/actuator/health/**` | công khai |
    | `POST/PUT/DELETE /api/shops/**`, `/api/products/**`; `PUT /api/inventory/**`; `POST /api/orders/*/confirm`; `GET /api/seller/**` | `SELLER` |
    | `/api/cart/**`, `POST /api/checkout`, `GET /api/orders/**` | `BUYER` |
    | còn lại | `denyAll` |
  - 401/403 trả `application/problem+json` qua `ProblemDetailAuthHandlers` (implements `AuthenticationEntryPoint` và `AccessDeniedHandler`); `AccessDeniedException` ném từ service cũng ra 403 ProblemDetail (thêm handler vào `ApiExceptionHandler`, trước handler `Exception`).
  - `application.yml`: `spring.security.oauth2.resourceserver.jwt.issuer-uri: ${KEYCLOAK_ISSUER:http://localhost:8180/realms/marketplace}` và `jwk-set-uri: ${KEYCLOAK_JWKS:http://localhost:8180/realms/marketplace/protocol/openid-connect/certs}` (đặt cả hai để app không gọi discovery lúc khởi động và issuer vẫn được kiểm tra — xác minh hành vi này trong tài liệu Spring Boot khi làm).

- [ ] **Step 1: Migration `V3__add_shop_owner.sql`** — thêm `owner_id VARCHAR(64) NOT NULL DEFAULT 'legacy'` rồi `ALTER COLUMN owner_id DROP DEFAULT`; index `idx_shops_owner (owner_id)`.
- [ ] **Step 2: Viết test thất bại `SecurityTests`**

```java
@Test void createShop_withoutToken_returns401Problem()         // 401, content-type problem+json
@Test void createShop_asBuyer_returns403Problem()              // with(buyer("b1")) → 403 problem+json
@Test void listShops_withoutToken_returns200()
@Test void health_withoutToken_returns200()
@Test void realmRoles_areMappedToAuthorities()                 // unit test converter: {"realm_access":{"roles":["seller","offline_access"]}} → chỉ ROLE_SELLER
```
- [ ] **Step 3: Thêm test sở hữu vào `ShopApiTests`/`ProductApiTests`**

```java
@Test void createShop_setsOwnerFromToken()                      // seller("s1") → $.ownerId "s1"
@Test void renameShop_ofAnotherSeller_returns403()              // tạo bởi s1, PUT bởi s2 → 403, tên không đổi
@Test void updateProduct_ofAnotherSellersShop_returns403()      // product của shop s1, PUT bởi s2 → 403
@Test void createProduct_inAnotherSellersShop_returns403()
```
Cập nhật mọi request ghi trong test giai đoạn 1 thành `.with(seller("s1"))`.
- [ ] **Step 4: Chạy** `./mvnw -B -pl monolith test` — Expected: FAIL (chưa có security).
- [ ] **Step 5: Cài đặt** converter, `SecurityConfig` (bean `SecurityFilterChain` + `JwtAuthenticationConverter` dùng converter trên), handler 401/403, `ownerId` trong Shop; `ShopService.rename/delete` và `ProductService.create/update/delete` gọi `requireOwned(shopId, CurrentUser.id())`.
- [ ] **Step 6: Chạy** `./mvnw -B verify` — Expected: pass, kể cả `ModularityTests`.
- [ ] **Step 7: Commit** — `feat(security): JWT resource server with buyer/seller roles and shop ownership`

---

### Task 3: Catalog public API, event `ProductCreated` và tồn kho

**Files:**
- Create: `catalog/{CatalogApi,CatalogApiImpl,ProductSnapshot,ProductCreated}.java`; Modify: `catalog/ProductService.java`
- Create: `db/migration/V4__create_event_publication.sql`, `V5__create_inventory.sql`
- Create: `inventory/{StockItem,StockItemRepository,InventoryService,InventoryController,InventoryDtos,ProductCreatedListener}.java`
- Modify: `application.yml`
- Test: `inventory/InventoryApiTests.java`

**Interfaces:**
- Consumes: `ShopService.requireOwned`, `CurrentUser`, `TestUsers` (Task 2).
- Produces:
  - `public record ProductSnapshot(UUID productId, UUID shopId, String name, BigDecimal price)`.
  - `public interface CatalogApi { Map<UUID, ProductSnapshot> findProducts(Collection<UUID> ids); boolean isShopOwner(UUID shopId, String userId); }` — id không tồn tại thì vắng mặt trong map.
  - `public record ProductCreated(UUID productId, UUID shopId)` — `ProductService.create` phát qua `ApplicationEventPublisher` trong cùng transaction.
  - `StockItem` (`productId UUID` là PK, `shopId`, `available int`, `reserved int`, `@Version long version`, `updatedAt`).
  - `ProductCreatedListener` với `@ApplicationModuleListener void on(ProductCreated event)` tạo `StockItem(available = 0)`, bỏ qua nếu đã có (idempotent — registry có thể gửi lại).
  - REST: `GET /api/inventory/{productId}` → `{productId, shopId, available}`; `PUT /api/inventory/{productId}` body `{"available": n}` (`@NotNull @Min(0) @Max(1_000_000)`) → 200; chỉ chủ shop (`CatalogApi.isShopOwner`).
- `V4`: sao chép nguyên văn `schema-postgresql.sql` trong jar `spring-modulith-events-jdbc` của phiên bản đã chọn (không tự viết lại cột). `application.yml`: `spring.modulith.events.jdbc.schema-initialization.enabled: false`, `spring.modulith.events.republish-outstanding-events-on-restart: true`.
- `V5`: bảng `stock_items(product_id UUID PK, shop_id UUID NOT NULL, available INT NOT NULL CHECK (available >= 0), reserved INT NOT NULL DEFAULT 0 CHECK (reserved >= 0), version BIGINT NOT NULL, updated_at TIMESTAMPTZ NOT NULL)` — **không** FK sang `products`.

- [ ] **Step 1: Viết test thất bại `InventoryApiTests`**

```java
@Test void createProduct_eventuallyCreatesStockItemWithZero()  // POST product → await().atMost(5s): GET /api/inventory/{id} 200, $.available 0
@Test void setStock_byOwner_returns200()                         // PUT {"available":7} → GET trả 7
@Test void setStock_ofAnotherSellersProduct_returns403()          // seller s2 → 403, available giữ nguyên
@Test void setStock_negative_returns400WithFieldError()           // {"available":-1} → 400, $.errors[0].field "available"
@Test void getStock_unknownProduct_returns404()
@Test void eventPublication_isCompleted()                          // sau khi stock item xuất hiện: IncompleteEventPublications / bảng event_publication không còn bản ghi chưa hoàn thành
```
- [ ] **Step 2: Chạy** `-Dtest=InventoryApiTests` — Expected: FAIL.
- [ ] **Step 3: Cài đặt** theo Interfaces.
- [ ] **Step 4: Chạy** `./mvnw -B verify` — Expected: pass; `ModularityTests` cho thấy `inventory → catalog`.
- [ ] **Step 5: Commit** — `feat(inventory): stock per product created from ProductCreated event`

---

### Task 4: Giữ hàng, chốt và trả hàng với optimistic locking

**Files:**
- Create: `inventory/{InventoryApi,ReservationLine,ReservationResult,Reservation,ReservationRepository}.java`; Modify: `inventory/InventoryService.java`; Create: `db/migration/V6__create_reservations.sql`
- Test: `inventory/InventoryServiceTests.java`

**Interfaces:**
- Produces:
  - `public record ReservationLine(UUID productId, int quantity)`.
  - `public sealed interface ReservationResult permits Reserved, Insufficient` với `record Reserved()` và `record Insufficient(List<UUID> productIds)`.
  - `public interface InventoryApi { ReservationResult reserve(UUID orderId, List<ReservationLine> lines); void commit(UUID orderId); void release(UUID orderId); }` — chạy **trong transaction của bên gọi** (`Propagation.MANDATORY`). `reserve` kiểm tra mọi dòng trước, thiếu thì trả `Insufficient` **không thay đổi gì và không ném exception** (để không đánh dấu rollback-only transaction của Order). Đủ thì `available -= q`, `reserved += q`, ghi `Reservation` mỗi dòng trạng thái `RESERVED`. `commit`: `reserved -= q`, trạng thái `COMMITTED`. `release`: `available += q`, `reserved -= q`, trạng thái `RELEASED`. Gọi `commit`/`release` hai lần là no-op.
  - Xung đột ghi đồng thời lộ ra dưới dạng `ObjectOptimisticLockingFailureException` lúc flush (không bắt ở đây — Task 7 chạy lại).
- `V6`: bảng `reservations(id UUID PK, order_id UUID NOT NULL, product_id UUID NOT NULL, quantity INT NOT NULL CHECK (quantity > 0), status VARCHAR(16) NOT NULL, created_at TIMESTAMPTZ NOT NULL, UNIQUE (order_id, product_id))`.

- [ ] **Step 1: Viết test thất bại** (gọi `InventoryApi` trong `TransactionTemplate`):

```java
@Test void reserve_decrementsAvailableAndIncrementsReserved()  // stock 5, reserve 2 → available 3, reserved 2
@Test void reserve_whenAnyLineShort_changesNothing()            // A=5, B=1; reserve A2,B2 → Insufficient([B]), A vẫn 5
@Test void reserve_unknownProduct_isInsufficient()
@Test void commit_clearsReserved()                               // → available 3, reserved 0
@Test void release_returnsStock()                                // → available 5, reserved 0
@Test void releaseTwice_isNoOp()
@Test void concurrentReserve_onSameRow_oneFailsWithOptimisticLock() // hai transaction đọc cùng version, lần commit thứ hai ném ObjectOptimisticLockingFailureException
@Test void reserve_outsideTransaction_fails()                    // IllegalTransactionStateException
```
- [ ] **Step 2: Chạy** `-Dtest=InventoryServiceTests` — Expected: FAIL.
- [ ] **Step 3: Cài đặt.**
- [ ] **Step 4: Chạy** `./mvnw -B verify` — Expected: pass.
- [ ] **Step 5: Commit** — `feat(inventory): reserve, commit and release stock with optimistic locking`

---

### Task 5: Payment giả lập

**Files:**
- Create: `payment/{PaymentApi,PaymentResult,Payment,PaymentRepository,PaymentService,FakePaymentGateway,PaymentProperties}.java`, `db/migration/V7__create_payments.sql`
- Modify: `application.yml`
- Test: `payment/PaymentServiceTests.java`

**Interfaces:**
- Produces:
  - `public sealed interface PaymentResult permits Succeeded, Declined` với `record Succeeded(UUID paymentId)`, `record Declined(UUID paymentId, String reason)`.
  - `public interface PaymentApi { PaymentResult charge(UUID orderId, String buyerId, BigDecimal amount); }` — `Propagation.MANDATORY`; luôn lưu một `Payment` (`SUCCEEDED` hoặc `DECLINED`); không ném exception khi bị từ chối.
  - `FakePaymentGateway`: từ chối khi `amount > marketplace.payment.fake.decline-above` (mặc định `10000.00`, `@ConfigurationProperties` record `PaymentProperties`), lý do `"Amount exceeds fake card limit"`. Quy tắc tất định để test và demo K1 không cần cấu hình riêng.
- `V7`: `payments(id UUID PK, order_id UUID NOT NULL CONSTRAINT uk_payments_order UNIQUE, buyer_id VARCHAR(64) NOT NULL, amount NUMERIC(14,2) NOT NULL CHECK (amount > 0), status VARCHAR(16) NOT NULL, decline_reason VARCHAR(200), created_at TIMESTAMPTZ NOT NULL)`. Unique `order_id` là nền cho K3 ở giai đoạn 5.

- [ ] **Step 1: Viết test thất bại**

```java
@Test void charge_underLimit_succeedsAndRecordsPayment()   // 9999.99 → Succeeded, bản ghi SUCCEEDED
@Test void charge_overLimit_isDeclinedAndRecorded()          // 10000.01 → Declined, reason như trên, bản ghi DECLINED
@Test void charge_atLimit_succeeds()                         // 10000.00 → Succeeded
@Test void charge_sameOrderTwice_violatesUniqueConstraint()  // lần 2 → DataIntegrityViolationException
```
- [ ] **Step 2: Chạy** — Expected: FAIL. **Step 3: Cài đặt.** **Step 4:** `./mvnw -B verify` pass.
- [ ] **Step 5: Commit** — `feat(payment): fake payment gateway with recorded attempts`

---

### Task 6: Giỏ hàng

**Files:**
- Create: `cart/{CartApi,CartLine,CartItem,CartItemRepository,CartService,CartController,CartDtos}.java`, `db/migration/V8__create_cart.sql`
- Test: `cart/CartApiTests.java`

**Interfaces:**
- Consumes: `CatalogApi.findProducts` (Task 3), `CurrentUser`, `TestUsers`.
- Produces:
  - `public record CartLine(UUID productId, int quantity)`.
  - `public interface CartApi { List<CartLine> linesOf(String buyerId); void removeProducts(String buyerId, Collection<UUID> productIds); }`.
  - REST (người mua hiện tại):
    - `PUT /api/cart/items/{productId}` body `{"quantity": n}` (`@Min(1) @Max(99)`) → 200 trả giỏ; đặt (không cộng dồn) số lượng; sản phẩm không tồn tại → 404.
    - `DELETE /api/cart/items/{productId}` → 204 (không có cũng 204).
    - `GET /api/cart` → `{items:[{productId, shopId, name, unitPrice, quantity, lineTotal}], total}`; giá lấy **hiện tại** từ catalog; dòng có sản phẩm đã bị xoá trả `available: false`, `unitPrice: null`, không tính vào `total`.
- `V8`: `cart_items(buyer_id VARCHAR(64), product_id UUID, quantity INT NOT NULL CHECK (quantity BETWEEN 1 AND 99), added_at TIMESTAMPTZ NOT NULL, PRIMARY KEY (buyer_id, product_id))` — không FK sang `products`.

- [ ] **Step 1: Viết test thất bại**

```java
@Test void putItem_thenGetCart_showsLineAndTotal()            // price 19.99 × 3 → lineTotal 59.97, total 59.97
@Test void putItem_twice_setsQuantityNotAdds()
@Test void putItem_unknownProduct_returns404()
@ParameterizedTest @ValueSource(ints = {0, -1, 100}) void putItem_invalidQuantity_returns400(int q)
@Test void cart_isPerBuyer()                                   // b1 thêm, b2 GET → rỗng
@Test void getCart_withDeletedProduct_marksLineUnavailable()
@Test void cart_asSeller_returns403()
```
- [ ] **Step 2–4:** chạy (FAIL) → cài đặt → `./mvnw -B verify` pass.
- [ ] **Step 5: Commit** — `feat(cart): per-buyer cart priced from catalog`

---

### Task 7: Order và checkout end-to-end

**Files:**
- Create: `order/{Order,OrderLine,OrderStatus,CancelReason,OrderRepository,CheckoutService,OrderPlacer,CheckoutController,OrderDtos}.java`, `db/migration/V9__create_orders.sql`
- Create: `common/error/UnprocessableException.java`; Modify: `common/web/ApiExceptionHandler.java` (→ 422)
- Test: `order/CheckoutTests.java`, `order/ConcurrentCheckoutTests.java`

**Interfaces:**
- Consumes: `CartApi` (Task 6), `CatalogApi` (Task 3), `InventoryApi` (Task 4), `PaymentApi` (Task 5).
- Produces:
  - `enum OrderStatus { PENDING, RESERVED, PAID, SELLER_CONFIRMED, CANCELLED }`, `enum CancelReason { OUT_OF_STOCK, PAYMENT_DECLINED, CONTENTION }`.
  - `Order` (`id`, `checkoutId`, `buyerId`, `shopId`, `status`, `cancelReason` nullable, `total`, `@Version version`, `createdAt`, `updatedAt`) với `@OneToMany(cascade = ALL)` `OrderLine` (`productId`, `productName`, `unitPrice`, `quantity`) — tên và giá là **snapshot** lúc checkout. Chuyển trạng thái chỉ qua method của `Order` (`markReserved()`, `markPaid()`, `cancel(CancelReason)`, `confirmBySeller()`), sai trạng thái nguồn → `ConflictException`.
  - `POST /api/checkout` (không body) → 200 `{checkoutId, orders:[{orderId, shopId, status, cancelReason, total}]}`.
  - Giỏ rỗng → 422 `"Cart is empty"`; có sản phẩm đã bị xoá → 422, `detail` liệt kê `productId`, **không tạo đơn nào**.
- Thuật toán `CheckoutService.checkout(String buyerId)` (không `@Transactional`):
  1. `lines = cartApi.linesOf(buyerId)`; `snapshots = catalogApi.findProducts(ids)`; kiểm tra rỗng/thiếu như trên.
  2. Nhóm theo `shopId`, mỗi nhóm gọi `OrderPlacer.place(checkoutId, buyerId, shopId, lines, snapshots)`: một `TransactionTemplate` — tạo `Order` PENDING → `inventoryApi.reserve` (`Insufficient` → `cancel(OUT_OF_STOCK)`, lưu, xong) → `markReserved` → `paymentApi.charge(total)` → `Succeeded`: `inventoryApi.commit`, `markPaid`; `Declined`: `inventoryApi.release`, `cancel(PAYMENT_DECLINED)`.
  3. `ObjectOptimisticLockingFailureException` → chạy lại cả transaction của nhóm đó, tối đa **3 lần**; hết lượt thì lưu đơn `CANCELLED/CONTENTION` trong transaction mới.
  4. `cartApi.removeProducts(buyerId, productIdsOfPaidOrders)` — dòng của đơn bị huỷ vẫn ở lại giỏ để người mua thử lại.
- `V9`: `orders` (index `(buyer_id, created_at DESC)`, `(shop_id, created_at DESC)`, `CHECK (total > 0)`), `order_lines(id, order_id FK → orders ON DELETE CASCADE, product_id, product_name, unit_price NUMERIC(14,2), quantity INT CHECK (quantity > 0))` — FK chỉ trong nội bộ module.

- [ ] **Step 1: Viết test thất bại `CheckoutTests`** (dữ liệu dựng qua API với `seller(...)`/`buyer(...)`):

```java
@Test void checkout_singleShop_paysAndEmptiesCart()               // stock 5, mua 2 → PAID, available 3, reserved 0, GET /api/cart rỗng
@Test void checkout_twoShops_createsOneOrderPerShopWithSameCheckoutId()
@Test void checkout_oneShopOutOfStock_otherShopStillPaid()         // shop A stock 0, shop B đủ → A CANCELLED/OUT_OF_STOCK, B PAID; giỏ chỉ còn dòng của A
@Test void checkout_paymentDeclined_releasesStockAndCancels()      // giá 20000.00 → CANCELLED/PAYMENT_DECLINED, available trở lại như cũ (K1 bản monolith)
@Test void checkout_usesPriceAtCheckoutTime()                      // thêm giỏ lúc 10.00, sửa giá 12.00 → total 12.00, line unitPrice 12.00
@Test void checkout_withDeletedProduct_returns422AndCreatesNoOrder()
@Test void checkout_emptyCart_returns422()
@Test void checkout_asSeller_returns403()
```
- [ ] **Step 2: Viết test thất bại `ConcurrentCheckoutTests`**

```java
@Test void concurrentCheckouts_neverOversell() {
    // stock 3; 10 buyer khác nhau mỗi người giỏ 1 đơn vị; 10 luồng cùng POST /api/checkout (CountDownLatch xuất phát cùng lúc)
    // → đúng 3 đơn PAID, 7 đơn CANCELLED (OUT_OF_STOCK hoặc CONTENTION), available 0, reserved 0, không response 5xx
}
```
- [ ] **Step 3: Chạy** `-Dtest='CheckoutTests,ConcurrentCheckoutTests'` — Expected: FAIL.
- [ ] **Step 4: Cài đặt** theo Interfaces và thuật toán.
- [ ] **Step 5: Chạy** `./mvnw -B verify` — Expected: pass; `ModularityTests` không có vòng (`order → cart, catalog, inventory, payment`).
- [ ] **Step 6: Commit** — `feat(order): checkout with one order per shop in its own transaction`

---

### Task 8: Xem đơn và người bán xác nhận

**Files:**
- Create: `order/{OrderService,OrderController}.java`; Modify: `order/OrderDtos.java`, `order/OrderRepository.java`
- Test: `order/OrderApiTests.java`

**Interfaces:**
- Consumes: `Order` (Task 7), `CatalogApi.isShopOwner`.
- Produces:
  - `GET /api/orders?page&size` — đơn của người mua hiện tại, mới nhất trước, `PageResponse`.
  - `GET /api/orders/{id}` — có dòng đơn; không phải của người mua hiện tại → **404**.
  - `GET /api/seller/shops/{shopId}/orders?status&page&size` — chỉ chủ shop (khác → 403).
  - `POST /api/orders/{id}/confirm` — chủ shop của đơn; `PAID → SELLER_CONFIRMED` → 200; trạng thái khác → 409; không phải chủ → 403.

- [ ] **Step 1: Viết test thất bại**

```java
@Test void listOrders_returnsOnlyMyOrdersNewestFirst()
@Test void getOrder_ofAnotherBuyer_returns404()
@Test void sellerListsOrdersOfOwnShop_filteredByStatus()
@Test void sellerListsOrdersOfAnotherShop_returns403()
@Test void confirm_paidOrder_becomesSellerConfirmed()
@Test void confirm_cancelledOrder_returns409()
@Test void confirm_twice_returns409()
@Test void confirm_byOtherSeller_returns403()
```
- [ ] **Step 2–4:** chạy (FAIL) → cài đặt → `./mvnw -B verify` pass.
- [ ] **Step 5: Commit** — `feat(order): order history and seller confirmation`

---

### Task 9: Keycloak trong Compose, smoke test và bộ request demo

**Files:**
- Create: `keycloak/marketplace-realm.json`, `http/checkout.http`
- Modify: `compose.yaml`, `.env.example`, `scripts/smoke.sh`, `http/catalog.http`, `.github/workflows/ci.yml` (nếu cần thời gian chờ dài hơn)

**Interfaces:**
- Realm `marketplace`: realm role `buyer`, `seller`; client công khai `marketplace-cli` bật Direct Access Grants (chỉ cho dev/demo, ghi trong README); người dùng `seller1`, `seller2` (role seller), `buyer1`, `buyer2` (role buyer), `buyer01`…`buyer20` cho load test; mật khẩu = tên người dùng. Access token sống 30 phút.
- `compose.yaml`: service `keycloak` image `quay.io/keycloak/keycloak:26.8.2`, lệnh `start-dev --import-realm`, mount `./keycloak:/opt/keycloak/data/import:ro`, cổng `8180:8080`, `KC_HOSTNAME=http://localhost:8180`, `KC_HOSTNAME_BACKCHANNEL_DYNAMIC=true`, `KC_HEALTH_ENABLED=true`, admin từ `KEYCLOAK_ADMIN_PASSWORD` (mặc định dev), `mem_limit: 768m`, healthcheck. App thêm `KEYCLOAK_JWKS=http://keycloak:8080/realms/marketplace/protocol/openid-connect/certs` (issuer giữ `http://localhost:8180/...` khớp token lấy từ host) và `depends_on: keycloak: condition: service_healthy`.
- `scripts/smoke.sh`: hàm `token USER` lấy token bằng password grant; luồng: seller1 tạo 2 shop, mỗi shop 1 sản phẩm (shop thứ hai giá 20000.00) + đặt tồn kho → buyer1 bỏ giỏ cả hai → checkout → kỳ vọng 2 đơn cùng `checkoutId`: một `PAID`, một `CANCELLED/PAYMENT_DECLINED` → seller1 confirm đơn PAID → `SELLER_CONFIRMED`; thêm kiểm tra 401 khi không có token.

- [ ] **Step 1:** Sửa `smoke.sh` theo luồng trên; chạy với stack cũ — Expected: `SMOKE FAILED` (chưa có Keycloak).
- [ ] **Step 2:** Viết realm, cập nhật `compose.yaml`, `.env.example`, `http/*.http`.
- [ ] **Step 3:** `docker compose down -v && docker compose up -d --build && bash scripts/smoke.sh` — Expected: `SMOKE OK`. Kiểm tra `docker stats --no-stream` tổng RAM stack < 2 GB.
- [ ] **Step 4:** Đẩy nhánh, CI xanh cả `test` và `compose-smoke`.
- [ ] **Step 5: Commit** — `build: run Keycloak in compose and smoke-test checkout end-to-end`

---

### Task 10: Baseline k6, ADR-001, journal và README

**Files:**
- Create: `scripts/k6/checkout-baseline.js`, `scripts/k6/run-baseline.sh`, `docs/adr/0001-start-with-modular-monolith.md`, `docs/journal/phase-2-modular-monolith.md`
- Modify: `README.md`

**Interfaces:**
- `run-baseline.sh`: chạy `grafana/k6` bằng `docker run --network host` với `scripts/k6` mount vào; không cần cài k6.
- `checkout-baseline.js`: `setup()` lấy token seller1, tạo 1 shop + 20 sản phẩm giá 10.00, tồn kho 1_000_000 mỗi sản phẩm; 20 VU, mỗi VU dùng `buyer{NN}` riêng (token lấy trong setup); vòng lặp: `PUT /api/cart/items/{random product}` quantity 1 → `POST /api/checkout`; ramp 30s → giữ 2 phút → ramp-down 30s. `thresholds`: `http_req_failed < 1%`, `checks > 99%`. Tag riêng `name:checkout` để tách số đo checkout.
- Journal ghi: cấu hình máy (spec 4), phiên bản, p50/p95/p99 độ trễ checkout, throughput checkout/giây, tỉ lệ `CONTENTION` nếu có — đây là mốc so sánh cho giai đoạn 3–5.
- ADR-001 theo khuôn Context / Decision / Consequences / Alternatives (lấy từ spec mục 5); README: trạng thái "Giai đoạn 2/8", bảng API mới, bảng tài khoản demo, sơ đồ module (Mermaid, khớp output `Documenter`), mục Tiến hoá giai đoạn 2 kèm số liệu baseline.

- [ ] **Step 1:** Viết script; chạy `bash scripts/k6/run-baseline.sh` với stack đang chạy — Expected: k6 kết thúc, thresholds đạt (nếu không đạt: ghi lại và điều tra trước khi tiếp tục, không nới threshold).
- [ ] **Step 2:** Viết journal với số liệu thật từ output k6; viết ADR-001; cập nhật README.
- [ ] **Step 3: Kiểm tra tiêu chí hoàn thành giai đoạn 2** — `./mvnw -B verify` xanh (gồm `ModularityTests`); `docker compose up` + `smoke.sh` OK; có số liệu baseline; có ADR-001.
- [ ] **Step 4: Commit** — `docs: phase 2 baseline, ADR-001 and README`
