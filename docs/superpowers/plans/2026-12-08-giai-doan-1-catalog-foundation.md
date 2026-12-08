# Giai đoạn 1 — Nền tảng dự án & module Catalog Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Dựng monorepo Maven với một app Spring Boot (monolith) chứa module **Catalog** (shop, sản phẩm: CRUD, phân trang, validation, lỗi dạng ProblemDetail), chạy bằng `docker compose up` cùng PostgreSQL, có test tích hợp với Postgres thật và CI xanh.

**Architecture:** Repo Maven multi-module: `pom.xml` gốc (packaging `pom`) + module `monolith/` là app Spring Boot duy nhất. Code chia package theo bounded context (`com.marketplace.catalog`, `com.marketplace.common`) để giai đoạn 2 gắn Spring Modulith mà không phải dời file. Schema do Flyway quản lý; test tích hợp chạy qua `MockMvcTester` trên Postgres thật (Testcontainers).

**Tech Stack:** Java 25 (Temurin), Spring Boot 4.1.x (Spring MVC, Data JPA/Hibernate, Validation, Flyway, Actuator), Jackson 3, PostgreSQL 18, JUnit 5 + AssertJ + Testcontainers 2, Docker Compose, GitHub Actions.

**Spec:** `docs/superpowers/specs/2026-12-08-marketplace-microservices-design.md` (mục 4, 6.1, 6.4, 6.6–6.8, 7 — Giai đoạn 1)

## Global Constraints

- Java **25 (LTS)**; Spring Boot **4.1.x** — xác minh trên start.spring.io ở Task 1; nếu 4.1.x không hỗ trợ Java 25 thì lùi về **4.0.x** (spec 6.1).
- Maven, monorepo multi-module; commit Maven Wrapper (`mvnw`, `.mvn/`) để người lạ không cần cài Maven.
- Không commit secret: `.env` đã bị `.gitignore`; chỉ commit `.env.example`. Mật khẩu trong `compose.yaml` lấy từ biến môi trường có giá trị mặc định cho môi trường dev.
- Test dùng **PostgreSQL thật qua Testcontainers** (`postgres:18-alpine`), không dùng H2.
- Một container PostgreSQL. Ở giai đoạn 1 (monolith) dùng một database `marketplace`, user `marketplace`; tách database theo service bắt đầu từ giai đoạn 3.
- Giới hạn JVM: `-XX:MaxRAMPercentage=75` trong image, container app `mem_limit: 512m`.
- Một lệnh là chạy: `docker compose up` (không cần `--profile`). Service lõi (postgres, app) **không gán profile** để luôn chạy; các profile `observability`/`chaos` sẽ thêm ở giai đoạn sau cho service tuỳ chọn.
- Mỗi giai đoạn chỉ một nhóm công nghệ chính: giai đoạn 1 **không** thêm Spring Modulith, Security, Kafka, Redis, springdoc.
- Package gốc `com.marketplace`; ID thực thể là `UUID` (sinh bởi JPA `GenerationType.UUID`) để sau này dùng được trong event giữa các service.
- Lỗi API luôn là `application/problem+json` (RFC 9457 `ProblemDetail`), không bao giờ trả stack trace.

## Review Focus

- **Sort theo thuộc tính không tồn tại** (`?sort=foo`): người dùng mong nhận 400 ProblemDetail, không phải 500 → test `listShops_withUnknownSortProperty_returns400` (Task 2).
- **Hai request tạo shop cùng slug đến gần như đồng thời**: kiểm tra trước rồi insert vẫn lọt; phải dựa vào unique constraint và trả 409 → service không pre-check, bắt `DataIntegrityViolationException`; test `createShop_withDuplicateSlug_returns409` (Task 2) đi qua đúng nhánh đó.
- **Xoá shop còn sản phẩm**: mong 409 có giải thích, không phải 500 do vi phạm FK → test `deleteShop_withProducts_returns409` (Task 3).
- **Trang quá lớn** (`?size=100000`): phải bị chặn ở 100, không kéo cả bảng → test `listShops_withOversizedPage_isCappedAt100` (Task 2).
- **Giá biên** (0, âm, 3 chữ số thập phân, vượt `NUMERIC(14,2)`): mong 400 kèm lỗi theo field, không phải lỗi DB → test tham số hoá `createProduct_withInvalidPrice_returns400` (Task 3).

---

## Cấu trúc file

```
pom.xml                                   # parent: spring-boot-starter-parent, modules=[monolith]
mvnw, mvnw.cmd, .mvn/wrapper/             # Maven Wrapper
.env.example                              # POSTGRES_PASSWORD=...
compose.yaml                              # postgres + app
Dockerfile                                # multi-stage build monolith
scripts/smoke.sh                          # kiểm tra end-to-end sau compose up
.github/workflows/ci.yml                  # test + compose smoke
http/catalog.http                         # bộ request demo (spec 6.8)
README.md
monolith/pom.xml
monolith/src/main/java/com/marketplace/
  MarketplaceApplication.java
  common/error/NotFoundException.java     # -> 404
  common/error/ConflictException.java     # -> 409
  common/web/ApiExceptionHandler.java     # mọi exception -> ProblemDetail
  common/web/PageResponse.java            # hợp đồng JSON phân trang
  catalog/Shop.java, ShopRepository.java, ShopService.java, ShopController.java, ShopDtos.java
  catalog/Product.java, ProductRepository.java, ProductService.java, ProductController.java, ProductDtos.java
monolith/src/main/resources/
  application.yml
  db/migration/V1__create_shops.sql
  db/migration/V2__create_products.sql
monolith/src/test/java/com/marketplace/
  TestcontainersConfiguration.java
  MarketplaceApplicationTests.java
  catalog/ShopApiTests.java
  catalog/ProductApiTests.java
```

## Hợp đồng API (chung cho Task 2–3)

| Method | Path | Thành công | Lỗi |
|---|---|---|---|
| POST | `/api/shops` | 201 + `Location: /api/shops/{id}` + ShopResponse | 400, 409 (slug trùng) |
| GET | `/api/shops?page&size&sort` | 200 PageResponse<ShopResponse> | 400 (sort sai) |
| GET | `/api/shops/{id}` | 200 ShopResponse | 400 (id không phải UUID), 404 |
| PUT | `/api/shops/{id}` | 200 ShopResponse (chỉ đổi `name`) | 400, 404 |
| DELETE | `/api/shops/{id}` | 204 | 404, 409 (còn sản phẩm) |
| POST | `/api/products` | 201 + `Location: /api/products/{id}` + ProductResponse | 400, 404 (shop không tồn tại) |
| GET | `/api/products?shopId&page&size&sort` | 200 PageResponse<ProductResponse> (`shopId` tuỳ chọn) | 400 |
| GET | `/api/products/{id}` | 200 | 400, 404 |
| PUT | `/api/products/{id}` | 200 (thay `name`, `description`, `price`; không đổi shop) | 400, 404 |
| DELETE | `/api/products/{id}` | 204 | 404 |

Phân trang mặc định `size=20`, `sort=createdAt,desc`; `size` tối đa 100 (`spring.data.web.pageable.max-page-size: 100`).

ProblemDetail: `type` = `about:blank`, `title` = reason phrase chuẩn (`"Not Found"`, `"Conflict"`, `"Bad Request"`), `status`, `detail` (câu đọc được), riêng lỗi validation có thêm thuộc tính `errors`: `[{ "field": "...", "message": "..." }]`.

---

### Task 1: Toolchain, khung Maven và app chạy được với Postgres

**Files:**
- Create: `pom.xml`, `mvnw`, `mvnw.cmd`, `.mvn/wrapper/maven-wrapper.properties`, `monolith/pom.xml`
- Create: `monolith/src/main/java/com/marketplace/MarketplaceApplication.java`
- Create: `monolith/src/main/resources/application.yml`
- Test: `monolith/src/test/java/com/marketplace/TestcontainersConfiguration.java`, `monolith/src/test/java/com/marketplace/MarketplaceApplicationTests.java`

**Interfaces:**
- Produces: `TestcontainersConfiguration` (`@TestConfiguration(proxyBeanMethods = false)`, bean `@ServiceConnection PostgreSQLContainer postgres()` với image `postgres:18-alpine`) — mọi test tích hợp sau dùng `@SpringBootTest @AutoConfigureMockMvc @Import(TestcontainersConfiguration.class)` để chung một Spring context và một container.

- [ ] **Step 1: Cài JDK 25 và Maven bằng SDKMAN**

```bash
curl -s "https://get.sdkman.io" | bash && source "$HOME/.sdkman/bin/sdkman-init.sh"
sdk install java 25-tem   # chọn bản 25.x.y-tem mới nhất theo `sdk list java`
sdk install maven
java -version && mvn -v
```
Expected: `openjdk version "25...` và `Apache Maven 3.9.x`.

- [ ] **Step 2: Chốt phiên bản Spring Boot**

```bash
curl -s -H 'Accept: application/json' https://start.spring.io/metadata/client \
  | jq '{boot: .bootVersion.default, boots: [.bootVersion.values[].id], java: [.javaVersion.values[].id]}'
```
Chọn bản `4.1.x` (không SNAPSHOT/M/RC) mới nhất có Java `25` trong danh sách; không có thì lấy `4.0.x` mới nhất. Ghi bản đã chọn vào commit message.

- [ ] **Step 3: Tạo `pom.xml` gốc và `monolith/pom.xml`**

- Gốc: `groupId=com.marketplace`, `artifactId=marketplace-parent`, `packaging=pom`, parent `org.springframework.boot:spring-boot-starter-parent:<bản ở Step 2>`, `<java.version>25</java.version>`, `<modules><module>monolith</module></modules>`.
- `monolith`: parent là `marketplace-parent`, `artifactId=monolith`; dependencies `spring-boot-starter-webmvc`, `spring-boot-starter-data-jpa`, `spring-boot-starter-validation`, `spring-boot-starter-flyway`, `spring-boot-starter-actuator`, `org.flywaydb:flyway-database-postgresql`, `org.postgresql:postgresql` (runtime); test: `spring-boot-starter-webmvc-test`, `spring-boot-starter-data-jpa-test`, `spring-boot-testcontainers`, `org.testcontainers:testcontainers-junit-jupiter`, `org.testcontainers:testcontainers-postgresql`; plugin `spring-boot-maven-plugin`.
- Sinh wrapper: `mvn -N wrapper:wrapper` ở thư mục gốc.

- [ ] **Step 4: Viết test thất bại**

```java
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class MarketplaceApplicationTests {
    @Autowired MockMvcTester mvc;

    @Test
    void healthEndpointIsUp() {
        assertThat(mvc.get().uri("/actuator/health"))
            .hasStatusOk()
            .bodyJson().extractingPath("$.status").isEqualTo("UP");
    }
}
```
Cùng lúc tạo `TestcontainersConfiguration` theo Interfaces ở trên (import `org.testcontainers.postgresql.PostgreSQLContainer`).

- [ ] **Step 5: Chạy test, xác nhận thất bại**

Run: `./mvnw -B -pl monolith test`
Expected: lỗi biên dịch — chưa có lớp `@SpringBootApplication`.

- [ ] **Step 6: Tạo `MarketplaceApplication` (`@SpringBootApplication`, `main`) và `application.yml`**

`application.yml`: `spring.application.name: marketplace`; `spring.datasource.url: jdbc:postgresql://localhost:5432/marketplace`, `username: marketplace`, `password: ${POSTGRES_PASSWORD:marketplace}`; `spring.jpa.hibernate.ddl-auto: validate`; `spring.jpa.open-in-view: false`; `spring.mvc.problemdetails.enabled: true`; `spring.data.web.pageable.max-page-size: 100`.

- [ ] **Step 7: Chạy test, xác nhận pass**

Run: `./mvnw -B -pl monolith test`
Expected: `Tests run: 1, Failures: 0, Errors: 0` và log thấy container `postgres:18-alpine` khởi động.

- [ ] **Step 8: Commit**

```bash
git add pom.xml mvnw mvnw.cmd .mvn monolith
git commit -m "build: scaffold Maven monorepo with Spring Boot <version> monolith"
```

---

### Task 2: Shop — CRUD, phân trang, validation, ProblemDetail

**Files:**
- Create: `monolith/src/main/resources/db/migration/V1__create_shops.sql`
- Create: `monolith/src/main/java/com/marketplace/catalog/{Shop,ShopRepository,ShopService,ShopController,ShopDtos}.java`
- Create: `monolith/src/main/java/com/marketplace/common/error/{NotFoundException,ConflictException}.java`
- Create: `monolith/src/main/java/com/marketplace/common/web/{ApiExceptionHandler,PageResponse}.java`
- Test: `monolith/src/test/java/com/marketplace/catalog/ShopApiTests.java`

**Interfaces:**
- Consumes: `TestcontainersConfiguration` (Task 1).
- Produces:
  - `NotFoundException(String resource, UUID id)` → 404, detail `"<resource> <id> not found"` (ví dụ `"Shop 3f2a… not found"`).
  - `ConflictException(String detail)` → 409.
  - `record PageResponse<T>(List<T> content, int page, int size, long totalElements, int totalPages)` với `static <T> PageResponse<T> from(Page<T> page)`.
  - `ApiExceptionHandler extends ResponseEntityExceptionHandler` (`@RestControllerAdvice`): ghi đè `handleMethodArgumentNotValid` để thêm `errors`; xử lý `NotFoundException`, `ConflictException`, `PropertyReferenceException` (→ 400, detail `"Unknown sort property: <name>"`).
  - Entity `Shop` (`id UUID`, `name`, `slug`, `createdAt Instant`, `updatedAt Instant` — `@CreationTimestamp`/`@UpdateTimestamp`), `ShopRepository extends JpaRepository<Shop, UUID>`.
  - `ShopService`: `ShopResponse create(CreateShopRequest)`, `ShopResponse get(UUID)`, `PageResponse<ShopResponse> list(Pageable)`, `ShopResponse rename(UUID, UpdateShopRequest)`, `void delete(UUID)`; package-private `Shop require(UUID id)` để `ProductService` dùng (ném `NotFoundException("Shop", id)`).
  - `ShopDtos`: `record CreateShopRequest(@NotBlank @Size(max = 100) String name, @NotBlank @Size(min = 3, max = 50) @Pattern(regexp = "^[a-z0-9]+(-[a-z0-9]+)*$") String slug)`, `record UpdateShopRequest(@NotBlank @Size(max = 100) String name)`, `record ShopResponse(UUID id, String name, String slug, Instant createdAt, Instant updatedAt)`.

- [ ] **Step 1: Viết migration `V1__create_shops.sql`**

```sql
CREATE TABLE shops (
    id         UUID         PRIMARY KEY,
    name       VARCHAR(100) NOT NULL,
    slug       VARCHAR(50)  NOT NULL CONSTRAINT uk_shops_slug UNIQUE,
    created_at TIMESTAMPTZ  NOT NULL,
    updated_at TIMESTAMPTZ  NOT NULL
);
```

- [ ] **Step 2: Viết test thất bại `ShopApiTests`**

Lớp test dùng annotation như Task 1; `@BeforeEach` chạy `jdbcTemplate.execute("TRUNCATE shops CASCADE")`. Helper `String createShop(String name, String slug)` POST và trả `id`. Các test:

```java
@Test void createShop_returns201WithLocationAndBody() {
    var result = mvc.post().uri("/api/shops").contentType(APPLICATION_JSON)
        .content("{\"name\":\"Shop A\",\"slug\":\"shop-a\"}").exchange();
    assertThat(result).hasStatus(HttpStatus.CREATED);
    assertThat(result.getResponse().getHeader("Location")).matches(".*/api/shops/[0-9a-f-]{36}");
    assertThat(result).bodyJson().extractingPath("$.slug").isEqualTo("shop-a");
}

@Test void createShop_withDuplicateSlug_returns409()          // tạo "shop-a" 2 lần → lần 2: 409, $.title "Conflict", $.detail chứa "shop-a"
@Test void createShop_withInvalidBody_returns400WithFieldErrors() // {"name":"","slug":"Bad Slug"} → 400, $.errors[*].field chứa đúng "name" và "slug"
@Test void createShop_withMalformedJson_returns400()           // body "{" → 400, content-type application/problem+json
@Test void getShop_unknownId_returns404()                      // UUID ngẫu nhiên → 404, $.title "Not Found", $.detail chứa id
@Test void getShop_withNonUuidId_returns400()                  // /api/shops/abc → 400
@Test void updateShop_changesNameKeepsSlug()                   // PUT {"name":"New"} → 200, $.name "New", $.slug giữ nguyên
@Test void listShops_isPagedAndSortedByName()                  // tạo "C","A","B"; ?size=2&sort=name,asc → $.content.length()==2, $.content[0].name "A", $.totalElements 3, $.totalPages 2
@Test void listShops_withUnknownSortProperty_returns400()      // ?sort=foo → 400, $.detail "Unknown sort property: foo"
@Test void listShops_withOversizedPage_isCappedAt100()         // ?size=100000 → 200, $.size 100
@Test void deleteShop_returns204_thenGetReturns404()
```
Mọi response lỗi đều assert `contentType` là `application/problem+json`.

- [ ] **Step 3: Chạy test, xác nhận thất bại**

Run: `./mvnw -B -pl monolith test -Dtest=ShopApiTests`
Expected: FAIL (404 cho mọi route / lỗi biên dịch vì chưa có DTO).

- [ ] **Step 4: Cài đặt entity, repository, DTO, service, controller, exception handler**

- `ShopService.create` gọi `shopRepository.saveAndFlush(...)` **không kiểm tra trước**; bắt `DataIntegrityViolationException` → `ConflictException("Slug '<slug>' is already taken")`. Lý do: kiểm tra trước vẫn hở khi hai request đồng thời; unique constraint là nguồn sự thật.
- `ShopController` (`@RequestMapping("/api/shops")`): `list` nhận `@PageableDefault(size = 20, sort = "createdAt", direction = DESC) Pageable`; `create` trả `ResponseEntity.created(URI)`; mọi `@RequestBody` có `@Valid`.
- Mapping entity → `ShopResponse` qua `static ShopResponse from(Shop)` trong record.

- [ ] **Step 5: Chạy test, xác nhận pass**

Run: `./mvnw -B -pl monolith test`
Expected: tất cả test (kể cả Task 1) pass.

- [ ] **Step 6: Commit**

```bash
git add monolith
git commit -m "feat(catalog): shop CRUD with paging, validation and ProblemDetail errors"
```

---

### Task 3: Product — CRUD, lọc theo shop, ràng buộc giá

**Files:**
- Create: `monolith/src/main/resources/db/migration/V2__create_products.sql`
- Create: `monolith/src/main/java/com/marketplace/catalog/{Product,ProductRepository,ProductService,ProductController,ProductDtos}.java`
- Modify: `monolith/src/main/java/com/marketplace/catalog/ShopService.java` (chặn xoá shop còn sản phẩm)
- Test: `monolith/src/test/java/com/marketplace/catalog/ProductApiTests.java`

**Interfaces:**
- Consumes: `ShopService.require(UUID)`, `NotFoundException`, `ConflictException`, `PageResponse.from`, `ApiExceptionHandler` (Task 2).
- Produces:
  - Không dùng `@ManyToOne` giữa `Product` và `Shop`: giữ `shopId UUID` thuần để sau tách service dễ (FK vẫn khai báo trong migration).
  - Entity `Product` (`id UUID`, `shopId UUID`, `name`, `description` (nullable), `price BigDecimal`, `createdAt`, `updatedAt`).
  - `ProductRepository extends JpaRepository<Product, UUID>`: `Page<Product> findByShopId(UUID shopId, Pageable pageable)`, `boolean existsByShopId(UUID shopId)`.
  - `ProductService`: `create`, `get`, `list(@Nullable UUID shopId, Pageable)`, `update`, `delete` — cùng kiểu trả về như `ShopService`.
  - `ProductDtos`: `record CreateProductRequest(@NotNull UUID shopId, @NotBlank @Size(max = 200) String name, @Size(max = 2000) String description, @NotNull @DecimalMin("0.01") @Digits(integer = 12, fraction = 2) BigDecimal price)`, `record UpdateProductRequest(` cùng các field trừ `shopId` `)`, `record ProductResponse(UUID id, UUID shopId, String name, String description, BigDecimal price, Instant createdAt, Instant updatedAt)`.

- [ ] **Step 1: Viết migration `V2__create_products.sql`**

```sql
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

- [ ] **Step 2: Viết test thất bại `ProductApiTests`**

`@BeforeEach`: `TRUNCATE products, shops`, tạo sẵn hai shop qua API. Các test:

```java
@Test void createProduct_returns201()                 // price 19.99 → 201, Location /api/products/{uuid}, $.shopId đúng, $.price so sánh bằng BigDecimal("19.99")
@Test void createProduct_forUnknownShop_returns404()  // shopId ngẫu nhiên → 404, $.detail chứa "Shop"

@ParameterizedTest
@ValueSource(strings = {"0", "-1", "12.345", "1000000000000.00"})
void createProduct_withInvalidPrice_returns400(String price)  // → 400, $.errors[0].field "price"

@Test void createProduct_withoutShopId_returns400()   // $.errors[*].field chứa "shopId"
@Test void getProduct_unknownId_returns404()
@Test void listProducts_filtersByShopId()             // 2 SP shop A, 1 SP shop B; ?shopId=A → $.totalElements 2, mọi $.content[*].shopId == A
@Test void listProducts_sortsByPriceDesc()            // ?sort=price,desc → giá giảm dần
@Test void updateProduct_replacesFieldsKeepsShop()    // PUT name/description/price mới → 200, $.shopId không đổi
@Test void deleteProduct_returns204_thenGetReturns404()
@Test void deleteShop_withProducts_returns409()       // DELETE /api/shops/{A} → 409, $.detail chứa "products"; shop vẫn GET được
```

- [ ] **Step 3: Chạy test, xác nhận thất bại**

Run: `./mvnw -B -pl monolith test -Dtest=ProductApiTests`
Expected: FAIL.

- [ ] **Step 4: Cài đặt Product và sửa `ShopService.delete`**

- `ProductService.create` gọi `shopService.require(request.shopId())` trước khi lưu.
- `ProductController.list`: `@RequestParam(required = false) UUID shopId`; null → `findAll(pageable)`, khác null → `findByShopId`.
- `ShopService.delete`: `require(id)`; nếu `productRepository.existsByShopId(id)` → `ConflictException("Shop <id> still has products; delete them first")`; FK `RESTRICT` là lưới an toàn cuối.

- [ ] **Step 5: Chạy toàn bộ test, xác nhận pass**

Run: `./mvnw -B verify`
Expected: `BUILD SUCCESS`, không test nào fail.

- [ ] **Step 6: Commit**

```bash
git add monolith
git commit -m "feat(catalog): product CRUD with shop filter and price constraints"
```

---

### Task 4: Docker image, Docker Compose và smoke test

**Files:**
- Create: `Dockerfile`, `.dockerignore`, `compose.yaml`, `.env.example`, `scripts/smoke.sh`

**Interfaces:**
- Consumes: API của Task 2–3, `/actuator/health`.
- Produces: `scripts/smoke.sh [base_url]` (mặc định `http://localhost:8080`) — exit 0 khi toàn bộ kiểm tra qua, khác 0 kèm thông báo khi có bước lỗi. CI (Task 5) gọi script này.

- [ ] **Step 1: Viết `scripts/smoke.sh` (bash, `set -euo pipefail`, `curl` + `jq`)**

Các bước: chờ `/actuator/health` trả `"UP"` tối đa 90 giây; POST shop với slug `smoke-<epoch>` → kỳ vọng 201; POST product giá `19.99` → 201; `GET /api/products?shopId=<id>` → `totalElements == 1`; `GET /api/shops/<uuid ngẫu nhiên>` → 404. In `SMOKE OK` khi xong.

- [ ] **Step 2: Chạy smoke khi chưa có gì, xác nhận thất bại**

Run: `bash scripts/smoke.sh`
Expected: thoát mã khác 0 sau 90 giây với thông báo health không UP.

- [ ] **Step 3: Viết `Dockerfile`, `.dockerignore`, `compose.yaml`, `.env.example`**

- `Dockerfile`: stage build `eclipse-temurin:25-jdk` — copy `mvnw`, `.mvn`, các `pom.xml` trước, chạy `./mvnw -B -pl monolith -am dependency:go-offline` (tận dụng cache layer), rồi copy `monolith/src` và `./mvnw -B -pl monolith -am package -DskipTests` (test đã chạy ở CI; Testcontainers không chạy được trong `docker build`). Stage runtime `eclipse-temurin:25-jre`, user không phải root, `ENV JAVA_TOOL_OPTIONS="-XX:MaxRAMPercentage=75"`, `EXPOSE 8080`, `ENTRYPOINT ["java","-jar","/app/app.jar"]`.
- `.dockerignore`: `**/target`, `.git`, `.idea`, `.env`.
- `compose.yaml`:
  - `postgres`: `postgres:18-alpine`; `POSTGRES_DB=marketplace`, `POSTGRES_USER=marketplace`, `POSTGRES_PASSWORD=${POSTGRES_PASSWORD:-marketplace}`; volume `pgdata:/var/lib/postgresql` (PG 18 đổi vị trí mount so với các bản trước); healthcheck `pg_isready -U marketplace -d marketplace`; port `5432:5432` (để chạy app bằng `./mvnw spring-boot:run` khi dev).
  - `app`: `build: .`; `depends_on: postgres: condition: service_healthy`; env `SPRING_DATASOURCE_URL=jdbc:postgresql://postgres:5432/marketplace`, `POSTGRES_PASSWORD=${POSTGRES_PASSWORD:-marketplace}`; `mem_limit: 512m`; port `8080:8080`.
  - Không gán `profiles` cho hai service này (xem Global Constraints).
- `.env.example`: `POSTGRES_PASSWORD=change-me`.

- [ ] **Step 4: Chạy stack và smoke test**

```bash
docker compose up -d --build
bash scripts/smoke.sh
docker stats --no-stream   # app phải dưới 512MiB
docker compose down
```
Expected: `SMOKE OK`; Flyway log `Successfully applied 2 migrations`.

- [ ] **Step 5: Kiểm tra dữ liệu còn sau khi khởi động lại**

Run: `docker compose up -d && bash scripts/smoke.sh && docker compose restart app && sleep 20 && curl -s 'localhost:8080/api/shops?size=1' | jq .totalElements && docker compose down`
Expected: `totalElements` ≥ 1 sau restart (volume giữ dữ liệu, Flyway không chạy lại migration).

- [ ] **Step 6: Commit**

```bash
git add Dockerfile .dockerignore compose.yaml .env.example scripts/smoke.sh
git commit -m "build: containerize monolith and run with Postgres via docker compose"
```

---

### Task 5: GitHub Actions CI

**Files:**
- Create: `.github/workflows/ci.yml`

**Interfaces:**
- Consumes: `./mvnw -B verify` (Task 1–3), `compose.yaml` + `scripts/smoke.sh` (Task 4).

- [ ] **Step 1: Viết workflow**

Trigger `push` lên `main` và `pull_request`. Hai job trên `ubuntu-latest`:
- `test`: `actions/checkout`, `actions/setup-java` (`distribution: temurin`, `java-version: 25`, `cache: maven`), `./mvnw -B verify`; khi lỗi upload `monolith/target/surefire-reports` làm artifact.
- `compose-smoke` (`needs: test`): checkout, `docker compose up -d --build`, `bash scripts/smoke.sh`, bước `if: failure()` in `docker compose logs`, bước `if: always()` chạy `docker compose down -v`.

- [ ] **Step 2: Kiểm tra cú pháp cục bộ**

Run: `docker run --rm -v "$PWD:/repo" -w /repo rhysd/actionlint:latest`
Expected: không có output (không lỗi).

- [ ] **Step 3: Commit**

```bash
git add .github/workflows/ci.yml
git commit -m "ci: run tests and compose smoke test on GitHub Actions"
```

- [ ] **Step 4: Chạy CI thật**

Repo hiện chưa có remote: **hỏi người dùng** trước khi tạo repo GitHub / push (hành động công khai). Sau khi push: `gh run watch`.
Expected: cả hai job xanh.

---

### Task 6: README và bộ request demo

**Files:**
- Create: `README.md`, `http/catalog.http`

**Interfaces:**
- Consumes: hợp đồng API, lệnh chạy của Task 4, CI của Task 5.

- [ ] **Step 1: Viết `http/catalog.http`**

Một request cho mỗi dòng trong bảng Hợp đồng API, kèm ví dụ lỗi (slug trùng, giá `0`, `?sort=foo`); dùng biến `@baseUrl = http://localhost:8080` và lấy `id` từ response trước (cú pháp chạy được trong VS Code REST Client và IntelliJ HTTP Client).

- [ ] **Step 2: Viết `README.md`**

Các mục: giới thiệu một đoạn (dự án portfolio về thiết kế hệ phân tán, link spec); badge CI; trạng thái "Giai đoạn 1/8 — modular monolith, module Catalog"; **Chạy nhanh** (`docker compose up --build`, rồi `bash scripts/smoke.sh`); **Phát triển** (`docker compose up -d postgres` + `./mvnw -pl monolith spring-boot:run`, `./mvnw verify`, yêu cầu Docker để chạy test); bảng API (rút gọn từ Hợp đồng API); link `http/catalog.http`; mục "Tiến hoá" với một dòng cho giai đoạn 1.

- [ ] **Step 3: Kiểm tra lần cuối theo tiêu chí hoàn thành giai đoạn 1**

```bash
./mvnw -B verify
docker compose up -d --build && bash scripts/smoke.sh && docker compose down
```
Expected: `BUILD SUCCESS`, `SMOKE OK`. Đối chiếu spec mục 7 — Giai đoạn 1: compose chạy app + DB ✔, test tích hợp Postgres thật ✔, CI xanh (Task 5 Step 4) ✔.

- [ ] **Step 4: Commit**

```bash
git add README.md http/catalog.http
git commit -m "docs: README and HTTP demo requests for phase 1"
```
