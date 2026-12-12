### Task 5: Gateway, web và Keycloak

**Files:**
- Modify: `gateway/src/main/java/com/marketplace/gateway/Routes.java`, `gateway/src/main/resources/application.yml`, `gateway/src/test/java/com/marketplace/gateway/GatewayRoutingTests.java`, `web/src/main/java/com/marketplace/web/api/ApiDtos.java`, `web/src/main/resources/templates/buyer/cart.html`, `web/src/test/java/com/marketplace/web/buyer/CartPageTests.java`, `keycloak/marketplace-realm.json`

**Interfaces:**
- Consumes: `CartResponse` của Task 1 (`version`, `total` nullable, `detailsUnavailable`).

- [ ] **Step 1: Viết test (failing).**
  - `GatewayRoutingTests`: thêm `@ConfigureWireMock(name = "cart", baseUrlProperties = "CART_URL")`.

    ```java
    @Test void cartPaths_goToTheCartService() { /* GET /api/cart và PUT /api/cart/items/{id} tới WireMock "cart", monolith không nhận request nào */ }
    @Test void cartApiDocs_areRouted() { /* GET /v3/api-docs/cart → WireMock "cart" nhận GET /v3/api-docs */ }
    ```

  - `CartPageTests`:

    ```java
    @Test void cart_detailsUnavailable_showsQuantitiesAndMessage() {
        // API trả detailsUnavailable=true, total=null, một dòng quantity 3, name null
        // trang có "Không tải được thông tin sản phẩm, thử lại sau." và số lượng 3; không lỗi template
    }
    ```

- [ ] **Step 2: Chạy test, xác nhận fail.**
  Run: `./mvnw -B -pl gateway,web -am verify -Dtest='GatewayRoutingTests,CartPageTests' -Dsurefire.failIfNoSpecifiedTests=false`
  Expected: FAIL.

- [ ] **Step 3: Cài đặt.**
  - Gateway:
    - bean `cartRoute`, khai báo **trước** `monolithRoute`: `route("cart").route(path("/api/cart", "/api/cart/**"), http()).before(uri(cartUrl)).onError(ResourceAccessException.class, Routes::upstreamFailed)`. Không có breaker: như route monolith, các route còn lại không có breaker là phi mục tiêu đã ghi;
    - `apiDocsRoutes` thêm `cart-api-docs`;
    - `application.yml` thêm `marketplace.gateway.cart.url` và `springdoc.swagger-ui.urls` mục `cart`.
  - Web:
    - `ApiDtos.Cart(long version, List<CartItem> items, @Nullable BigDecimal total, boolean detailsUnavailable)`;
    - `cart.html`: khi `detailsUnavailable` thì hiện `<p class="muted" role="status">Không tải được thông tin sản phẩm, thử lại sau.</p>`; mỗi dòng hiện 8 ký tự đầu của `productId` và số lượng; cột giá và tổng là `—`; nút "Thanh toán" vẫn bật.
  - Keycloak: client `marketplace-cart` và user `service-account-marketplace-cart` với `realmRoles: ["service"]`, theo Global Constraints.

- [ ] **Step 4: Chạy test của gateway và web.**
  Run: `./mvnw -B -pl gateway,web -am verify`
  Expected: BUILD SUCCESS.

- [ ] **Step 5: Commit.**

  ```bash
  git add gateway web keycloak
  git commit -m "feat: gateway routes the cart to the cart service; cart page without catalog details; marketplace-cart client"
  ```

