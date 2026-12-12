### Task 4: Monolith bỏ module cart và Kafka

**Files:**
- Delete: `monolith/src/main/java/com/marketplace/cart/` (cả package), `monolith/src/test/java/com/marketplace/cart/` (cả package)
- Create: `monolith/src/main/resources/db/migration/V13__drop_cart.sql`
- Modify: `monolith/pom.xml`, `monolith/src/main/resources/application.yml`, `monolith/src/test/java/com/marketplace/TestcontainersConfiguration.java`, `monolith/src/main/java/com/marketplace/common/security/SecurityConfig.java`, `monolith/src/main/java/com/marketplace/common/web/OpenApiConfig.java`, `monolith/src/test/java/com/marketplace/common/security/SecurityTests.java` (nếu có test về `/api/cart` hay `/internal/carts`)

- [ ] **Step 1: Xoá.**
  - Xoá package `cart` ở `main` và `test`.
  - `V13__drop_cart.sql`:

    ```sql
    -- The cart moved to the cart service (Redis), and with it the monolith's only Kafka listener.
    DROP TABLE cart_items;
    DROP TABLE processed_messages;
    ```

  - Bỏ `spring-boot-starter-kafka`, `testcontainers-kafka`, `spring-boot-starter-kafka-test` khỏi `monolith/pom.xml`; bỏ `spring.kafka` khỏi `application.yml`; bỏ `KafkaContainer` khỏi `TestcontainersConfiguration`.
  - `SecurityConfig` bỏ quy tắc `/api/cart/**` và `/internal/carts/**`.
  - `OpenApiConfig` title thành `"Marketplace monolith: catalog"`, version `"phase-5"`.

- [ ] **Step 2: Chạy test của monolith.**
  Run: `./mvnw -B -pl monolith -am verify`
  Expected: BUILD SUCCESS. `ModularityTests` chỉ còn `catalog` và `common`.

- [ ] **Step 3: Commit.**

  ```bash
  git add -A monolith
  git commit -m "refactor(monolith): the cart and the Kafka listener leave the monolith, only the catalog remains"
  ```

