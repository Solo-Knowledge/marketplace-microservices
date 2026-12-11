### Task 3: Compose, seed, smoke và các script đang trả tiền

**Files:**
- Modify: `Dockerfile`, `postgres/init/01-databases.sh`, `compose.yaml`, `toxiproxy/toxiproxy.json`, `scripts/lib.sh`, `scripts/seed-demo.sh`, `scripts/smoke.sh`, `scripts/demo-outage-recovery.sh`, `scripts/k6-duplicate-replay.sh`, `scripts/k5-slow-inventory.sh` (chỉ dòng hướng dẫn quay về chế độ thường), `http/checkout.http`
- Create: `scripts/top-up.sh`, `http/wallet.http`

**Interfaces:**
- Produces (Task 4 dùng), trong `lib.sh`:
  - `sub_of TOKEN`: in claim `sub`. Giải phần payload của JWT theo base64url: đổi `-_` thành `+/`, thêm `=` cho đủ bội số của 4, rồi `jq -r .sub`.
  - `wallet_balance SUB`: in số dư, `GET $WALLET_URL/wallets/SUB` kèm key.
  - `top_up SUB AMOUNT`: in số dư mới; HTTP khác `200` thì `fail`.
  - `amount_eq A B`: thành công khi `jq -n "$A == $B"` ra `true`.
  - `chaos_up`: giờ đặt thêm `PAYMENT_WALLET_URL=http://toxiproxy:18085`.
  - `toxic_proxy_enabled PROXY true|false`: `POST $TOXIPROXY_URL/proxies/PROXY` với `{"enabled": …}`.
  - `debits_of SUB`: in số dòng `debits` của người mua, qua `docker compose exec -T postgres psql -U wallet -d wallet -tA`.

- [ ] **Step 1: Hạ tầng.**
  - **Dockerfile:**
    - `COPY wallet-provider/pom.xml wallet-provider/`;
    - `EXPOSE` thêm 8085;
    - comment danh sách `MODULE` thêm `wallet-provider`.
  - **Init Postgres:** thêm `create_database wallet "${WALLET_DB_PASSWORD:-wallet}"`.
  - **compose.yaml:**
    - postgres có thêm `WALLET_DB_PASSWORD`;
    - service mới `wallet-provider`:
      - build `MODULE: wallet-provider`, chờ postgres healthy;
      - env `SPRING_DATASOURCE_URL: jdbc:postgresql://postgres:5432/wallet`, `WALLET_DB_PASSWORD`, `WALLET_API_KEY: ${WALLET_API_KEY:-wallet-dev-key}`;
      - `mem_limit: 320m`, cổng `8085:8085`;
      - comment: "plays the external wallet provider: outside the marketplace, API key instead of Keycloak";
    - payment có thêm `WALLET_URL: ${PAYMENT_WALLET_URL:-http://wallet-provider:8085}` và `WALLET_API_KEY`. **Không** thêm `depends_on` tới wallet-provider: Payment phải chịu được việc ví chưa sống (K4);
    - comment của `toxiproxy` nói thêm proxy `wallet`.
  - **toxiproxy.json:** thêm `{"name":"wallet","listen":"0.0.0.0:18085","upstream":"wallet-provider:8085","enabled":true}`.

- [ ] **Step 2: Sửa `lib.sh`** theo Interfaces ở trên. Thêm `scripts/top-up.sh USER AMOUNT`: lấy token của USER, tìm `sub`, gọi `top_up`, in `"<user> balance: <x>"`. Script này cho người chạy demo nạp tiền khi dùng web (6.8 của thiết kế tổng).

- [ ] **Step 3: Sửa `seed-demo.sh`.**
  - Chờ `$WALLET_URL` healthy.
  - Với `buyer1` và `buyer2`: nếu số dư nhỏ hơn 1000.00 thì nạp phần còn thiếu, để chạy lại script vẫn an toàn.
  - Comment của sản phẩm 12000.00 đổi thành: "costs more than the 1000.00 the seed gives each buyer: paying is declined until `scripts/top-up.sh buyer1 12000`".

- [ ] **Step 4: Viết lại phần thanh toán của `smoke.sh`.** Người mua là `buyer18`. Thêm tham số thứ 8 `wallet_url` (mặc định `http://localhost:8085`) và chờ nó healthy. Sau khi giỏ đã được xoá, luồng chạy như sau:
  1. Lấy `b0 = wallet_balance $sub`, **trước khi tạo sản phẩm B**. Giá B là `b0 + 50.00` (tính bằng `jq`); giá A giữ 19.99.
  2. Nạp 39.98 (bằng 2 × A). Trả A thì `PAID`, tồn kho A còn 3, số dư bằng `b0`.
  3. Trả B thì đơn quay về `RESERVED` với `paymentFailure == "INSUFFICIENT_FUNDS"`, giữ vòng chờ hiện có.
  4. Nạp 50.00. Trả B lần nữa thì `PAID`. Số dư bằng `0` (`amount_eq`). Tồn kho B còn 4.
  5. Kiểm tra huỷ đơn với một checkout mới gồm 1 sản phẩm A: chờ `RESERVED`, tồn kho A còn 2; huỷ thì `CANCELLED(BUYER_CANCELLED)`, tồn kho A trở lại 3.
  6. Người bán xác nhận A (giữ nguyên). Đây là chỗ 4c nối tiếp.

  Đổi các comment còn nhắc "fake wallet limit".

- [ ] **Step 5: Các script cũ có bước trả tiền.**
  - `demo-outage-recovery.sh`: trước `POST …/pay`, gọi `top_up "$(sub_of "$buyer")" 10.00`.
  - `k6-duplicate-replay.sh`:
    - nạp 30.00 trước khi trả 3 đơn;
    - ảnh chụp thêm `wallet_balance` của `buyer1` và số dòng `debits` có `merchant_txn_id` thuộc các `payment_attempts` của lượt chạy (đọc id từ DB `payment`, đếm ở DB `wallet`);
    - cập nhật comment đầu file.
  - `k5-slow-inventory.sh`: dòng "Back to normal mode" thành `docker compose up -d --force-recreate gateway payment`.
  - `http/checkout.http`: bỏ ví dụ "above the fake wallet limit".
  - `http/wallet.http`: 3 request của wallet-provider, có biến `@apiKey = wallet-dev-key`.

- [ ] **Step 6: Chạy trên stack thật.**
  Run:
  ```bash
  docker compose down -v && docker compose up -d --build
  bash scripts/smoke.sh && bash scripts/smoke.sh   # lần 2: b0 = 0, vẫn xanh
  bash scripts/seed-demo.sh && bash scripts/seed-demo.sh
  bash scripts/demo-outage-recovery.sh
  bash scripts/k6-duplicate-replay.sh
  ```
  Expected:
  - `SMOKE OK` hai lần;
  - `SEED OK` hai lần, và `buyer1` có số dư 1000.00 sau lần thứ hai;
  - `demo-outage-recovery.sh` và `k6-duplicate-replay.sh` kết thúc không có `FAILED`.

- [ ] **Step 7: Commit.**

  ```bash
  git add Dockerfile compose.yaml postgres toxiproxy scripts http
  git commit -m "build: run the wallet provider in compose; smoke pays with a real wallet and tops up after a decline"
  ```

---

