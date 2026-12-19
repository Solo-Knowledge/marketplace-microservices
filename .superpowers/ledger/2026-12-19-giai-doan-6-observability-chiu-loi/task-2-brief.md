### Task 2: Token service có timeout (D1)

**Files:**
- Keep as drafted: `common/…/security/ServiceToken.java`, `cart-service/…/CatalogClientConfig.java`, `inventory-service/…/CatalogClientConfig.java`, `order-service/…/remote/RemoteClientsConfig.java`, `notification-service/…/KeycloakClientConfig.java`
- Modify: `cart-service/src/test/java/com/marketplace/cart/CatalogStubs.java`
- Test: `cart-service/src/test/java/com/marketplace/cart/TokenEndpointTests.java` (mới)

**Interfaces:**
- Produces: `ServiceToken.interceptor(String registrationId, ClientRegistrationRepository, OAuth2AuthorizedClientService, ObservationRegistry)`; timeout kết nối 1 s, đọc 2 s.

- [ ] **Step 1: Viết test.** Cần một class riêng, vì token được cache theo context: `@DirtiesContext(classMode = BEFORE_EACH_TEST_METHOD)`. Thêm `CatalogStubs.tokenEndpointHangs()`, trả token sau 8 s.

  ```java
  @Test void tokenEndpointHangs_cartStillOpensWithoutDetails()
  // GET /api/cart → 200, $.detailsUnavailable == true, answered in under 4 s
  @Test void tokenEndpointHangs_addingAProductAnswers503()
  // PUT /api/cart/items/{id} → 503 problem, answered in under 4 s
  ```

- [ ] **Step 2: Chứng minh test bắt được lỗi cũ.** Tạm dùng token client mặc định của Spring Security trong `ServiceToken` (bỏ lời gọi `accessTokenResponseClient`).

  Run: `./mvnw -B -pl cart-service -am test -Dtest=TokenEndpointTests -Dsurefire.failIfNoSpecifiedTests=false`
  Expected: FAIL vì chờ khoảng 8 s. Ghi lại kết quả cho D1: đây là bằng chứng của nghi vấn trong journal 5a. Nếu test **xanh** thì nghi vấn sai, ghi đúng như vậy và để D1 lại cho Task 8. Khôi phục code.

- [ ] **Step 3: Chạy lại với code thật, rồi chạy bốn service.**

  Run: `./mvnw -B -pl cart-service,inventory-service,order-service,notification-service -am test`
  Expected: PASS. Code của `order-service` trong lần chạy này gồm cả phần làm dở của Task 3.

- [ ] **Step 4: Commit.** Không thêm file nào khác của `order-service`.

  ```bash
  git add common/src/main/java/com/marketplace/common/security/ServiceToken.java cart-service inventory-service notification-service \
    order-service/src/main/java/com/marketplace/order/remote/RemoteClientsConfig.java
  git commit -m "fix: fetching a service token times out instead of hanging with Keycloak"
  ```

