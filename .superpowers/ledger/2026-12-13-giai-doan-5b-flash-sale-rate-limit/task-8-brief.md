### Task 8: Compose, smoke và các script hiện có trên stack thật

**Files:**
- Modify: `redis/users.acl`, `compose.yaml`, `scripts/smoke.sh`, `scripts/k6/k3-duplicate-checkout.js`
- Create: `http/flash-sale.http`

- [ ] **Step 1: Compose và ACL.**
  - `redis/users.acl`: thêm hai user theo Global Constraints; bỏ dòng comment "5b will add…".
  - `inventory`: `depends_on` thêm `redis: service_healthy`; env `REDIS_HOST: redis`, `FLASH_SALE_CLAIM_STRATEGY: ${FLASH_SALE_CLAIM_STRATEGY:-redis}`, `FLASH_SALE_CLAIM_LEASE: ${FLASH_SALE_CLAIM_LEASE:-2m}`, `SPRING_THREADS_VIRTUAL_ENABLED: ${VIRTUAL_THREADS:-false}`.
  - `order`: env `INVENTORY_URL: http://inventory:8082`, `ORDER_FLASH_SALE_PAYMENT_DEADLINE: ${ORDER_FLASH_SALE_PAYMENT_DEADLINE:-5m}`, `SPRING_THREADS_VIRTUAL_ENABLED: ${VIRTUAL_THREADS:-false}`.
  - `gateway`: `depends_on` thêm `redis: service_healthy`; env `REDIS_HOST: redis`, `GATEWAY_RATE_LIMIT_ENABLED: ${GATEWAY_RATE_LIMIT_ENABLED:-true}`, `GATEWAY_RATE_LIMIT_PER_SECOND: ${GATEWAY_RATE_LIMIT_PER_SECOND:-5}`, `GATEWAY_RATE_LIMIT_BURST: ${GATEWAY_RATE_LIMIT_BURST:-10}`.

- [ ] **Step 2: Thêm đoạn vào `smoke.sh`** (sau đoạn checkout lặp lại), in ra tiêu đề từng bước:
  1. `"Rate limit: the 11th checkout in a burst is refused with 429"`: `buyer17` bắn 11 `POST /api/checkout` liên tiếp với giỏ rỗng. 10 cái đầu không phải `429` (giỏ rỗng nên là `422`); cái thứ 11 là `429`, có `Retry-After`.
  2. `"Flash sale: one slot, two buyers"`:
     - `seller1` tạo sản phẩm, tồn kho 5, đợt sale giá 9.90, `quota 1`, `startsAt = now + 6s`, `endsAt = now + 10m`;
     - `buyer19` bấm trước giờ thì `409` `SALE_NOT_OPEN`; chờ tới giờ mở;
     - `buyer19` thì `200 PENDING`, `buyer20` thì `409` `SOLD_OUT`, `buyer19` bấm lại thì `200` cùng `id`;
     - chờ `RESERVED`, kiểm tra `paymentDeadline − now ≤ 5m`; nạp tiền nếu thiếu, thanh toán, chờ `PAID`;
     - `GET /api/inventory/{productId}` có `available == 4`.

- [ ] **Step 3: Giãn nhịp K3 cho vừa rate limit** (spec 9.2: "số request mỗi người nằm trong giới hạn rate limit"). Trong `k3-duplicate-checkout.js`, mỗi vòng kéo dài ít nhất 1,2 s (`sleep` phần còn thiếu ở cuối vòng): 5 checkout mỗi 1,2 s là dưới 5 request mỗi giây, và một loạt 5 cái nằm trong mức dồn 10. Thêm threshold `'http_reqs{status:429}': ['count==0']`.

- [ ] **Step 4: `http/flash-sale.http`**: tạo đợt sale, xem đợt sale, "Mua ngay", cùng mẫu với `checkout.http`.

- [ ] **Step 5: Chạy trên stack thật.**
  Run:

  ```bash
  docker compose down -v && docker compose up -d --build && bash scripts/seed-demo.sh \
    && bash scripts/smoke.sh && bash scripts/k6-duplicate-replay.sh && bash scripts/demo-outage-recovery.sh \
    && RESULT=k3-duplicate-checkout-phase-5b bash scripts/k3-duplicate-checkout.sh \
    && RESULT=checkout-baseline-phase-5b bash scripts/k6/run-baseline.sh
  ```

  Expected: `SEED OK`, `SMOKE OK`, `K6 OK`, `DEMO OK`, `K3 OK`; baseline không vi phạm threshold nào. Nếu baseline vi phạm ngay sau K3, chạy lại một lần khi load của máy dưới 3, rồi ghi cả hai lần vào journal (như 5a).

- [ ] **Step 6: Commit.**

  ```bash
  git add redis/users.acl compose.yaml scripts/smoke.sh scripts/k6/k3-duplicate-checkout.js http/flash-sale.http \
          scripts/k6/results/k3-duplicate-checkout-phase-5b.json scripts/k6/results/checkout-baseline-phase-5b.json
  git commit -m "build: Redis users for inventory and the gateway; smoke covers a flash sale and the rate limit; K3 paced under it"
  ```

