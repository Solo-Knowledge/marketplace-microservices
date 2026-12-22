### Task 3: Kịch bản S1, hành trình trộn

**Files:**
- Create: `scripts/bench/profiles.json`, `scripts/k6/s1-mixed-journey.js`

**Interfaces:**
- Consumes: `tokens.json`, `products.json` của Task 2 (mount vào `/work`).
- Produces:
  - `profiles.json`:
    ```json
    {"s1": {"probe": {"warmupVus": 5, "warmupSeconds": 60, "startVus": 5, "stepVus": 5, "steps": 3, "rampSeconds": 15, "holdSeconds": 60},
            "full":  {"warmupVus": 50, "warmupSeconds": 120, "startVus": 50, "stepVus": 50, "steps": 20, "rampSeconds": 15, "holdSeconds": 120}},
     "s2": {"probe": {"waves": [20, 40], "quota": 10, "saleSeconds": 45, "gapSeconds": 20, "retryEverySeconds": 1},
            "full":  {"waves": [200, 400, 800, 1200, 1600, 2000], "quota": 50, "saleSeconds": 90, "gapSeconds": 30, "retryEverySeconds": 1}}}
    ```
    Giá trị `full` là giá trị khởi đầu, plan 8b-2 sẽ chốt.
  - Thời gian của bậc `n`:
    - bậc 0 là khởi động (warmup), không tính vào kết quả;
    - bậc `n ≥ 1` có `vus = startVus + (n-1)*stepVus`, gồm `rampSeconds` tăng tải rồi `holdSeconds` giữ.
    Cửa sổ được chấm của bậc là phần giữ. Bậc 0 cũng có một phần giữ dài `warmupSeconds`.
  - Script đọc `PROFILE` (tên profile), `RUN_ID`, `BASE_URL`, đọc `profiles.json` từ `/bench/profiles.json`. Mỗi request mang tag `action` ∈ {`browse`,`cart`,`buy`,`buy_poll`} và tag `step` (số bậc tính từ thời gian đã chạy). Tag `name` theo endpoint: `products_list`, `product_get`, `cart_put`, `cart_get`, `checkout`, `order_poll`, `pay`, `order_get`.
  - Counter: `checkouts_ok`, `checkouts_attempted`, `orders_paid`. Trend: `buy_journey` (ms, từ checkout tới khi thấy `PAID`).

- [ ] **Step 1: Viết `profiles.json` và `s1-mixed-journey.js`.**
  - Executor `ramping-vus`; stages sinh từ profile. Bậc 0 tăng lên `warmupVus` trong `rampSeconds` rồi giữ `warmupSeconds`.
  - VU thứ i dùng `tokens[i-1]`; mảng token nạp bằng `SharedArray`.
  - Mỗi vòng lặp chọn một hành động theo tỉ lệ 70/20/10, rồi `sleep(1 + Math.random()*2)`:
    - **xem**: `GET /api/products?page=<0..9>&size=20` rồi `GET /api/products/<id ngẫu nhiên>`.
    - **giỏ**: `PUT /api/cart/items/<id>` với `quantity: 1`, rồi `GET /api/cart`.
    - **mua**:
      1. Xoá sạch giỏ.
      2. `PUT /api/cart/items/<id>` với `quantity: 1`.
      3. `POST /api/checkout` với header `Idempotency-Key: <RUN_ID>-<vu>-<iter>`.
      4. Poll `GET /api/orders/<id>` mỗi 0,5 s tới `RESERVED`, tối đa 10 s (`404` lúc đầu là bình thường).
      5. `POST /api/orders/<id>/pay`.
      6. Poll tới `PAID`, tối đa 20 s.
      7. `GET /api/orders/<id>`.
      Các lần poll mang `action: buy_poll`; mọi request khác của bước mua mang `action: buy`.
  - Các threshold luôn đúng: `http_req_duration{action:<a>,step:<n>}` với mọi `a ∈ {browse,cart,buy}`, `n ∈ 0..steps`. Thêm `http_reqs{action:<a>,step:<n>}` để summary có số đếm theo bậc.
  - `summaryTrendStats: ['med','p(95)','p(99)','max','count']`.
- [ ] **Step 2: Chạy thử trên k3d bằng profile `probe`.** Dùng `/tmp/bench-prep` của Task 2, sau khi chạy lại `prepare.sh layer1 15 /tmp/bench-prep`:
  ```bash
  docker run --rm --network host -v "$PWD/scripts/k6:/scripts:ro" -v "$PWD/scripts/bench:/bench:ro" -v /tmp/bench-prep:/work \
    -e PROFILE=probe -e RUN_ID=probe-s1 -e BASE_URL=http://localhost:8080 \
    -e K6_OTEL_EXPORTER_PROTOCOL=http/protobuf -e K6_OTEL_HTTP_EXPORTER_INSECURE=true \
    -e K6_OTEL_HTTP_EXPORTER_ENDPOINT=localhost:4318 -e K6_OTEL_EXPORT_INTERVAL=5s \
    grafana/k6:2.4.0 run -o opentelemetry --tag run_id=probe-s1 \
    --system-tags status,method,name,scenario,expected_response \
    --summary-export=/work/summary.json /scripts/s1-mixed-journey.js
  ```
  Kỳ vọng:
  - k6 thoát 0;
  - `summary.json` có `http_req_duration{action:buy,step:3}` với `count > 0`;
  - không có `429` trong `http_reqs`;
  - Prometheus có `http_reqs_total{run_id="probe-s1",action="browse"}`;
  - `sql orders "SELECT count(*) FROM orders WHERE status='PAID'"` bằng `checkouts_ok` của summary, hoặc nhỏ hơn đúng số đơn đang dở dang lúc dừng.
- [ ] **Step 3: Commit** `feat(bench): the S1 mixed journey`.

