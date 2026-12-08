# Giao diện web cho người mua và người bán — Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Thêm app Spring Boot thứ hai `web` (Thymeleaf + HTMX) để đăng nhập Keycloak bằng người mua hoặc người bán và đi hết các luồng nghiệp vụ qua API của monolith.

**Architecture:** `web` là một BFF: đăng nhập OAuth2 Authorization Code (public client + PKCE), giữ phiên phía server, gọi API monolith qua một Spring HTTP interface (`MarketplaceApi`) gắn `OAuth2ClientHttpRequestInterceptor` để chuyển access token của người dùng. `web` không có database, không phụ thuộc code `monolith`; lỗi ProblemDetail của API được đổi thành `ApiException` và hiện thành thông báo trên trang. Monolith chỉ thêm `GET /api/seller/shops`.

**Tech Stack:** Java 25, Spring Boot 4.1.3 (Spring Security 7 OAuth2 Client, Thymeleaf, RestClient + HTTP interface), HTMX 2.x, Pico.css 2.x (file tĩnh trong repo), Keycloak 26.8, JUnit 5 + MockMvc + `spring-security-test` (`oidcLogin()`) + `MockRestServiceServer`.

**Spec:** `docs/superpowers/specs/2026-12-08-web-ui-buyer-seller-design.md`

## Global Constraints

- `web` **không chứa logic nghiệp vụ**: không tự tính tiền, không tự kiểm tra quyền sở hữu, không có database. API là nguồn sự thật; phân quyền ở `web` chỉ để điều hướng.
- `web` không phụ thuộc vào module `monolith` (không import class nào của nó); DTO trong `web` là bản sao riêng, chỉ giữ các trường cần hiển thị.
- Không thêm Node hay bước build frontend; HTMX và Pico.css nằm ở `web/src/main/resources/static/vendor/`, không tải từ CDN.
- Không commit secret: client Keycloak `marketplace-web` là **public client + PKCE** (`client-authentication-method: none`).
- Chữ trên giao diện viết **tiếng Việt**; code, tên biến, commit message viết tiếng Anh.
- `web` chạy ở cổng **8081**; trong Compose có `mem_limit: 384m`; địa chỉ API lấy từ `MARKETPLACE_API_URL` (mặc định `http://localhost:8080`).
- `ModularityTests` và toàn bộ test của monolith phải tiếp tục pass; `./mvnw -B verify` ở thư mục gốc chạy test của cả hai module.
- Ngoài phạm vi: admin/monitor, tìm kiếm, ảnh sản phẩm, đưa lên mạng công khai.
- Phần này nhắm khoảng **1–1,5 tuần**; nếu vượt rõ rệt thì dừng lại báo cáo.

## Review Focus

- **API trả trạng thái đơn mà `web` chưa biết** (ví dụ `SHIPPING` ở giai đoạn 4): trang vẫn hiển thị, dùng giá trị thô làm nhãn, không lỗi 500 → `status` là `String` trong DTO + test `orderPage_withUnknownStatus_showsRawValue` (Task 5).
- **Monolith không chạy hoặc không trả lời**: trang báo "Không kết nối được hệ thống" với HTTP 503, không phải stack trace → test `productsPage_whenApiUnreachable_returns503WithMessage` (Task 3).
- **Access token hết hạn và không làm mới được (API trả 401)**: người dùng được đưa về đăng nhập lại, không kẹt ở trang lỗi → test `apiUnauthorized_redirectsToLogin` và `apiUnauthorized_onHtmxRequest_setsHxRedirect` (Task 3).
- **Sản phẩm vừa tạo chưa có dòng tồn kho** (event `ProductCreated` xử lý bất đồng bộ, API tồn kho trả 404): trang sản phẩm của shop hiện "Đang khởi tạo" cho dòng đó, không làm hỏng cả trang → test `sellerProducts_whenStockNotCreatedYet_showsPending` (Task 7).
- **Lỗi nghiệp vụ trong thao tác HTMX** (409 khi xoá shop còn sản phẩm, 422 khi checkout giỏ có hàng đã bị xoá): thông báo hiện ở vùng `#alerts` với HTTP 200 để HTMX chịu swap → test `deleteShop_withProducts_showsAlert` (Task 6), `checkout_whenApiRejects_showsAlertAndKeepsCart` (Task 4).

---

## Cấu trúc file

```
pom.xml                                              # + <module>web</module>
Dockerfile                                           # ARG MODULE (monolith | web)
compose.yaml                                         # + service web; app build args
keycloak/marketplace-realm.json                      # + client marketplace-web (PKCE, mapper realm roles vào ID token)
monolith/src/main/java/com/marketplace/catalog/
  {ShopRepository,ShopService}.java, SellerShopController.java   # + GET /api/seller/shops
web/pom.xml
web/src/main/java/com/marketplace/web/
  WebApplication.java
  security/WebSecurityConfig.java                    # filter chain, phân quyền theo URL, logout OIDC
  security/KeycloakProperties.java                   # marketplace.keycloak.*
  security/KeycloakClientRegistrationConfig.java     # ClientRegistration dựng tay (không discovery)
  security/KeycloakRoleMapper.java                   # realm_access.roles -> ROLE_BUYER / ROLE_SELLER
  security/HomeController.java                       # "/" chuyển hướng theo vai trò
  api/MarketplaceApi.java                            # @HttpExchange tới monolith
  api/ApiDtos.java                                   # record DTO
  api/ApiClientConfig.java                           # RestClient + token relay + đổi ProblemDetail thành ApiException
  api/ApiException.java
  api/ApiErrorAdvice.java                            # ApiException / lỗi kết nối -> trang hoặc fragment
  api/OrderLabels.java                               # nhãn tiếng Việt cho trạng thái và lý do huỷ
  buyer/{ProductPageController,CartPageController,OrderPageController}.java
  seller/{SellerShopController,SellerProductController,SellerOrderController}.java
web/src/main/resources/
  application.yml
  templates/layout.html, fragments/{alert,pagination}.html, error/api.html
  templates/buyer/{products,product,cart,checkout-result,orders,order}.html
  templates/seller/{shops,products,orders}.html
  static/vendor/{htmx.min.js,pico.min.css}
web/src/test/java/com/marketplace/web/
  WebTestUsers.java, MockApiServer.java
  security/{WebSecurityTests,KeycloakRoleMapperTests}.java
  buyer/{ProductPageTests,CartPageTests,OrderPageTests}.java
  seller/{SellerShopPageTests,SellerProductPageTests,SellerOrderPageTests}.java
scripts/seed-demo.sh, scripts/smoke.sh
README.md, docs/superpowers/specs/2026-12-08-marketplace-microservices-design.md (mục 6.8, 9)
```

---

### Task 1: API "shop của tôi" trong monolith

**Files:**
- Modify: `monolith/src/main/java/com/marketplace/catalog/{ShopRepository,ShopService}.java`
- Create: `monolith/src/main/java/com/marketplace/catalog/SellerShopController.java`
- Test: `monolith/src/test/java/com/marketplace/catalog/ShopApiTests.java`

**Interfaces:**
- Produces: `GET /api/seller/shops?page=&size=&sort=` → `PageResponse<ShopResponse>` chỉ gồm shop có `ownerId == sub` của người gọi; mặc định `size=20`, sắp `createdAt DESC`, sort kiểm tra bằng `SortAllowList` như `GET /api/shops`. Bảo mật đã có sẵn: `GET /api/seller/**` yêu cầu `ROLE_SELLER`.

- [ ] **Step 1: Viết test trong `ShopApiTests`**

```java
@Test
void sellerShops_returnsOnlyShopsOwnedByCaller() {
    createShopAs("seller-a", "A1", "a-one");
    createShopAs("seller-a", "A2", "a-two");
    createShopAs("seller-b", "B1", "b-one");

    var result = mvc.get().uri("/api/seller/shops").with(seller("seller-a")).exchange();

    assertThat(result).hasStatusOk();
    assertThat(result).bodyJson().extractingPath("$.content[*].slug").asArray()
            .containsExactlyInAnyOrder("a-one", "a-two");
    assertThat(result).bodyJson().extractingPath("$.totalElements").isEqualTo(2);
}

@Test
void sellerShops_asBuyer_returns403() {
    assertProblem(mvc.get().uri("/api/seller/shops").with(buyer("buyer-1")).exchange(), HttpStatus.FORBIDDEN);
}

@Test
void sellerShops_withUnknownSortField_returns400() {
    assertProblem(mvc.get().uri("/api/seller/shops?sort=ownerId").with(seller("seller-a")).exchange(),
            HttpStatus.BAD_REQUEST);
}
```

`createShopAs(sub, name, slug)` là helper mới trong lớp test (POST `/api/shops` với `seller(sub)`); nếu lớp đã có helper tương tự thì mở rộng nó.

- [ ] **Step 2: Chạy** `./mvnw -B -pl monolith test -Dtest=ShopApiTests` — Expected: 3 test mới FAIL (404/không có handler).
- [ ] **Step 3: Cài đặt** `Page<Shop> findByOwnerId(String ownerId, Pageable pageable)` trong `ShopRepository`; `PageResponse<ShopResponse> listOwnedBy(String ownerId, Pageable pageable)` trong `ShopService`; controller package-private mới `SellerShopController` với `@GetMapping("/api/seller/shops")` (giữ nguyên `ShopController` và prefix `/api/shops` của nó), gọi `listOwnedBy(CurrentUser.id(), pageable)`.
- [ ] **Step 4: Chạy** `./mvnw -B -pl monolith verify` — Expected: mọi test pass, kể cả `ModularityTests`.
- [ ] **Step 5: Thêm** request mẫu vào `http/catalog.http`.
- [ ] **Step 6: Commit** — `feat(catalog): list the caller's own shops for sellers`

---

### Task 2: Module `web`, đăng nhập Keycloak và chuyển hướng theo vai trò

Đây là chỗ rủi ro nhất (spec 5.6): làm xong và **kiểm tra đăng nhập thật trong Compose** trước khi sang Task 3.

**Files:**
- Modify: `pom.xml`, `Dockerfile`, `compose.yaml`, `keycloak/marketplace-realm.json`
- Create: `web/pom.xml`, `web/src/main/java/com/marketplace/web/WebApplication.java`, `security/{WebSecurityConfig,KeycloakProperties,KeycloakClientRegistrationConfig,KeycloakRoleMapper,HomeController}.java`, `web/src/main/resources/application.yml`, `templates/layout.html`, `static/vendor/{htmx.min.js,pico.min.css}`
- Test: `web/src/test/java/com/marketplace/web/WebTestUsers.java`, `security/{WebSecurityTests,KeycloakRoleMapperTests}.java`

**Interfaces:**
- Produces:
  - Registration id **`keycloak`**; bean `ClientRegistrationRepository` chứa đúng registration đó.
  - `KeycloakProperties(String browserUrl, String internalUrl, String realm, String clientId)` gắn `marketplace.keycloak.*`; mặc định `browserUrl = internalUrl = http://localhost:8180`, `realm = marketplace`, `clientId = marketplace-web`.
  - Quyền theo URL: `/products/**`, `/cart/**`, `/checkout/**`, `/orders/**` → `ROLE_BUYER`; `/seller/**` → `ROLE_SELLER`; `/vendor/**`, `/actuator/health/**` → public; còn lại → authenticated.
  - `GET /` → 302 tới `/products` (người mua) hoặc `/seller/shops` (người bán).
  - Layout `layout.html` (Thymeleaf fragment `layout(title, content)`) có: thanh điều hướng theo vai trò, `preferred_username`, form `POST /logout`, `<div id="alerts">`, và `<body hx-headers='{"X-CSRF-TOKEN": "…"}'>` lấy từ `_csrf`.
  - `WebTestUsers.buyer(String sub)` / `seller(String sub)` → `oidcLogin()` dùng registration `keycloak`, ID token có `sub`, `preferred_username = sub`, quyền `ROLE_BUYER`/`ROLE_SELLER`, access token có giá trị `"token-" + sub`.

- [ ] **Step 1: Khung module.** Thêm `<module>web</module>` vào `pom.xml` gốc. `web/pom.xml` (parent `marketplace-parent`) gồm: `spring-boot-starter-webmvc`, `spring-boot-starter-thymeleaf`, `spring-boot-starter-security`, `spring-boot-starter-security-oauth2-client`, `spring-boot-starter-restclient`, `spring-boot-starter-actuator`, `thymeleaf-extras-springsecurity6` (hoặc artifact tương ứng mà Boot 4.1 quản lý); test: `spring-boot-starter-webmvc-test`, `spring-boot-starter-security-test`, `spring-boot-starter-restclient-test`. Xác minh tên starter trên start.spring.io cho Boot 4.1.3. Tải HTMX 2.x và Pico.css 2.x (bản minified) vào `static/vendor/`, ghi phiên bản trong comment đầu file.
- [ ] **Step 2: Viết `KeycloakRoleMapperTests`**

```java
@Test
void mapsKnownRealmRolesFromIdToken() {
    var authorities = mapper.mapAuthorities(List.of(oidcAuthority(Map.of("realm_access",
            Map.of("roles", List.of("buyer", "offline_access"))))));
    assertThat(authorities).extracting(GrantedAuthority::getAuthority).contains("ROLE_BUYER")
            .doesNotContain("ROLE_SELLER", "ROLE_OFFLINE_ACCESS");
}

@Test
void noRealmAccessClaim_mapsNoRole() {
    var authorities = mapper.mapAuthorities(List.of(oidcAuthority(Map.of())));
    assertThat(authorities).extracting(GrantedAuthority::getAuthority)
            .doesNotContain("ROLE_BUYER", "ROLE_SELLER");
}
```

`oidcAuthority(claims)` dựng `OidcUserAuthority` với ID token có `sub` và các claim đã cho.

- [ ] **Step 3: Viết `WebSecurityTests`**

```java
@Test void anonymous_isRedirectedToKeycloakLogin() {
    assertThat(mvc.get().uri("/").exchange()).hasStatus(HttpStatus.FOUND)
            .redirectedUrl().endsWith("/oauth2/authorization/keycloak");
}
@Test void buyer_home_redirectsToProducts() {
    assertThat(mvc.get().uri("/").with(buyer("b1")).exchange()).hasRedirectedUrl("/products");
}
@Test void seller_home_redirectsToSellerShops() {
    assertThat(mvc.get().uri("/").with(seller("s1")).exchange()).hasRedirectedUrl("/seller/shops");
}
@Test void buyer_sellerPages_return403() {
    assertThat(mvc.get().uri("/seller/shops").with(buyer("b1")).exchange()).hasStatus(HttpStatus.FORBIDDEN);
}
@Test void seller_buyerPages_return403() {
    assertThat(mvc.get().uri("/cart").with(seller("s1")).exchange()).hasStatus(HttpStatus.FORBIDDEN);
}
@Test void logout_redirectsToKeycloakEndSession() {
    var result = mvc.post().uri("/logout").with(buyer("b1")).with(csrf()).exchange();
    assertThat(result.getResponse().getRedirectedUrl())
            .startsWith("http://localhost:8180/realms/marketplace/protocol/openid-connect/logout")
            .contains("post_logout_redirect_uri=");
}
@Test void vendorAssets_arePublic() {
    assertThat(mvc.get().uri("/vendor/htmx.min.js").exchange()).hasStatusOk();
}
```

- [ ] **Step 4: Chạy** `./mvnw -B -pl web test` — Expected: FAIL (chưa có cấu hình).
- [ ] **Step 5: Cài đặt `KeycloakClientRegistrationConfig`.** Dựng `ClientRegistration` bằng tay, **không** dùng `issuer-uri` (discovery từ trong container sẽ trả URL `localhost` không với tới được):
  - `authorizationUri`, `end_session_endpoint` (đặt trong `providerConfigurationMetadata`) dùng `browserUrl`;
  - `tokenUri`, `jwkSetUri` dùng `internalUrl`; **không** đặt `userInfoUri` (mọi claim cần dùng đã có trong ID token);
  - `issuerUri = browserUrl + "/realms/" + realm` (khớp claim `iss` do `KC_HOSTNAME` cố định);
  - `clientAuthenticationMethod = NONE` (PKCE tự bật), `scope = openid, profile`, `userNameAttributeName = "preferred_username"`, `redirectUri = "{baseUrl}/login/oauth2/code/{registrationId}"`.
- [ ] **Step 6: Cài đặt** `KeycloakRoleMapper implements GrantedAuthoritiesMapper` (đọc `realm_access.roles` từ ID token của `OidcUserAuthority`, map `buyer`/`seller` như `KeycloakRealmRoleConverter` của monolith, giữ lại các authority gốc), `WebSecurityConfig` (quyền theo URL ở Interfaces; `oauth2Login` với mapper; `logout` dùng `OidcClientInitiatedLogoutSuccessHandler`, `postLogoutRedirectUri = "{baseUrl}"`), `HomeController`, `layout.html`.
- [ ] **Step 7: Chạy** `./mvnw -B -pl web test` — Expected: PASS.
- [ ] **Step 8: Keycloak.** Thêm client vào `marketplace-realm.json`: `clientId: marketplace-web`, `publicClient: true`, `standardFlowEnabled: true`, `directAccessGrantsEnabled: false`, `redirectUris: ["http://localhost:8081/*"]`, `webOrigins: ["http://localhost:8081"]`, `attributes: {"pkce.code.challenge.method": "S256", "post.logout.redirect.uris": "http://localhost:8081/*"}`, và protocol mapper `oidc-usermodel-realm-role-mapper` với `claim.name: realm_access.roles`, `multivalued: true`, `id.token.claim: true`, `access.token.claim: true`, `jsonType.label: String`.
- [ ] **Step 9: Docker và Compose.** `Dockerfile` nhận `ARG MODULE=monolith` (khai báo lại trong stage chạy), copy cả `monolith/pom.xml` và `web/pom.xml` trước bước `dependency:go-offline`, build `-pl $MODULE -am`, copy `$MODULE/target/$MODULE-*.jar`. Service `web` trong `compose.yaml`: `build: {context: ., args: {MODULE: web}}`, `depends_on` `app` (`service_started`) và `keycloak` (`service_healthy`), `ports: ["8081:8081"]`, `mem_limit: 384m`, env `MARKETPLACE_API_URL=http://app:8080`, `MARKETPLACE_KEYCLOAK_INTERNAL_URL=http://keycloak:8080`. `web/application.yml`: `server.port: 8081`, `marketplace.api-url: ${MARKETPLACE_API_URL:http://localhost:8080}`, health actuator public.
- [ ] **Step 10: Kiểm tra thật.** `docker compose down -v && docker compose up -d --build`; mở `http://localhost:8081`, đăng nhập `buyer1`/`buyer1` → đến `/products` (404 lúc này là bình thường), thấy tên `buyer1` trên thanh điều hướng; đăng xuất → quay lại trang đăng nhập Keycloak; đăng nhập `seller1` → `/seller/shops`. Ghi lại nếu phải sửa gì về URL Keycloak.
- [ ] **Step 11: Chạy** `./mvnw -B verify` ở thư mục gốc — Expected: PASS cả hai module.
- [ ] **Step 12: Commit** — `feat(web): web app with Keycloak login and role-based navigation`

---

### Task 3: Client API, xử lý lỗi và trang danh sách sản phẩm

**Files:**
- Create: `web/src/main/java/com/marketplace/web/api/{MarketplaceApi,ApiDtos,ApiClientConfig,ApiException,ApiErrorAdvice}.java`, `buyer/ProductPageController.java`, `templates/buyer/{products,product}.html`, `templates/fragments/{alert,pagination}.html`, `templates/error/api.html`
- Test: `web/src/test/java/com/marketplace/web/MockApiServer.java`, `buyer/ProductPageTests.java`

**Interfaces:**
- Consumes: `WebTestUsers` (Task 2); registration `keycloak`.
- Produces:
  - `ApiDtos` (record, `@Nullable` theo API): `Page<T>(List<T> content, int page, int size, long totalElements, int totalPages)`, `Shop(UUID id, String name, String slug, String ownerId)`, `Product(UUID id, UUID shopId, String name, @Nullable String description, BigDecimal price)`, `Stock(UUID productId, UUID shopId, int available)`, `CartItem(UUID productId, @Nullable UUID shopId, @Nullable String name, @Nullable BigDecimal unitPrice, int quantity, @Nullable BigDecimal lineTotal, boolean available)`, `Cart(List<CartItem> items, BigDecimal total)`, `CheckoutOrder(UUID orderId, UUID shopId, String status, @Nullable String cancelReason, BigDecimal total)`, `CheckoutResult(UUID checkoutId, List<CheckoutOrder> orders)`, `OrderSummary(UUID id, UUID checkoutId, UUID shopId, String status, @Nullable String cancelReason, BigDecimal total, Instant createdAt)`, `OrderLine(UUID productId, String productName, BigDecimal unitPrice, int quantity, BigDecimal lineTotal)`, `OrderDetail(UUID id, UUID checkoutId, UUID shopId, String status, @Nullable String cancelReason, BigDecimal total, Instant createdAt, Instant updatedAt, List<OrderLine> lines)`; request: `CreateShop(String name, String slug)`, `RenameShop(String name)`, `CreateProduct(UUID shopId, String name, @Nullable String description, BigDecimal price)`, `UpdateProduct(String name, @Nullable String description, BigDecimal price)`, `SetStock(int available)`, `SetQuantity(int quantity)`. Trạng thái và lý do huỷ là `String` (xem Review Focus).
  - `MarketplaceApi` (`@HttpExchange`), các phương thức: `listProducts(@Nullable UUID shopId, int page, int size)`, `getProduct(UUID)`, `listShops(int page, int size)`, `listMyShops(int page, int size)`, `createShop(CreateShop)`, `renameShop(UUID, RenameShop)`, `deleteShop(UUID)`, `createProduct(CreateProduct)`, `updateProduct(UUID, UpdateProduct)`, `deleteProduct(UUID)`, `getStock(UUID productId)`, `setStock(UUID productId, SetStock)`, `getCart()`, `setCartQuantity(UUID productId, SetQuantity) → Cart`, `removeCartItem(UUID productId)`, `checkout() → CheckoutResult`, `listMyOrders(int page, int size) → Page<OrderSummary>`, `getOrder(UUID) → OrderDetail`, `listShopOrders(UUID shopId, @Nullable String status, int page, int size) → Page<OrderDetail>`, `confirmOrder(UUID) → OrderDetail`. Đường dẫn khớp đúng API monolith (xem bảng spec 5.3).
  - `ApiException(int status, String detail, List<String> fieldErrors)` — ném ra cho mọi phản hồi 4xx/5xx; `detail` lấy từ ProblemDetail, `fieldErrors` dạng `"field: message"` từ `errors[]` nếu có.
  - Quy ước của `ApiErrorAdvice`: (a) request HTMX (header `HX-Request`) với lỗi 4xx khác 401 → render `fragments/alert :: alert(message)`, HTTP 200, header `HX-Retarget: #alerts`, `HX-Reswap: innerHTML`; (b) request thường → `error/api` với HTTP bằng status của API; (c) API trả 401 → 302 tới `/oauth2/authorization/keycloak` (HTMX: header `HX-Redirect` cùng URL); (d) không kết nối được API (`ResourceAccessException`) → `error/api` với HTTP 503 và thông báo "Không kết nối được hệ thống, thử lại sau".
  - Controller form (Task 6, 7) tự bắt `ApiException` 400/409/422 để hiển thị lại form; các trường hợp khác để advice xử lý.
  - `MockApiServer` (test): bean `MockRestServiceServer` gắn với `RestClient.Builder` mà `ApiClientConfig` dùng (qua `MockServerRestClientCustomizer` của Spring Boot test); test gọi `server.expect(...)` và `server.verify()`; `reset()` sau mỗi test.

- [ ] **Step 1: Viết `ProductPageTests`**

```java
@Test
void productsPage_sendsUserTokenAndRendersProducts() {
    api.expect(requestTo(startsWith("http://localhost:8080/api/shops")))
            .andRespond(withSuccess(pageJson(shopJson(SHOP_A, "Shop A")), APPLICATION_JSON));
    api.expect(requestTo(startsWith("http://localhost:8080/api/products")))
            .andExpect(header("Authorization", "Bearer token-b1"))
            .andRespond(withSuccess(pageJson(productJson(P1, SHOP_A, "Ấm trà", "19.99")), APPLICATION_JSON));

    var result = mvc.get().uri("/products").with(buyer("b1")).exchange();

    assertThat(result).hasStatusOk();
    assertThat(result).bodyText().contains("Ấm trà", "19.99", "Shop A");
}

@Test
void productsPage_filtersByShopAndPage() { /* GET /products?shopId=SHOP_A&page=1 → API nhận shopId=SHOP_A&page=1&size=20 */ }

@Test
void productDetail_unknownProduct_returns404Page() { /* API 404 ProblemDetail → HTTP 404, body chứa detail */ }

@Test
void productsPage_whenApiUnreachable_returns503WithMessage() {
    // api trả ResourceAccessException (withException(new ConnectException()))
    // → HTTP 503, body chứa "Không kết nối được hệ thống"
}

@Test
void apiUnauthorized_redirectsToLogin() { /* API 401 → 302 /oauth2/authorization/keycloak */ }

@Test
void apiUnauthorized_onHtmxRequest_setsHxRedirect() { /* header HX-Request: true → header HX-Redirect */ }
```

`pageJson`, `shopJson`, `productJson` là helper JSON trong lớp test hoặc `MockApiServer`.

- [ ] **Step 2: Chạy** `./mvnw -B -pl web test -Dtest=ProductPageTests` — Expected: FAIL.
- [ ] **Step 3: Cài đặt `ApiClientConfig`**: `RestClient` từ `RestClient.Builder` được inject, `baseUrl = marketplace.api-url`, `OAuth2ClientHttpRequestInterceptor(authorizedClientManager)` với `ClientRegistrationIdResolver` trả `authorizedClientRegistrationId` của `OAuth2AuthenticationToken` hiện tại (theo tài liệu Spring Security 7, mục "RestClient Integration"); `defaultStatusHandler(HttpStatusCode::isError, …)` đọc ProblemDetail → `ApiException`; proxy `MarketplaceApi` bằng `HttpServiceProxyFactory`. Token được làm mới tự động bởi `OAuth2AuthorizedClientManager` mặc định.
- [ ] **Step 4: Cài đặt** `ApiException`, `ApiErrorAdvice`, `ProductPageController` (`GET /products?shopId&page` — gọi `listShops(0, 100)` để có tên shop và danh sách lọc, rồi `listProducts`; `GET /products/{id}`), template `products.html` (lưới sản phẩm, lọc theo shop, nút "Thêm vào giỏ" trỏ tới endpoint của Task 4), `product.html`, `fragments/pagination.html` (trang trước/sau theo `page`, `totalPages`), `fragments/alert.html`, `error/api.html`. Giá hiển thị 2 chữ số thập phân.
- [ ] **Step 5: Chạy** `./mvnw -B -pl web test` — Expected: PASS.
- [ ] **Step 6: Kiểm tra thật** trong Compose: đăng nhập `buyer1`, `/products` hiện sản phẩm (tạo vài sản phẩm bằng `http/catalog.http` nếu DB trống); `docker compose stop app` rồi tải lại trang → thông báo 503.
- [ ] **Step 7: Commit** — `feat(web): API client with token relay, error pages and product browsing`

---

### Task 4: Giỏ hàng và checkout của người mua

**Files:**
- Create: `web/src/main/java/com/marketplace/web/buyer/CartPageController.java`, `api/OrderLabels.java`, `templates/buyer/{cart,checkout-result}.html`
- Modify: `templates/buyer/products.html`, `product.html` (nút thêm vào giỏ dùng HTMX)
- Test: `web/src/test/java/com/marketplace/web/buyer/CartPageTests.java`

**Interfaces:**
- Consumes: `MarketplaceApi.getCart/setCartQuantity/removeCartItem/checkout`, `ApiErrorAdvice` (Task 3).
- Produces:
  - `POST /cart/items/{productId}` (form `quantity`, mặc định 1; HTMX) → gọi `getCart()` để lấy số lượng hiện có rồi `setCartQuantity(productId, current + quantity)`; trả fragment `fragments/alert :: alert("Đã thêm vào giỏ")` vào `#alerts`. Tổng số lượng vượt 99 thì API trả 400 → alert.
  - `GET /cart` → trang giỏ; dòng `available == false` hiện "Sản phẩm không còn bán", không có giá.
  - `PUT /cart/items/{productId}` (form `quantity`; HTMX) → trả fragment `cart :: cart-body` (bảng giỏ + tổng); `DELETE /cart/items/{productId}` (HTMX) → cùng fragment.
  - `POST /checkout` → render `checkout-result.html` với từng đơn: shop, tổng tiền, trạng thái và lý do huỷ qua `OrderLabels`; link tới `/orders/{id}`. Nút "Thanh toán" bị vô hiệu khi giỏ rỗng và có `hx-disabled-elt="this"` khi đang gửi.
  - `OrderLabels.status(String)` → `PENDING` "Đang xử lý", `RESERVED` "Đã giữ hàng", `PAID` "Đã thanh toán", `SELLER_CONFIRMED` "Đã chuẩn bị hàng", `CANCELLED` "Đã huỷ", giá trị khác → trả nguyên giá trị; `OrderLabels.cancelReason(String)` → `OUT_OF_STOCK` "Hết hàng", `PAYMENT_DECLINED` "Thanh toán bị từ chối", `CONTENTION` "Nhiều người cùng mua, vui lòng thử lại", khác → nguyên giá trị. Đăng ký thành bean `labels` để template gọi `${@labels.status(o.status)}`.

- [ ] **Step 1: Viết `CartPageTests`**

```java
@Test void addToCart_addsToExistingQuantity() { /* getCart trả quantity 2 cho P1 → PUT /api/cart/items/P1 body {"quantity":3}; HX alert "Đã thêm vào giỏ" */ }
@Test void cartPage_marksUnavailableItems() { /* item available=false → body chứa "Sản phẩm không còn bán" */ }
@Test void changeQuantity_returnsUpdatedCartFragment() { /* PUT /cart/items/P1 quantity=4 → API PUT {"quantity":4}; fragment chứa tổng mới */ }
@Test void removeItem_callsApiDelete() { /* DELETE /cart/items/P1 → API DELETE /api/cart/items/P1 (204) */ }
@Test void checkout_showsEachOrderWithStatusAndReason() {
    // API trả 2 đơn: PAID và CANCELLED/PAYMENT_DECLINED
    // → body chứa "Đã thanh toán", "Đã huỷ", "Thanh toán bị từ chối"
}
@Test void checkout_whenApiRejects_showsAlertAndKeepsCart() {
    // HX-Request; API 422 detail "Product … is no longer available"
    // → HTTP 200, HX-Retarget "#alerts", body chứa detail; không gọi API nào khác
}
```

- [ ] **Step 2: Chạy** `./mvnw -B -pl web test -Dtest=CartPageTests` — Expected: FAIL.
- [ ] **Step 3: Cài đặt** `OrderLabels`, `CartPageController`, `cart.html`, `checkout-result.html`, nút thêm vào giỏ trên trang sản phẩm.
- [ ] **Step 4: Chạy** `./mvnw -B -pl web test` — Expected: PASS.
- [ ] **Step 5: Commit** — `feat(web): buyer cart and checkout`

---

### Task 5: Lịch sử và chi tiết đơn của người mua

**Files:**
- Create: `web/src/main/java/com/marketplace/web/buyer/OrderPageController.java`, `templates/buyer/{orders,order}.html`
- Test: `web/src/test/java/com/marketplace/web/buyer/OrderPageTests.java`

**Interfaces:**
- Consumes: `MarketplaceApi.listMyOrders/getOrder/listShops`, `OrderLabels` (Task 4).
- Produces: `GET /orders?page` (bảng: ngày, shop, tổng, trạng thái); `GET /orders/{id}` (dòng đơn, tổng, trạng thái, lý do huỷ); `GET /orders/{id}/status` → fragment `order :: status-badge`. Khi trạng thái là `PENDING` hoặc `RESERVED`, fragment có `hx-get="/orders/{id}/status" hx-trigger="every 3s" hx-swap="outerHTML"`; trạng thái khác thì không có thuộc tính polling. Tên shop lấy từ `listShops(0, 100)`; không tìm thấy thì hiện `shopId`.

- [ ] **Step 1: Viết `OrderPageTests`**

```java
@Test void ordersPage_listsOrdersWithLabels() { /* "Đã thanh toán", tên shop */ }
@Test void orderPage_ofAnotherBuyer_shows404() { /* API 404 → HTTP 404 */ }
@Test void statusFragment_pendingOrder_keepsPolling() {
    // status PENDING → body chứa hx-trigger="every 3s"
}
@Test void statusFragment_paidOrder_stopsPolling() {
    // status PAID → body không chứa "hx-trigger"
}
@Test void orderPage_withUnknownStatus_showsRawValue() {
    // status "SHIPPING" → HTTP 200, body chứa "SHIPPING"
}
```

- [ ] **Step 2: Chạy** `./mvnw -B -pl web test -Dtest=OrderPageTests` — Expected: FAIL.
- [ ] **Step 3: Cài đặt** `OrderPageController`, `orders.html`, `order.html`.
- [ ] **Step 4: Chạy** `./mvnw -B -pl web test` — Expected: PASS.
- [ ] **Step 5: Commit** — `feat(web): buyer order history with live status`

---

### Task 6: Quản lý shop của người bán

**Files:**
- Create: `web/src/main/java/com/marketplace/web/seller/SellerShopController.java`, `templates/seller/shops.html`
- Test: `web/src/test/java/com/marketplace/web/seller/SellerShopPageTests.java`

**Interfaces:**
- Consumes: `MarketplaceApi.listMyShops/createShop/renameShop/deleteShop` (Task 3, API mới của Task 1).
- Produces: `GET /seller/shops` (danh sách shop của tôi + form tạo shop + link "Sản phẩm", "Đơn hàng" của từng shop tới `/seller/shops/{id}/products`, `/seller/shops/{id}/orders`); `POST /seller/shops` (form `name`, `slug`; thành công → redirect `/seller/shops`; `ApiException` 400/409 → hiển thị lại trang với thông báo và giá trị đã nhập); `POST /seller/shops/{id}/name` (form `name`; HTMX → trả fragment dòng shop); `DELETE /seller/shops/{id}` (HTMX, có `hx-confirm` → xoá dòng; 409 → alert).

- [ ] **Step 1: Viết `SellerShopPageTests`**

```java
@Test void shopsPage_listsOnlyMyShops() { /* gọi GET /api/seller/shops, không gọi /api/shops */ }
@Test void createShop_success_redirects() { /* API POST {"name":"Shop A","slug":"shop-a"} 201 → 302 /seller/shops */ }
@Test void createShop_duplicateSlug_redisplaysFormWithMessageAndValues() {
    // API 409 detail "Slug 'shop-a' is already taken" → HTTP 200, body chứa detail và value="shop-a"
}
@Test void createShop_invalidInput_showsFieldErrors() { /* API 400 errors[] → body chứa từng lỗi */ }
@Test void renameShop_returnsUpdatedRow() { /* PUT /api/shops/{id} {"name":"Mới"} → fragment chứa "Mới" */ }
@Test void deleteShop_withProducts_showsAlert() {
    // HX-Request; API 409 "still has products" → HTTP 200, HX-Retarget "#alerts"
}
```

- [ ] **Step 2: Chạy** `./mvnw -B -pl web test -Dtest=SellerShopPageTests` — Expected: FAIL.
- [ ] **Step 3: Cài đặt** `SellerShopController`, `shops.html`.
- [ ] **Step 4: Chạy** `./mvnw -B -pl web test` — Expected: PASS.
- [ ] **Step 5: Commit** — `feat(web): seller shop management`

---

### Task 7: Sản phẩm và tồn kho của người bán

**Files:**
- Create: `web/src/main/java/com/marketplace/web/seller/SellerProductController.java`, `templates/seller/products.html`
- Test: `web/src/test/java/com/marketplace/web/seller/SellerProductPageTests.java`

**Interfaces:**
- Consumes: `listMyShops(0, 100)` để lấy tên shop và kiểm tra shop có trong danh sách (chỉ để hiển thị, quyền thật do API kiểm tra); `listProducts(shopId, page, 20)`, `createProduct`, `updateProduct`, `deleteProduct`, `getStock`, `setStock`.
- Produces: `GET /seller/shops/{shopId}/products?page` (bảng sản phẩm: tên, giá, mô tả, ô tồn kho, nút sửa/xoá; form thêm sản phẩm); tồn kho lấy bằng `getStock` cho từng sản phẩm trên trang; `ApiException` 404 từ `getStock` → ô hiện "Đang khởi tạo" (không dừng cả trang). `POST /seller/shops/{shopId}/products` (form `name`, `description`, `price`; lỗi 400 → hiển thị lại form). `POST /seller/products/{id}` (form sửa; HTMX → fragment dòng). `DELETE /seller/products/{id}` (HTMX, `hx-confirm`). `POST /seller/products/{id}/stock` (form `available`; HTMX → fragment ô tồn kho; 400 → alert). Shop không có trong danh sách shop của tôi → HTTP 404.

- [ ] **Step 1: Viết `SellerProductPageTests`**

```java
@Test void productsPage_showsProductsWithStock() { /* 2 sản phẩm, stock 5 và 0 → body chứa "5", "0" */ }
@Test void sellerProducts_whenStockNotCreatedYet_showsPending() {
    // getStock P2 → 404 → HTTP 200, body chứa "Đang khởi tạo", vẫn có dòng P1
}
@Test void productsPage_ofShopNotMine_returns404() { /* shopId không có trong listMyShops */ }
@Test void createProduct_invalidPrice_showsFieldError() { /* API 400 errors[price] */ }
@Test void setStock_sendsValueAndReturnsCell() { /* PUT /api/inventory/P1 {"available":7} → fragment chứa "7" */ }
@Test void setStock_ofAnotherSellersProduct_showsAlert() { /* HX; API 403 → alert */ }
```

- [ ] **Step 2: Chạy** `./mvnw -B -pl web test -Dtest=SellerProductPageTests` — Expected: FAIL.
- [ ] **Step 3: Cài đặt** `SellerProductController`, `seller/products.html`.
- [ ] **Step 4: Chạy** `./mvnw -B -pl web test` — Expected: PASS.
- [ ] **Step 5: Commit** — `feat(web): seller product and stock management`

---

### Task 8: Đơn hàng của shop và xác nhận đã chuẩn bị hàng

**Files:**
- Create: `web/src/main/java/com/marketplace/web/seller/SellerOrderController.java`, `templates/seller/orders.html`
- Test: `web/src/test/java/com/marketplace/web/seller/SellerOrderPageTests.java`

**Interfaces:**
- Consumes: `listMyShops`, `listShopOrders`, `confirmOrder`, `OrderLabels`.
- Produces: `GET /seller/shops/{shopId}/orders?status&page` (lọc theo trạng thái bằng danh sách `PAID`, `SELLER_CONFIRMED`, `CANCELLED`, "Tất cả"; mỗi đơn hiện dòng hàng, tổng, trạng thái); nút **"Đã chuẩn bị hàng"** chỉ hiện với đơn `PAID`; `POST /seller/orders/{id}/confirm` (HTMX) → fragment dòng đơn với trạng thái mới; 409 → alert.

- [ ] **Step 1: Viết `SellerOrderPageTests`**

```java
@Test void ordersPage_showsConfirmButtonOnlyForPaid() { /* 1 PAID, 1 CANCELLED → đúng 1 nút "Đã chuẩn bị hàng" */ }
@Test void ordersPage_passesStatusFilter() { /* ?status=PAID → API nhận status=PAID */ }
@Test void confirm_returnsRowWithNewStatus() { /* API trả SELLER_CONFIRMED → fragment chứa "Đã chuẩn bị hàng", không còn nút */ }
@Test void confirm_whenNotPaid_showsAlert() { /* HX; API 409 → alert */ }
```

- [ ] **Step 2: Chạy** `./mvnw -B -pl web test -Dtest=SellerOrderPageTests` — Expected: FAIL.
- [ ] **Step 3: Cài đặt** `SellerOrderController`, `seller/orders.html`.
- [ ] **Step 4: Chạy** `./mvnw -B -pl web test` — Expected: PASS.
- [ ] **Step 5: Commit** — `feat(web): seller order list and confirmation`

---

### Task 9: Dữ liệu demo, smoke test, tài liệu và kiểm tra end-to-end

**Files:**
- Create: `scripts/seed-demo.sh`
- Modify: `scripts/smoke.sh`, `.github/workflows/ci.yml` (nếu cần), `README.md`, `docs/superpowers/specs/2026-12-08-marketplace-microservices-design.md` (mục 6.8 và bảng mục 9)

**Interfaces:**
- Consumes: mọi thứ ở trên; API monolith; token qua client `marketplace-cli` như `smoke.sh`.

- [ ] **Step 1: `scripts/seed-demo.sh [base_url] [keycloak_url]`** (`curl` + `jq`, cùng kiểu hàm `token`/`request`/`set_stock` với `smoke.sh`; có thể tách hàm dùng chung sang `scripts/lib.sh`): `seller1` tạo shop `Nhà Trà` (slug `nha-tra`) với 3 sản phẩm, `seller2` tạo shop `Góc Sách` (slug `goc-sach`) với 3 sản phẩm, trong đó một sản phẩm giá trên 10000 để demo thanh toán bị từ chối; mỗi sản phẩm tồn kho 20. Chạy lại lần hai không lỗi: shop đã tồn tại (409 với slug) thì bỏ qua shop đó.
- [ ] **Step 2: Chạy** `docker compose down -v && docker compose up -d --build && bash scripts/seed-demo.sh && bash scripts/seed-demo.sh` — Expected: lần hai báo bỏ qua, exit 0.
- [ ] **Step 3: `smoke.sh`** thêm bước chờ `http://localhost:8081/actuator/health` trả `UP` (URL web là tham số thứ ba, mặc định `http://localhost:8081`). Chạy `bash scripts/smoke.sh` — Expected: `SMOKE OK`. Job `compose-smoke` trong CI không cần đổi vì `docker compose up` đã bật `web`; đảm bảo upload `web/target/surefire-reports` cùng monolith khi test lỗi.
- [ ] **Step 4: Kiểm tra end-to-end bằng tay** theo checklist này, ghi kết quả vào mô tả commit hoặc journal:
  1. `seller1` tạo shop mới, thêm sản phẩm, đặt tồn kho 2.
  2. `buyer1` thấy sản phẩm, thêm 1 cái vào giỏ cùng một sản phẩm của `Góc Sách` có giá trên 10000, checkout → một đơn "Đã thanh toán", một đơn "Đã huỷ · Thanh toán bị từ chối".
  3. `buyer1` xem lịch sử đơn, mở chi tiết.
  4. `seller1` thấy đơn ở trang đơn của shop, bấm "Đã chuẩn bị hàng" → trạng thái đổi; tồn kho còn 1.
  5. `seller1` thử xoá shop còn sản phẩm → thông báo lỗi, shop vẫn còn.
  6. Đăng xuất rồi đăng nhập bằng tài khoản khác không cần xoá cookie.
- [ ] **Step 5: README**: mục "Chạy nhanh" thêm giao diện `http://localhost:8081`, lệnh `bash scripts/seed-demo.sh`, bảng tài khoản demo (`buyer1`/`buyer1`, `seller1`/`seller1`…, mật khẩu là tên người dùng, chỉ dùng cục bộ), cổng 8081 phải trống; sơ đồ module thêm `web` và mũi tên token relay.
- [ ] **Step 6: Spec tổng**: mục 6.8 ghi giao diện buyer/seller đã làm (link spec web UI), admin/monitor vẫn để sau; bảng mục 9 thêm dòng "Giao diện web buyer/seller ✅". Lưu ý file này đang có thay đổi chưa commit của người làm dự án — chỉ sửa đúng hai chỗ trên và dùng `git add -p` để commit riêng phần mình; nếu không tách được thì hỏi lại người làm dự án.
- [ ] **Step 7: Chạy** `./mvnw -B verify` — Expected: PASS cả hai module.
- [ ] **Step 8: Commit** — `docs: demo data, smoke check and README for the web UI`
