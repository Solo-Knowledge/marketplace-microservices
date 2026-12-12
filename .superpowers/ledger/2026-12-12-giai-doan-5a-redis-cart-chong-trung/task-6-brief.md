### Task 6: Compose, smoke và K6 trên stack thật

**Files:**
- Create: `redis/users.acl`
- Modify: `compose.yaml`, `scripts/smoke.sh`, `scripts/k6-duplicate-replay.sh`

- [ ] **Step 1: Compose.**
  - Service `redis`:
    - image ghim theo Global Constraints;
    - `command` theo Global Constraints;
    - mount `./redis/users.acl:/usr/local/etc/redis/users.acl:ro` và volume `redisdata:/data`;
    - healthcheck `["CMD", "redis-cli", "--user", "healthcheck", "--pass", "x", "--no-auth-warning", "ping"]`;
    - `mem_limit: 256m`, cổng `6379:6379`.
  - Service `cart` (`MODULE: cart-service`):
    - `depends_on`: redis, kafka, keycloak (healthy);
    - env: `REDIS_HOST: redis`, `REDIS_PASSWORD: ${REDIS_CART_PASSWORD:-cart-dev-secret}`, `CATALOG_URL: http://monolith:8090`, `KAFKA_BOOTSTRAP_SERVERS: kafka:9092`, `KEYCLOAK_JWKS`, `KEYCLOAK_TOKEN_URI` như inventory;
    - `mem_limit: 320m`, cổng `8088:8088`.
  - `gateway` và `order` thêm `CART_URL: http://cart:8088`.
  - `monolith` bỏ `KAFKA_BOOTSTRAP_SERVERS` và `depends_on: kafka`.
  - Thêm volume `redisdata`.

- [ ] **Step 2: `smoke.sh`.**
  - Thêm tham số thứ 12 `[cart_url]` (mặc định `http://localhost:8088`) và `wait_healthy "$CART_URL"`.
  - Kiểm tra `403` của `/internal/carts/x` với token người mua gọi thẳng `$CART_URL`, không còn qua `$MONOLITH_URL`. Dòng `request 404 GET /internal/carts/x` qua gateway giữ nguyên.
  - Đoạn chống trùng có kết quả cố định, đặt **ở cuối** `smoke.sh`, trước khi in `SMOKE OK`. Đặt ở cuối để các dòng của checkout đầu đã bị xoá khỏi giỏ: gọi `wait_cart_empty_of` cho `product_a` và `product_b` trước. Nếu không, checkout trong đoạn này có thể gom lại các dòng cũ và làm sai tồn kho mà các bước trước kiểm tra.
    - Tạo một sản phẩm mới ở shop A (tồn kho 5) riêng cho đoạn này, thêm vào giỏ.
    - Checkout với `curl -H "Idempotency-Key: smoke-$(date +%s%N)"`, rồi gửi lại đúng request đó.
    - Kiểm tra cùng `checkoutId` và lần hai có header `Idempotent-Replayed: true` (`curl -D` ra file header).
    - Đơn này được để nguyên: nó hết hạn sau 15 phút và trả hàng, không ảnh hưởng bước nào khác.

- [ ] **Step 3: `k6-duplicate-replay.sh`.**
  - `GROUP_TOPICS`: `[cart-service]="order-events"` thay cho `[monolith]`.
  - Danh sách `stop`/`start`/`restore` đổi `monolith` thành `cart`; `wait_healthy` thêm `CART_URL` (mặc định `http://localhost:8088`).
  - **Trước snapshot đầu tiên**, cho `buyer1` bỏ lại `PRODUCT_OK` số lượng 1 vào giỏ. Mọi `OrderPlaced` cũ của sản phẩm này mang phiên bản giỏ cũ hơn, nên khi đọc lại không được xoá dòng này.
  - Snapshot thêm khối `# cart of buyer1` = `GET /api/cart` lấy `[.items[] | {productId, quantity}]`.
  - Comment đầu file cập nhật danh sách service.

- [ ] **Step 4: Chạy trên stack thật.**
  Run: `docker compose down -v && docker compose up -d --build && bash scripts/seed-demo.sh && bash scripts/smoke.sh && bash scripts/k6-duplicate-replay.sh && bash scripts/demo-outage-recovery.sh`
  Expected: in `SMOKE OK`, `K6 OK` (snapshot y hệt, kể cả giỏ của buyer1), `DEMO OK`. `demo-outage-recovery.sh` không phải sửa: khi tắt monolith, checkout vẫn trả `503` (tra sản phẩm); khi tắt Order, giỏ vẫn dùng được.

- [ ] **Step 5: Commit.**

  ```bash
  git add redis compose.yaml scripts/smoke.sh scripts/k6-duplicate-replay.sh
  git commit -m "build: Redis and the cart service in compose; smoke checks a replayed checkout; K6 replays the cart service"
  ```

