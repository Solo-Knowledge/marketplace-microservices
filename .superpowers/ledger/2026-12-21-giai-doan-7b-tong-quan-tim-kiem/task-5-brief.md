### Task 5: Smoke test, dashboard và đo tốc độ phát lại

**Files:**
- Modify: `scripts/smoke.sh`, `scripts/rebuild-order-query.sh`, `observability/dashboards/orders.json`, `compose.yaml`, `.env.example`, `order-query-service/src/main/resources/application.yml`

**Interfaces:**
- Produces:
  - Biến `ORDER_QUERY_CONSUMERS`, nối tới `spring.kafka.listener.concurrency`, mặc định `1`.
  - `rebuild-order-query.sh` in thêm, trước dòng `REBUILD OK`: `Replay alone: <n> messages in <s>s (<r>/s), consumers=<c>`; hạn chờ đổi được bằng biến môi trường `REPLAY_TIMEOUT`, mặc định 600.

- [ ] **Step 1: `smoke.sh`.** Đổi tên sản phẩm A từ `Cheap` thành `Áo dài lụa`. Ngay sau phần danh sách của đơn A đã `DELIVERED`:
  - `timeline` của đơn A có đúng dãy `type`: `OrderPlaced, OrderReserved, OrderPaymentStarted, OrderPaid, OrderSellerConfirmed, OrderShipped, OrderDelivered`.
  - `GET /api/seller/shops/$shop_a/orders?q=ao%20DAI&status=DELIVERED` chứa đơn A; `q=khongco` cho `totalElements == 0`; `from=2026-02-30` trả `400`.
  - `GET …/orders/summary` của `seller1`: `.revenue.total == 39.98`, `.revenue.paidOrders == 1`, `(.revenue.byDay | length) == 30`, `.statusCounts.DELIVERED == 1`, `.statusCounts.CANCELLED == 1`, `.topProducts[0].quantity == 2`. Của `seller2`: tổng 0.

- [ ] **Step 2: Đo riêng việc phát lại.** Sau khi phát lại xong, script đọc từ database `order_query`: `count(*)` và `max(processed_at) - min(processed_at)` của `processed_messages`. Bảng vừa bị `TRUNCATE` nên con số này không gồm thời gian JVM khởi động. Khoảng thời gian bằng 0 thì in `n/a` thay cho tốc độ.

- [ ] **Step 3: Dashboard.** Panel `Consumer lag` đã gồm mọi service. Thêm vào `orders.json` panel stat `Read model: message chưa đọc` với `sum(kafka_consumer_fetch_manager_records_lag{service_name="order-query-service"})`, ngưỡng vàng 100, đỏ 1000, cạnh panel đó.

- [ ] **Step 4: Chạy trên stack mới.**

  ```bash
  export COMPOSE_PROJECT_NAME=mp7b
  export SHIPPING_DISPATCH_DELAY=2s SHIPPING_DELIVERY_DELAY=2s
  docker compose build
  TELEMETRY_ENABLED=true docker compose --profile observability up -d
  bash scripts/smoke.sh                                       # SMOKE OK
  bash scripts/check-dashboards.sh                            # DASHBOARDS OK
  bash scripts/rebuild-order-query.sh                         # Replay alone: … rồi REBUILD OK
  ORDER_QUERY_CONSUMERS=3 docker compose up -d order-query
  bash scripts/rebuild-order-query.sh                         # REBUILD OK, consumers=3
  bash scripts/k6-duplicate-replay.sh                         # K6 OK
  ```

- [ ] **Step 5: Commit.** `feat(order-query): check overview, search and timeline in smoke; replay rate and lag panel`

---

