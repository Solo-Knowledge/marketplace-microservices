### Task 6: Stack, script và dựng lại read model

**Files:**
- Create: `scripts/rebuild-order-query.sh`
- Modify: `compose.yaml`, `postgres/init/01-databases.sh`, `.env.example`, `scripts/lib.sh`, `smoke.sh`, `demo-outage-recovery.sh`, `k6-duplicate-replay.sh`, `trace-order.sh`, `k1-payment-retry.sh`, `k2-flash-sale.sh`, `k4-payment-outage.sh`, `demo-payment-timeout.sh`

**Interfaces:**
- Produces, trong `scripts/lib.sh`:
  - `wait_order_routed TOKEN [SECONDS]`: dò bằng `POST /api/orders/00000000-0000-0000-0000-000000000000/cancel` tới khi nhận `404`. Cần token người mua.
  - `wait_order_query_routed TOKEN [SECONDS]`: dò bằng `GET /api/orders` tới khi nhận `200`.
  - `sql DATABASE QUERY`, `total_lag GROUP`, `offsets GROUP`: chuyển từ `k6-duplicate-replay.sh`; xoá bản `sql` giống hệt trong K2. Giữ nguyên bản `sql QUERY` một tham số của K3.

- [ ] **Step 1: Compose.** Service `order-query` theo mẫu `shipping`: `depends_on` postgres và kafka; `SPRING_DATASOURCE_URL`, `ORDER_QUERY_DB_PASSWORD`, `KAFKA_BOOTSTRAP_SERVERS`, và `KEYCLOAK_JWKS` như service `order`; cổng `8090:8090`. Gateway thêm `ORDER_QUERY_URL: http://order-query:8090`, `GATEWAY_ORDER_QUERY_TIMEOUT` và `depends_on`. Thêm `create_database order_query …` vào script init, mật khẩu vào `postgres` và `.env.example`.

- [ ] **Step 2: `lib.sh` và các script gọi nó.** K1, K2, K4 và `demo-payment-timeout.sh` gọi cả hai hàm chờ. Các chỗ đọc trạng thái đúng một lần sau `POST …/pay` (`demo-payment-timeout.sh`, hai chỗ trong K4) đổi thành `wait_status <đơn> PAYING`. `trace-order.sh`: thêm `order-query-service` vào `EXPECTED_SERVICES`.

- [ ] **Step 3: `smoke.sh`.** Tham số thứ 13 `ORDER_QUERY_URL`, chờ khoẻ. Sau khi đơn A tới `DELIVERED`: danh sách của người mua và `GET /api/seller/shops/$shop_a/orders?status=DELIVERED` đều chứa đơn A; người bán khác gọi đường dẫn đó nhận `totalElements == 0`.

- [ ] **Step 4: `demo-outage-recovery.sh`, `k6-duplicate-replay.sh`.**
  - Phần 1 (Kafka chết): `GET` đơn vừa đặt trả `404`, còn `sql orders` cho thấy `PENDING`. Đây là hành vi mới có chủ đích: đơn đã được nhận nhưng chưa ai kể cho read model.
  - Phần 4 (Order chết): danh sách, chi tiết `$paid_order` và danh sách của người bán đều `200`.
  - K6: thêm group `order-query-service` (`order-events`), dừng, khởi động và chờ khoẻ cùng các service khác. Snapshot thêm `orders` (gồm `paid_at`, `search_text`), `order_lines`, `order_timeline` của database `order_query`.

- [ ] **Step 5: `rebuild-order-query.sh`.**
  1. Chờ lag 0. Ghi `(id, version)` của database `orders`, ba bảng read model (mỗi dòng bắt đầu bằng `order_id`), và tổng `LOG-END-OFFSET`.
  2. Dừng `order-query`; `TRUNCATE orders, order_lines, order_timeline, processed_messages`; đưa offset về đầu và khẳng định offset đã commit bằng 0, như K6.
  3. Khởi động, chờ khoẻ, chờ tổng offset đã commit không nhỏ hơn `LOG-END-OFFSET` đã ghi. Điều kiện này đúng cả khi vẫn có traffic. Hạn 600 s.
  4. Chờ lag 0 (tối đa 60 s), ghi lại `(id, status, version)` của `orders` và ba bảng. Chỉ so các đơn có `version` không đổi trong database `orders` giữa hai lần ghi: ba bảng phải y hệt, và `status`, `version` phải bằng database `orders`.
  5. In `REBUILD OK: <message> messages in <s>s (<n>/s), <a> orders compared, <b> changed meanwhile`; sai lệch thì in `diff` và `REBUILD FAILED`, thoát 1. Không có đơn nào để so cũng là `REBUILD FAILED`.
  6. `trap` luôn khởi động lại `order-query`.

- [ ] **Step 6: Chạy trên stack mới.**

  ```bash
  export COMPOSE_PROJECT_NAME=mp7a
  SHIPPING_DISPATCH_DELAY=2s SHIPPING_DELIVERY_DELAY=2s docker compose up -d --build
  bash scripts/smoke.sh                    # SMOKE OK
  bash scripts/rebuild-order-query.sh      # REBUILD OK
  bash scripts/k6-duplicate-replay.sh      # K6 OK
  bash scripts/demo-outage-recovery.sh     # DEMO OK
  ```

  Các cổng phải trống; nếu stack mặc định đang chạy thì `docker compose stop` nó trước (không `-v`).

  Kiểm tra script dựng lại bắt được sai lệch: tạm bỏ `processed_messages` khỏi câu `TRUNCATE`, chạy, phải thấy `REBUILD FAILED`; trả lại như cũ.

- [ ] **Step 7: Kiểm tra nâng cấp không mất dữ liệu.** Trong project `mp7a`: dừng `order-query`, `DROP DATABASE order_query` và `DROP USER order_query` để giả lập volume từ trước giai đoạn 7, đưa offset của group về đầu, rồi chạy lệnh sẽ ghi trong README:

  ```bash
  docker compose exec -T postgres psql -U postgres \
    -c "CREATE USER order_query WITH PASSWORD 'order_query'" -c "CREATE DATABASE order_query OWNER order_query"
  docker compose up -d --build
  ```

  Expected: `GET /api/orders` liệt kê lại các đơn cũ.

- [ ] **Step 8: Commit.** `feat(order-query): run it in the stack, with a rebuild script`

---

