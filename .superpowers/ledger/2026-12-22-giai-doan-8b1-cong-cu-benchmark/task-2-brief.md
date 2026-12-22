### Task 2: Đưa state về ban đầu và chuẩn bị dữ liệu (`prepare.sh`)

**Files:**
- Modify: `scripts/lib.sh`, `scripts/k2-flash-sale.sh`
- Create: `scripts/bench/prepare.sh`

**Interfaces:**
- Produces:
  - `ensure_buyers PREFIX FIRST LAST MIN_BALANCE` trong `lib.sh`. Hàm tạo user `printf '%s%05d' PREFIX n` khi chưa có (password bằng tên, realm role `buyer`), rồi nạp ví lên tối thiểu `MIN_BALANCE`. Song song 16 luồng, xin admin token mới cho mỗi lô 100 người.
    - Biến môi trường cần có: `KEYCLOAK_URL`, `KEYCLOAK_ADMIN_PASSWORD`, `WALLET_URL`, `WALLET_API_KEY`.
    - Định dạng số `%05d` áp cho benchmark. K2 giữ định dạng cũ `k2-buyer-%04d` qua biến `BUYER_FORMAT` (mặc định `%05d`).
  - `scripts/bench/prepare.sh LAYER BUYERS WORKDIR`:
    1. Cài lại release (`helm uninstall marketplace --wait`; `kubectl delete pvc --all -n marketplace --wait`; `scripts/k3d-up.sh` với `HELM_EXTRA_ARGS="-f deploy/helm/marketplace/values-bench-$LAYER.yaml ${BENCH_HELM_ARGS:-}"`).
    2. Chờ `smoke`-style: `wait_healthy` gateway, `wait_order_routed`, `wait_order_query_routed`.
    3. Tạo người mua `bench-buyer-00001..BUYERS` với số dư 1000000.00.
    4. Tạo shop và 200 sản phẩm như Global Constraints.
    5. Lấy token cho từng người mua qua `marketplace-bench`.
    Kết quả ghi vào `WORKDIR`:
    - `tokens.json`: mảng chuỗi, phần tử i là token của người mua i+1.
    - `products.json`: mảng id.
    - `seller-token`: một dòng.
    - `state.json`: `{"products":200,"stockPerProduct":1000000,"buyers":N,"orders":0,"helmRevision":<n>,"imageTag":"…"}`.
    In `PREPARE OK: <giây> s`.
  - `BENCH_CPU_REQUEST`, nếu đặt, được nối vào `BENCH_HELM_ARGS` thành `--set appCpuRequest=…`.

- [ ] **Step 1: Chuyển `ensure_buyer` của K2 vào `lib.sh` thành `ensure_buyers`.** K2 gọi `BUYER_FORMAT=%04d ensure_buyers k2-buyer- 1 1000 100`. Hành vi của K2 không đổi.
- [ ] **Step 2: Chạy K2 trên Compose để chứng minh không đổi hành vi.** `docker compose up -d --build` (dừng k3d bằng `scripts/k3d-down.sh` trước nếu đang chạy), `bash scripts/k2-flash-sale.sh redis`. Kỳ vọng: in `K2 OK`. Sau đó `docker compose stop`.
- [ ] **Step 3: Viết `prepare.sh`.** Bước 1 dùng `helm uninstall` chứ không dùng `helm upgrade`, vì PVC của StatefulSet không bị xoá khi upgrade. Không bao giờ đụng release `monitor` hay namespace `monitoring`.
- [ ] **Step 4: Chạy trên k3d.** `STACK=k3d BENCH_CPU_REQUEST=100m bash scripts/bench/prepare.sh layer1 50 /tmp/bench-prep`. Kỳ vọng:
  - `PREPARE OK`;
  - `jq length tokens.json` = 50, `jq length products.json` = 200;
  - `sql orders "SELECT count(*) FROM orders"` = 0;
  - số dư ví của `bench-buyer-00050` là `1000000.00`;
  - `kubectl -n monitoring get pods` không có pod nào khởi động lại do lệnh này.
- [ ] **Step 5: Chạy lại cùng lệnh, để xác nhận đặt lại thật sự.** Trước khi chạy, đặt một đơn bằng `bench-buyer-00001` (thêm vào giỏ, rồi checkout). Sau `prepare.sh`, `sql orders "SELECT count(*) FROM orders"` phải là 0, và `kafka_cli kafka-consumer-groups.sh --list` không còn offset cũ (group không có hoặc lag 0).
- [ ] **Step 6: Commit** `feat(bench): reset the release and seed buyers, products and tokens`.

