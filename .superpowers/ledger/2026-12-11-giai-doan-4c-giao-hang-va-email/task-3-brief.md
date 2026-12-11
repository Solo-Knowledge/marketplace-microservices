### Task 3: `notification-service` và client Keycloak

**Files:**
- Create: toàn bộ `notification-service/` như ở Cấu trúc file
- Modify: `pom.xml` (module), `keycloak/marketplace-realm.json`

**Interfaces:**
- Consumes: mọi event trên `order-events` (đọc các field của snapshot: `orderId`, `buyerId`, `sellerId`, `shopName`, `status`, `cancelReason`, `total`, `paymentDeadline`, `paymentFailure`, `trackingCode`, `lines[{productName, quantity}]`).
- Produces:
  - `record OrderEvent(UUID orderId, String buyerId, String sellerId, String shopName, String status, @Nullable String cancelReason, BigDecimal total, @Nullable Instant paymentDeadline, @Nullable String paymentFailure, @Nullable String trackingCode, List<Line> lines)`, với `record Line(String productName, int quantity)`: bản đọc của service này, bỏ qua field lạ;
  - `Emails.forEvent(String type, OrderEvent event): List<Draft>`, với `record Draft(Recipient who, String subject, String body)` và `enum Recipient { BUYER, SELLER }`. Hàm thuần, không gọi mạng, test được riêng;
  - `Recipients.emailOf(String userId): Optional<String>`: `404` hoặc không có email thì `Optional.empty()`; lỗi tạm thời thì ném `TransientFailureException`;
  - `KeycloakClient`: `@GetExchange("/admin/realms/marketplace/users/{id}") KeycloakUser user(@PathVariable String id)`, với `record KeycloakUser(String id, @Nullable String email)`.

- [ ] **Step 1: Thêm client vào realm.**
  - Client `marketplace-notification`: confidential, `serviceAccountsEnabled: true`, `standardFlowEnabled: false`, `secret: "notification-dev-secret"`, có `description` "local development only", chép dạng client `marketplace-inventory`.
  - User `service-account-marketplace-notification` với `"clientRoles": {"realm-management": ["view-users"]}`, không có realm role `service`.

- [ ] **Step 2: Tạo module.**
  - `pom.xml`: `common`, webmvc, data-jpa, flyway, actuator, security, `spring-boot-starter-security-oauth2-client`, kafka, `spring-boot-starter-restclient`, `spring-boot-starter-mail`, postgresql; test: testcontainers postgres và kafka, kafka-test, `wiremock-spring-boot`.
  - `application.yml`: `server.port: 8087`, group `notification-service`, thuộc tính mail và Keycloak như ở Global Constraints.
    - OAuth2 client registration `marketplace-notification` (`client-credentials`, `client-secret: ${NOTIFICATION_CLIENT_SECRET:notification-dev-secret}`), provider `keycloak` với `token-uri: ${KEYCLOAK_TOKEN_URI:…}`.
    - `spring.http.serviceclient.keycloak`: `base-url: ${KEYCLOAK_URL:http://localhost:8180}`, `connect-timeout: 1s`, `read-timeout: 2s`.
  - `KeycloakClientConfig`: chép `order-service/.../remote/RemoteClientsConfig.java`, đổi group thành `keycloak` và registration thành `marketplace-notification`.
  - Migration: chỉ có `processed_messages` (chép định nghĩa). Không có outbox, vì service này không phát message.
  - `MessagingConfig` chỉ `@Import(ConsumerConfiguration.class)` và `consumed(ORDER_EVENTS)`.

- [ ] **Step 3: Viết test hỏng.**
  - **`EmailsTests`** (đơn vị, không có Spring context):
    - một test cho mỗi dòng của bảng Email ở Global Constraints: số `Draft`, người nhận, tiêu đề chép đúng, thân thư chứa các giá trị đã nêu và dòng `Mã đơn: <orderId>`;
    - `paymentDeadline` `2026-12-11T08:15:00Z` hiện thành `11/12/2026 15:15`;
    - `total` 1234.5 hiện thành `1,234.50`;
    - `OrderPlaced`, `OrderPaymentStarted`, `OrderSellerConfirmed` cho danh sách rỗng.
  - **`NotificationTests`** (`@SpringBootTest`):
    - Mailpit chạy bằng `GenericContainer` (cổng 1025 và 8025), `spring.mail.host/port` trỏ vào container qua `@DynamicPropertySource`.
    - Keycloak đóng bằng WireMock (`@EnableWireMock`, `baseUrlProperties = "spring.http.serviceclient.keycloak.base-url"`). `KeycloakStubs` stub token endpoint và `GET /admin/realms/marketplace/users/{id}`.
    - Helper `Mailpit` gọi `GET /api/v1/search?query=<orderId>` và trả danh sách `{to, subject}` (field `messages[].To[].Address`, `messages[].Subject`; tổng là `messages_count`). Đầu mỗi test gọi `DELETE /api/v1/messages`.
    - Test:
      - `orderPaid_emailsBuyerAndSeller`: có 2 email, tới `b1@example.test` và `s1@example.test`, đúng tiêu đề.
      - `duplicateMessage_sendsOnce` (K6): cùng message-id gửi hai lần, rồi một message đánh dấu phía sau. Chỉ có 1 email cho đơn.
      - `smtpDown_isRetried_thenSentOnce`: `@MockitoSpyBean JavaMailSender` ném `MailSendException` hai lần đầu rồi gửi thật. Cuối cùng có 1 email; `order-events-dlt` rỗng.
      - `keycloakDown_isRetried_thenSent`: scenario WireMock trả `503` lần đầu rồi `200`. Có 1 email, không có gì trong dead-letter topic.
      - `recipientUnknownOrWithoutEmail_isSkipped`: `404`, và `200` không có `email`. Message có trong `processed_messages`, 0 email, dead-letter topic rỗng.
      - `emailLookups_areCached`: hai event của cùng người mua chỉ gọi `GET /admin/.../users/b1` một lần.
      - `vietnameseSubjectAndShopName_arriveIntact`: shop `Nhà Trà Đặc Sản`. Mailpit trả `Subject` bằng đúng chuỗi `Shop Nhà Trà Đặc Sản có đơn mới đã thanh toán`.
      - `malformedOrderEvent_goesToDlt`: thiếu `orderId` hoặc `buyerId`.
      - `health_isOpen_andNothingElseIs`.

- [ ] **Step 4: Chạy test, phải hỏng.**
  Run: `./mvnw -B -pl notification-service -am test`
  Expected: FAIL (chưa có class).

- [ ] **Step 5: Cài đặt.**
  - `OrderEventListener`: đọc `message-type`; loại không có trong bảng thì bỏ qua trước khi gọi `process`. Trong `process`: `Emails.forEvent`, rồi với mỗi `Draft`: `Recipients.emailOf` và gửi bằng `JavaMailSender` qua `MimeMessageHelper(message, "UTF-8")`, `setText(body, false)`.
  - `Recipients`:
    - nhớ email bằng một `ConcurrentHashMap`, không có hạn: demo không đổi email, ghi là giới hạn trong journal;
    - `HttpClientErrorException.NotFound` → `Optional.empty()`;
    - `RestClientException` khác → `TransientFailureException`.
  - Lỗi `MailException` khi gửi cũng bọc thành `TransientFailureException`.

- [ ] **Step 6: Chạy test, phải qua.**
  Run: `./mvnw -B -pl notification-service -am verify`
  Expected: PASS.

- [ ] **Step 7: Commit.**

  ```bash
  git add pom.xml notification-service keycloak/marketplace-realm.json
  git commit -m "feat(notification): email buyers and sellers about their orders through Mailpit, recipients from Keycloak"
  ```

---

