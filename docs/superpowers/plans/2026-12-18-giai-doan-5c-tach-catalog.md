# Giai đoạn 5c — Tách Catalog, monolith biến mất Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Chuyển phần còn lại của monolith thành `catalog-service` với database riêng, xoá monolith khỏi repo và khỏi stack, và đóng giai đoạn 5.

**Architecture:**
- `catalog-service` nhận nguyên code Catalog của monolith (package `com.marketplace.catalog`) và giữ nguyên hợp đồng HTTP. Database `catalog` mới có một migration duy nhất. Spring Modulith và bảng `event_publication` biến mất.
- Gateway chỉ định tuyến các đường dẫn Catalog thật sự có. Route mặc định `/api/**` bị xoá, nên đường dẫn lạ trả `404`.
- Cart, Order và Inventory vẫn gọi `/internal/products…`, chỉ đổi địa chỉ. Order đổi tên client `Monolith` thành `Catalog`.

**Tech Stack:** Java 25, Spring Boot 4.1.3 (webmvc, data-jpa, flyway, security resource server), Spring Cloud Gateway Server Web MVC, Resilience4j 2.4.0, PostgreSQL 18, Testcontainers, WireMock, Docker Compose, bash + curl + jq, k6. Không thêm thư viện nào.

**Spec:** `docs/superpowers/specs/2026-12-12-giai-doan-5-dong-thoi-va-tai-cao-design.md`: mục 5, 7.5 (phần 5c), 7.7, 7.9, 8 "5c", 9.2 và 10.

## Global Constraints

- **Không đổi URL `/api/**`** mà `web`, script và file `.http` đang dùng. Không đổi đường dẫn hay JSON của `/internal/products` và `/internal/products/{id}`.
- Không chuyển dữ liệu cũ. Lên 5c cần `docker compose down -v --remove-orphans`.
- Mỗi service một database và một user trong cùng container PostgreSQL.
- Không có module DTO dùng chung (ADR-002).
- **Không sửa migration đã có của service khác**, kể cả comment: Flyway kiểm tra checksum. `order-service/.../V1__create_orders.sql` có nhắc "monolith" và được giữ nguyên.
- Không thêm circuit breaker cho route Catalog ở gateway: đó là nợ đã ghi, nằm ngoài 5c.
- Tài liệu lịch sử giữ nguyên chữ "monolith": ADR cũ, journal cũ, spec và plan cũ, mục "Tiến hoá" của README, `scripts/k6/results/`.
- Comment trong code viết bằng tiếng Anh, tài liệu viết bằng tiếng Việt.

| Thứ | Giá trị |
|---|---|
| Module, artifactId, `spring.application.name` | `catalog-service` |
| Package, class chính | `com.marketplace.catalog`, `CatalogApplication` |
| Cổng | `8089` |
| Service trong Compose | `catalog`, `mem_limit: 384m` |
| Database, user | `catalog`, `catalog` |
| Mật khẩu database | `CATALOG_DB_PASSWORD`, mặc định `catalog` |
| Địa chỉ Catalog ở gateway, cart, order, inventory | `CATALOG_URL`, mặc định `http://localhost:8089` |
| Timeout chung của gateway (Catalog và Cart) | `GATEWAY_DEFAULT_TIMEOUT`, mặc định `10s`, thay `GATEWAY_MONOLITH_TIMEOUT` |

## Review Focus

- **Nâng cấp khi stack cũ còn chạy.** `docker compose down -v` với file mới không dừng container `monolith` đã thành orphan. Kỳ vọng: lệnh trong README dọn sạch, không còn container hay cổng 8090. Kiểm tra ở Task 4, Step 5.
- **Đổi tên instance Resilience4j nhưng sót một khối cấu hình.** App vẫn chạy, bulkhead lặng lẽ tụt từ 100 xuống 20 và K3 nhận `503`. Test `catalogCalls_keepTheirOwnBulkhead` (Task 2).
- **Đường dẫn trước đây rơi vào route mặc định** (`/api/seller/shops/{id}`, `/api/flash-sales/{id}`, đường dẫn gõ sai). Kỳ vọng: `404` ProblemDetail, không backend nào nhận request. Test `unknownApiPaths_return404_andReachNoBackend` (Task 3).
- **Catalog chết khi người mua đang xem hàng.** Kỳ vọng: `502` ProblemDetail ở `/api/products`, còn giỏ vẫn mở được. Test `catalogUnreachable_returns502Problem` (Task 3), và bước xem giỏ trong `demo-outage-recovery.sh` (Task 4).
- **Migration viết lại làm mất một ràng buộc.** `ProductService` dựa vào đúng tên `fk_products_shop` để trả `404`. Kỳ vọng: tranh chấp vẫn cho `404` và `409` như cũ. `ConcurrentWriteTests` chạy trên schema mới (Task 1).

## Cấu trúc file

```
catalog-service/                        (mới, chuyển từ monolith/ bằng git mv)
  pom.xml
  src/main/java/com/marketplace/catalog/
    CatalogApplication.java             thay MarketplaceApplication
    SecurityConfig.java, OpenApiConfig.java   từ com.marketplace.common.*
    Product*, Shop*, SellerShopController, InternalProductController   giữ nguyên
  src/main/resources/application.yml
  src/main/resources/db/migration/V1__create_catalog.sql
  src/test/java/com/marketplace/catalog/
    CatalogApplicationTests, CatalogSchemaTests (mới), SecurityTests,
    ShopApiTests, ProductApiTests, InternalProductApiTests, ConcurrentWriteTests,
    TestUsers, TestcontainersConfiguration
common/src/test/java/com/marketplace/common/web/ApiExceptionHandlerTests.java   từ monolith
monolith/                               (xoá)
order-service/  remote/{Catalog,CatalogClient,CatalogDtos}.java thay Monolith*; CatalogStubs thay MonolithStubs
gateway/        Routes, application.yml, ba lớp test
compose.yaml, Dockerfile, pom.xml, .env.example, postgres/init/01-databases.sh
scripts/        smoke.sh, seed-demo.sh, demo-outage-recovery.sh, k5-slow-inventory.sh, k6/k5-slow-inventory.js
README.md, docs/
```

Từ Task 1 đến hết Task 3, `compose.yaml` còn trỏ tới monolith nên stack chưa chạy được; kiểm tra bằng Maven. Stack chạy lại ở Task 4.

---

### Task 1: `catalog-service` thay module monolith

**Files:**
- Create: `catalog-service/` (chuyển bằng `git mv`), `V1__create_catalog.sql`, `CatalogSchemaTests.java`
- Delete: `monolith/`, gồm `ModularityTests`, `ProductCreated`, `package-info.java`, V1–V13
- Modify: `pom.xml`, `Dockerfile`, `cart-service/src/main/resources/application.yml`, `inventory-service/src/main/resources/application.yml`, `common/.../messaging/OutboxConfiguration.java` (comment), `inventory-service/.../StockApiTests.java` (comment)

**Interfaces:**
- Produces: module Maven `catalog-service` ở cổng 8089, với các endpoint `/api/products/**`, `/api/shops/**`, `GET /api/seller/shops`, `GET /internal/products?ids=…`, `GET /internal/products/{id}`, `/v3/api-docs`, `/actuator/health`. Hợp đồng giống hệt monolith.

- [ ] **Step 1: Chuyển file.**
  - `git mv monolith catalog-service`, rồi `rm -rf monolith` để bỏ thư mục `target/` còn sót (không được git theo dõi).
  - Chuyển các lớp và test vào `com.marketplace.catalog` theo bảng "Cấu trúc file"; `MarketplaceApplicationTests` thành `CatalogApplicationTests`.
  - Chuyển `ApiExceptionHandlerTests` sang `common` (cùng package `com.marketplace.common.web`), vì nó test lớp của `common`.
  - Trong `SecurityTests`, xoá `realmRoles_areMappedToAuthorities` và `tokenWithoutRealmAccess_hasNoAuthorities`: `KeycloakRealmRoleConverterTests` của `common` đã phủ.
  - Xoá `ModularityTests` và `common/package-info.java` của monolith.
  - `CatalogApplication` theo mẫu `CartApplication`: `@SpringBootApplication(scanBasePackages = {"com.marketplace.catalog", "com.marketplace.common"})`.
  - Tiêu đề OpenAPI: `Marketplace catalog`, version `phase-5c`; bean đổi tên thành `catalogOpenApi`.

- [ ] **Step 2: Sửa build.**
  - `pom.xml` gốc: module `monolith` thành `catalog-service`; xoá property `spring-modulith.version` và BOM `spring-modulith-bom`.
  - `catalog-service/pom.xml`: artifactId mới; xoá ba dependency `spring-modulith-*`.
  - `Dockerfile`: `ARG MODULE=catalog-service`, danh sách module ở comment, dòng `COPY catalog-service/pom.xml catalog-service/`, và `EXPOSE` đổi `8090` thành `8089`.

- [ ] **Step 3: Viết test schema (chưa đạt).** `CatalogSchemaTests`, `@SpringBootTest` với `TestcontainersConfiguration`:

  ```java
  @Test
  void schema_hasOnlyTheCatalogTables() {
      assertThat(jdbcTemplate.queryForList("SELECT table_name FROM information_schema.tables "
              + "WHERE table_schema = 'public' AND table_name <> 'flyway_schema_history'", String.class))
              .containsExactlyInAnyOrder("shops", "products");
  }
  ```

  Ở `ConcurrentWriteTests.setUp`, ghi rõ tên cột, vì thứ tự cột của schema mới khác:

  ```java
  jdbcTemplate.update("INSERT INTO shops (id, name, slug, owner_id, created_at, updated_at) "
          + "VALUES (?, 'Shop', 'shop', 's1', now(), now())", shopId);
  ```

- [ ] **Step 4: Chạy test để thấy nó fail.**
  Run: `./mvnw -B -pl catalog-service -am test -Dtest=CatalogSchemaTests -Dsurefire.failIfNoSpecifiedTests=false`
  Expected: FAIL, danh sách bảng còn có `event_publication`, `stock_items`, `reservations` hoặc bảng cũ khác. (Nếu context không khởi động vì `application.yml` còn cấu hình Modulith thì làm Step 5 rồi chạy lại.)

- [ ] **Step 5: Viết schema và cấu hình mới.**
  Xoá V1–V13 cũ, tạo `V1__create_catalog.sql`:

  ```sql
  CREATE TABLE shops (
      id         UUID         PRIMARY KEY,
      name       VARCHAR(100) NOT NULL,
      slug       VARCHAR(50)  NOT NULL CONSTRAINT uk_shops_slug UNIQUE,
      owner_id   VARCHAR(64)  NOT NULL,
      created_at TIMESTAMPTZ  NOT NULL,
      updated_at TIMESTAMPTZ  NOT NULL
  );
  CREATE INDEX idx_shops_owner ON shops (owner_id);

  -- ProductService recognises fk_products_shop by name: keep it when changing this table.
  CREATE TABLE products (
      id          UUID          PRIMARY KEY,
      shop_id     UUID          NOT NULL CONSTRAINT fk_products_shop REFERENCES shops (id) ON DELETE RESTRICT,
      name        VARCHAR(200)  NOT NULL,
      description VARCHAR(2000),
      price       NUMERIC(14,2) NOT NULL CONSTRAINT ck_products_price_positive CHECK (price > 0),
      created_at  TIMESTAMPTZ   NOT NULL,
      updated_at  TIMESTAMPTZ   NOT NULL
  );
  CREATE INDEX ix_products_shop_id ON products (shop_id);
  ```

  `application.yml`: cổng `8089`, tên app `catalog-service`, datasource `jdbc:postgresql://localhost:5432/catalog`, user `catalog`, mật khẩu `${CATALOG_DB_PASSWORD:catalog}`; xoá khối `spring.modulith`. Phần còn lại giữ nguyên.

- [ ] **Step 6: Bỏ event không còn ai nghe.** Xoá `ProductCreated`, lời gọi `publishEvent` và tham số `ApplicationEventPublisher` của `ProductService`. Inventory tạo dòng tồn kho khi người bán đặt lần đầu, không nghe event này.

- [ ] **Step 7: Đổi địa chỉ mặc định của hai bên gọi.** Ở cart-service và inventory-service: `${CATALOG_URL:http://localhost:8089}`. Sửa comment nhắc monolith trong `OutboxConfiguration` và `StockApiTests` thành catalog service.

- [ ] **Step 8: Chạy test.**
  Run: `./mvnw -B -pl catalog-service,common,cart-service,inventory-service -am verify`
  Expected: BUILD SUCCESS; `CatalogSchemaTests` và `ConcurrentWriteTests` xanh.
  Run: `git grep -il modulith -- '*.java' '*.yml' '*.xml' '*.sql'`
  Expected: không có kết quả.

- [ ] **Step 9: Commit.**

  ```bash
  git add -A catalog-service common cart-service inventory-service pom.xml Dockerfile
  git commit -m "feat(catalog): catalog service with its own database replaces the monolith; Spring Modulith removed"
  ```

---

### Task 2: order-service gọi Catalog

**Files:**
- Rename: `order-service/src/main/java/com/marketplace/order/remote/{Monolith,MonolithClient,MonolithDtos}.java` thành `{Catalog,CatalogClient,CatalogDtos}.java`; `order-service/src/test/java/com/marketplace/order/MonolithStubs.java` thành `CatalogStubs.java`
- Modify: `RemoteClientsConfig`, `CheckoutService`, `FlashSaleOrders`, `application.yml`, và các test `CheckoutTests`, `FlashSaleOrderTests`, `OrderApiTests`, `SellerOrderApiTests`, `InventoryStubs`
- Test: `order-service/src/test/java/com/marketplace/order/CheckoutTests.java`

**Interfaces:**
- Consumes: `GET /internal/products?ids=…` của Task 1.
- Produces: `public class Catalog { public Map<UUID, Product> products(Collection<UUID> ids) }`; group HTTP và instance Resilience4j tên `catalog`; biến `CATALOG_URL` thay `MONOLITH_URL`.

- [ ] **Step 1: Viết test chưa đạt** trong `CheckoutTests` (inject `BulkheadRegistry`):

  ```java
  // An instance missing from application.yml silently gets the default of 20, too few for K3.
  @Test
  void catalogCalls_keepTheirOwnBulkhead() {
      assertThat(bulkheads.bulkhead("catalog").getBulkheadConfig().getMaxConcurrentCalls()).isEqualTo(100);
  }
  ```

- [ ] **Step 2: Chạy test để thấy nó fail.**
  Run: `./mvnw -B -pl order-service -am test -Dtest=CheckoutTests#catalogCalls_keepTheirOwnBulkhead -Dsurefire.failIfNoSpecifiedTests=false`
  Expected: FAIL, nhận `20` thay vì `100`.

- [ ] **Step 3: Đổi tên.**
  - Lớp, biến, comment và `TARGET = "catalog"`. Log: `The catalog could not be reached: {}`. Thông báo `503` cho người dùng giữ nguyên.
  - `application.yml`: đổi khoá `monolith` thành `catalog` ở **cả bốn chỗ**: `spring.http.serviceclient`, `resilience4j.circuitbreaker.instances`, `resilience4j.bulkhead.instances`, `resilience4j.retry.instances`. Base URL: `${CATALOG_URL:http://localhost:8089}`.
  - `CatalogStubs`: hằng `CATALOG_URL = "spring.http.serviceclient.catalog.base-url"`, và `TOKEN_URI` dùng khoá mới. WireMock server trong các test đổi tên thành `catalog`.

- [ ] **Step 4: Chạy test.**
  Run: `./mvnw -B -pl order-service -am verify`
  Expected: BUILD SUCCESS.
  Run: `git grep -il monolith -- order-service`
  Expected: chỉ còn `V1__create_orders.sql` (không được sửa).

- [ ] **Step 5: Commit.**

  ```bash
  git add -A order-service
  git commit -m "refactor(order): the product client is named after the catalog service"
  ```

---

### Task 3: Gateway chỉ định tuyến đường dẫn đã biết

**Files:**
- Modify: `gateway/src/main/java/com/marketplace/gateway/Routes.java`, `RouteProxy.java` (comment), `gateway/src/main/resources/application.yml`
- Test: `GatewayRoutingTests.java`, `RateLimitTests.java`, `GatewayWithoutBreakerTests.java`

**Interfaces:**
- Consumes: các endpoint của Task 1.
- Produces: biến `CATALOG_URL` và `GATEWAY_DEFAULT_TIMEOUT`; tài liệu API ở `/v3/api-docs/catalog`; đường dẫn `/api/**` lạ trả `404`.

- [ ] **Step 1: Sửa và viết test.** Ở ba lớp test, WireMock `monolith` với `MONOLITH_URL` thành `catalog` với `CATALOG_URL`. Trong `GatewayRoutingTests`:
  - `setUp` gọi `catalog.resetAll()` trước khi đặt stub, vì test `502` bên dưới đặt stub lỗi.
  - `otherApiPaths_goToMonolith` và `otherSellerShopPaths_stillGoToMonolith` được thay bằng:

  ```java
  @Test
  void catalogPaths_goToCatalog() throws Exception {
      for (String path : List.of("/api/products?page=0&size=20", "/api/products/" + ID, "/api/shops",
              "/api/shops/" + ID, "/api/seller/shops?page=0")) {
          var response = send(path);

          assertThat(response.statusCode()).as(path).isEqualTo(200);
          assertThat(response.body()).as(path).contains("catalog");
          catalog.verify(getRequestedFor(urlEqualTo(path)));
      }
      assertThat(order.getAllServeEvents()).isEmpty();
  }

  @Test
  void unknownApiPaths_return404_andReachNoBackend() throws Exception {
      for (String path : List.of("/api/nope", "/api/productsx", "/api/seller/shops/" + ID,
              "/api/flash-sales/" + ID)) {
          var response = send(path);

          assertThat(response.statusCode()).as(path).isEqualTo(404);
          assertThat(response.headers().firstValue("Content-Type")).as(path).hasValueSatisfying(
                  type -> assertThat(type).startsWith("application/problem+json"));
      }
      for (var backend : List.of(catalog, inventory, order, cart)) {
          assertThat(received(backend)).isEmpty();
      }
  }

  @Test
  void catalogUnreachable_returns502Problem() throws Exception {
      catalog.stubFor(get(anyUrl()).willReturn(aResponse().withFault(Fault.CONNECTION_RESET_BY_PEER)));

      var response = send("/api/products");

      assertThat(response.statusCode()).isEqualTo(502);
      assertThat(response.headers().firstValue("Content-Type")).hasValueSatisfying(
              type -> assertThat(type).startsWith("application/problem+json"));
  }
  ```

  `ID` là hằng `"7f3c1c1e-0000-4000-8000-000000000001"` của lớp. Trong `apiDocs_ofBothServices_areServed`, đường dẫn thành `/v3/api-docs/catalog`.

- [ ] **Step 2: Chạy test để thấy nó fail.**
  Run: `./mvnw -B -pl gateway -am test -Dtest=GatewayRoutingTests -Dsurefire.failIfNoSpecifiedTests=false`
  Expected: FAIL ở `catalogPaths_goToCatalog` và `unknownApiPaths_return404_andReachNoBackend`.

- [ ] **Step 3: Sửa route và cấu hình.**
  - `monolithRoute` thành `catalogRoute`, id `catalog`, khớp đúng `"/api/products", "/api/products/**", "/api/shops", "/api/shops/**", "/api/seller/shops"`. Không còn route nào khớp `/api/**`.
  - Route tài liệu API thành `catalog-api-docs`, đường dẫn `/v3/api-docs/catalog`.
  - `application.yml`: `marketplace.gateway.catalog.url: ${CATALOG_URL:http://localhost:8089}`; `read-timeout: ${GATEWAY_DEFAULT_TIMEOUT:10s}`; mục Swagger UI tên `catalog`.
  - Sửa comment còn nhắc monolith, và bỏ câu "Declared before the monolith route": các route giờ không chồng nhau.

- [ ] **Step 4: Chạy test.**
  Run: `./mvnw -B -pl gateway -am verify`
  Expected: BUILD SUCCESS.
  Run: `git grep -il monolith -- gateway`
  Expected: không có kết quả.

- [ ] **Step 5: Commit.**

  ```bash
  git add -A gateway
  git commit -m "feat(gateway): route the catalog paths to the catalog service; unknown API paths are 404"
  ```

---

### Task 4: Compose, PostgreSQL và script trên stack thật

**Files:**
- Modify: `compose.yaml`, `postgres/init/01-databases.sh`, `.env.example`, `scripts/smoke.sh`, `scripts/seed-demo.sh`, `scripts/demo-outage-recovery.sh`, `scripts/k5-slow-inventory.sh`, `scripts/k6/k5-slow-inventory.js`
- Modify (chỉ comment): `web/.../api/ApiDtos.java`, `buyer/OrderPageController.java`, `seller/SellerOrderController.java`, `seller/SellerProductController.java`, và ba lớp test của `web` có nhắc monolith

**Interfaces:**
- Consumes: `CATALOG_URL` (gateway, cart, order, inventory), `GATEWAY_DEFAULT_TIMEOUT`, `CATALOG_DB_PASSWORD`.
- Produces: service Compose `catalog`; tham số thứ 6 của `smoke.sh` và thứ 3 của `seed-demo.sh` là `catalog_url`, mặc định `http://localhost:8089`.

- [ ] **Step 1: Thêm kiểm tra vào script trước.**
  - `smoke.sh`, đoạn "Internal endpoints": thêm `request 404 GET /api/nope "$buyer"`, và gọi thẳng `$CATALOG_URL/internal/products?ids=<uuid bất kỳ>` bằng token người mua, mong đợi `403` (theo mẫu `$CART_URL/internal/carts/x`).
  - `demo-outage-recovery.sh`, phần 3, ngay sau khi tắt catalog: `request 200 GET /api/cart "$buyer"` rồi `expect '.detailsUnavailable == true and (.items | length) == 1'`.

- [ ] **Step 2: PostgreSQL.** Database `marketplace` biến mất (spec 7.7):
  - Service `postgres`: `POSTGRES_USER: postgres`, bỏ `POSTGRES_DB` (image dùng database `postgres`), healthcheck `pg_isready -U postgres -d postgres`, thêm `CATALOG_DB_PASSWORD: ${CATALOG_DB_PASSWORD:-catalog}`. `POSTGRES_PASSWORD` giờ chỉ là mật khẩu quản trị, giữ mặc định hiện tại.
  - `01-databases.sh`: nối bằng `--dbname postgres`; thêm `create_database catalog "${CATALOG_DB_PASSWORD:-catalog}"`; sửa comment đầu file thành "after an upgrade that adds a database, run `docker compose down -v --remove-orphans` once".
  - `.env.example`: thêm `CATALOG_DB_PASSWORD=change-me`.

- [ ] **Step 3: Service `catalog`.** Thay service `monolith`:
  - `MODULE: catalog-service`, cổng `8089:8089`, `mem_limit: 384m`, giữ `depends_on` cũ.
  - Biến môi trường: `SPRING_DATASOURCE_URL: jdbc:postgresql://postgres:5432/catalog`, `CATALOG_DB_PASSWORD`, `KEYCLOAK_JWKS`, `SPRING_THREADS_VIRTUAL_ENABLED`. Bỏ `KEYCLOAK_TOKEN_URI`: Catalog không gọi service nào.
  - Gateway, cart, order, inventory: `CATALOG_URL: http://catalog:8089`; gateway `depends_on` `catalog`, và `GATEWAY_DEFAULT_TIMEOUT: ${GATEWAY_DEFAULT_TIMEOUT:-10s}`.

- [ ] **Step 4: Đổi tên trong script và comment.** `MONOLITH_URL` thành `CATALOG_URL` (cổng 8089); `docker compose stop|start monolith` thành `catalog`; dòng thông báo và tóm tắt tương ứng. Trong k6 của K5: `probe_monolith` thành `probe_catalog`, `probeMonolith` thành `probeCatalog`. Comment trong `web` đổi thành "the catalog service". `k6-duplicate-replay.sh` không cần sửa: group của monolith đã bị bỏ ở 5a.

- [ ] **Step 5: Dựng stack từ đầu, dọn cả stack cũ.**

  ```bash
  docker compose config -q
  docker compose down -v --remove-orphans
  SHIPPING_DISPATCH_DELAY=2s SHIPPING_DELIVERY_DELAY=2s docker compose up -d --build
  bash scripts/smoke.sh
  docker ps -a --format '{{.Names}}' | grep -c monolith
  docker compose exec -T postgres psql -U postgres -tAc "SELECT datname FROM pg_database WHERE NOT datistemplate ORDER BY 1"
  ```

  Expected: smoke xanh; số container monolith là `0`; danh sách database gồm `catalog`, `inventory`, `notification`, `orders`, `payment`, `postgres`, `shipping`, `wallet`, không có `marketplace`.

- [ ] **Step 6: Chạy các script còn lại.**

  ```bash
  bash scripts/seed-demo.sh
  bash scripts/demo-outage-recovery.sh
  bash scripts/k6-duplicate-replay.sh
  ```

  Expected: lần lượt thoát với mã 0, `DEMO OK`, `K6 OK`. Ghi lại thời gian phục hồi của demo và RAM của catalog (`docker stats --no-stream`) cho Task 5.

- [ ] **Step 7: Kiểm tra không sót.**
  Run: `git grep -il monolith -- . ':!docs' ':!README.md' ':!scripts/k6/results'`
  Expected: chỉ còn `order-service/src/main/resources/db/migration/V1__create_orders.sql`.
  Run: `./mvnw -B verify`
  Expected: BUILD SUCCESS.

- [ ] **Step 8: Commit.**

  ```bash
  git add compose.yaml postgres .env.example scripts web
  git commit -m "build: the catalog service replaces the monolith in compose and scripts; the marketplace database is gone"
  ```

---

### Task 5: Chạy lại K2, K3 và đóng giai đoạn 5

**Files:**
- Modify: `README.md`, `docs/journal/phase-5-concurrency-and-load.md`, `docs/superpowers/specs/2026-12-08-marketplace-microservices-design.md` (mục 9)
- Create: `scripts/k6/results/k2-flash-sale-redis-phase-5c.json`, `scripts/k6/results/k3-duplicate-checkout-phase-5c.json`

**Interfaces:**
- Consumes: stack của Task 4.

- [ ] **Step 1: Chạy lại K2 và K3.** K2 chưa được chạy lại từ khi sửa lỗi rơi suất (PR #8), và cả hai kịch bản đều đi qua Catalog.

  ```bash
  RESULT=k3-duplicate-checkout-phase-5c bash scripts/k3-duplicate-checkout.sh
  RESULT=k2-flash-sale-redis-phase-5c bash scripts/k2-flash-sale.sh redis
  docker compose up -d inventory order gateway   # về cấu hình mặc định
  ```

  Expected:
  - K3 in `K3 OK`.
  - K2 có đúng 10 đơn `PAID`, không bán vượt, kho khớp. Đây là điều kiện bắt buộc: nếu sai, dừng lại, dùng superpowers:systematic-debugging, và không ghi giai đoạn 5 hoàn thành.
  - K2 chỉ trượt ngưỡng độ trễ (người thua p95 < 50 ms, người thắng p95 < 100 ms) thì ghi số đo cùng số nhân CPU của máy, không sửa code và không nới ngưỡng.

- [ ] **Step 2: README.**
  - Trạng thái: 5/8 giai đoạn hoàn thành. Thêm dòng "Giai đoạn 5, mốc 5c" ở "Tiến hoá".
  - Bảng cổng: `8089 | catalog-service` thay `8090 | monolith`. Danh sách database: `catalog` thay `marketplace`.
  - Thêm ghi chú "Nâng cấp từ 5b lên 5c: chạy `docker compose down -v --remove-orphans` một lần". Lý do: database mới, user quản trị PostgreSQL đổi tên, container `monolith` cũ thành orphan.
  - Mục Phát triển: lệnh chạy `catalog-service` (cổng 8089); export `CATALOG_DB_PASSWORD` thay `POSTGRES_PASSWORD`.
  - Sơ đồ kiến trúc và sơ đồ Saga: `catalog-service` thay monolith; cạnh từ gateway ghi `/api/products/**`, `/api/shops/**`, `/api/seller/shops`.
  - Số app Spring Boot: mười. Bỏ Spring Modulith khỏi dòng công nghệ, và bỏ câu về `ModularityTests`.
  - Mọi chỗ khác mô tả hiện trạng có nhắc monolith (bảng API, breaker, dòng K4). Câu mở đầu và "Tiến hoá" giữ nguyên phần lịch sử.

- [ ] **Step 3: Journal, phần "5c — Tách Catalog, monolith biến mất"**, cùng cấu trúc với 5b: đã xây; quyết định trong lúc làm; số liệu; nợ đã trả; giới hạn đã biết.
  - Quyết định phải có: migration viết gọn; bỏ `ProductCreated`; đường dẫn lạ trả `404`; user quản trị PostgreSQL đổi thành `postgres`.
  - Số liệu: thời gian phục hồi của demo, RAM của catalog, K2 và K3 kèm cấu hình máy.
  - Giới hạn: route Catalog ở gateway chưa có breaker.
  - Sửa câu "Mốc 5c chưa làm" ở đầu file, và câu "Chưa chạy lại K2 sau khi sửa" ở phần 5b (trỏ sang số liệu mới).

- [ ] **Step 4: Thiết kế tổng, mục 9.** Đã xong 5/8 giai đoạn; giai đoạn 5 ✅; ngày cập nhật.
  - Bảng K1–K6: K2, K3 **Đạt**, với số đo mới. Nếu K2 chưa đạt ngưỡng độ trễ thì giữ điều đó ở cột "Còn thiếu".
  - Mục nợ: "Các route còn lại của monolith ở gateway chưa có circuit breaker" đổi thành route Catalog và route Cart.

- [ ] **Step 5: Kiểm tra lần cuối.**
  Run: `./mvnw -B verify && bash scripts/smoke.sh`
  Expected: BUILD SUCCESS, smoke xanh.
  Run: `git grep -n monolith -- README.md`
  Expected: chỉ còn câu mở đầu, các ghi chú nâng cấp cũ và mục "Tiến hoá".

- [ ] **Step 6: Commit.**

  ```bash
  git add README.md docs scripts/k6/results
  git commit -m "docs: phase 5 complete: the catalog service replaces the monolith; K2 and K3 run again"
  ```

- [ ] **Step 7: Push branch, tạo PR và chạy CI.** Khi chạy bằng workflow `Execute plan` thì bỏ qua bước này: runner tự push và mở PR. CI có thể đang bị tắt trong lúc plan chạy, nên trước khi merge phải chạy tay `gh workflow run CI --ref phase-5c`, và `test`, `compose-smoke`, `plan-runner` phải xanh.

**Cần người kiểm tra:** mở `http://localhost:8081` và xem bằng mắt trang sản phẩm, shop của người bán, giỏ và khung flash sale.
