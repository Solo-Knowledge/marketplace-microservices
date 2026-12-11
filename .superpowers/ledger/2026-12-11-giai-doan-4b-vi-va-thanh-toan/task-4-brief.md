### Task 4: Script K1, K4 và M1

**Files:**
- Create: `scripts/k1-payment-retry.sh`, `scripts/k4-payment-outage.sh`
- Modify: `scripts/demo-payment-timeout.sh`

**Interfaces:**
- Consumes: hàm của `lib.sh` (Task 3).
- Quy ước chung: mỗi script mở đầu bằng comment mô tả kịch bản, cách chạy và việc nó dựng lại khi thoát. `trap restore EXIT` đưa `order` và `payment` về cấu hình mặc định bằng `docker compose up -d order payment`, không truyền biến tạm. Có `FAIL_PREFIX` riêng. Dòng cuối in `K1 OK`, `K4 OK` hoặc `M1 OK`. Mỗi script tự tạo shop và sản phẩm có slug `"<script>-$(date +%s)"`.

- [ ] **Step 1: `k1-payment-retry.sh`** (`buyer19`, `ORDER_PAYMENT_DEADLINE=30s docker compose up -d order`, chờ order healthy):
  1. **Thử lại sau khi thiếu tiền:**
     - lấy `b0`; tạo sản phẩm giá `b0 + 10.00`, tồn kho 5; checkout và chờ `RESERVED`;
     - trả tiền thì đơn quay về `RESERVED` với `INSUFFICIENT_FUNDS`;
     - in `"declined: balance <b0>, order <total>"`;
     - nạp 10.00, trả lại thì `PAID`, số dư bằng 0;
     - `debits_of` tăng đúng 2 (một lần thất bại, một lần thành công, hai mã khác nhau).
  2. **Quá hạn:** một checkout khác (tồn kho của sản phẩm thứ hai là 5, đặt 1) chờ `RESERVED`, rồi không làm gì. Đơn phải tới `CANCELLED` với `cancelReason == "PAYMENT_EXPIRED"` trong vòng 60 s, và tồn kho trở lại 5 trong vòng 30 s. In số giây từ `RESERVED` tới `CANCELLED`.

- [ ] **Step 2: `k4-payment-outage.sh`** (`buyer20`; chạy `ORDER_PAYMENT_DEADLINE=30s chaos_up`, nên cả hai phần dùng cùng một cấu hình):
  1. **(a) Payment chết:**
     - nạp đúng giá đơn; `docker compose stop payment`;
     - trả tiền nhận `202`, đơn `PAYING`;
     - ngủ 40 s (qua hạn chót 30 s), đơn **vẫn** `PAYING`;
     - ghi thời điểm rồi `docker compose start payment`; đơn tới `PAID` trong vòng 120 s;
     - số dư giảm đúng giá đơn một lần, `debits_of` tăng 1;
     - in `"recovered <n> s after payment started"`.
  2. **(b) Ví không với tới được:**
     - nạp đúng giá đơn; `toxic_proxy_enabled wallet false`;
     - trả tiền; chờ tới khi `payment_attempts.tries` của lần thử này ≥ 3 (đọc từ DB `payment`), đơn vẫn `PAYING`;
     - `toxic_proxy_enabled wallet true`, ghi thời điểm; đơn `PAID` trong vòng 60 s;
     - số dư giảm một lần, `debits_of` tăng 1;
     - in số lần thử và `"recovered <n> s after the wallet came back"`;
     - `restore` cũng bật lại proxy `wallet`.

- [ ] **Step 3: Viết lại `demo-payment-timeout.sh`** (`buyer20`, `chaos_up`):
  - nạp đúng giá đơn; thêm `toxic_latency wallet 5000 downstream`. Chỉ làm chậm chiều trả lời, nên ví trừ tiền ngay mà Payment hết giờ chờ (2 s);
  - trả tiền; chờ tới khi `tries` ≥ 2, lúc đó đơn vẫn `PAYING`;
  - kiểm tra `debits_of` tăng đúng 1 và số dư đã giảm đúng một lần, **trong khi vẫn đang chậm**. In `"wallet debited once, payment still waiting: tries=<n>"`;
  - `toxic_clear wallet`; đơn `PAID` trong vòng 60 s; số dư và `debits_of` không đổi thêm;
  - comment đầu file: "M1 (phase 3): the payment timed out and the order was cancelled although the money was taken. Since phase 4b: same merchantTxnId resent, charged once, order PAID".

- [ ] **Step 4: Chạy cả ba.**
  Run: `bash scripts/k1-payment-retry.sh && bash scripts/k4-payment-outage.sh && bash scripts/demo-payment-timeout.sh && bash scripts/smoke.sh`
  Expected: `K1 OK`, `K4 OK`, `M1 OK`, `SMOKE OK`; sau đó `docker compose ps` không còn biến tạm (order có hạn chót 15 phút, payment gọi thẳng `wallet-provider:8085`). Ghi lại các số giây in ra để dùng ở Task 5.

- [ ] **Step 5: Commit.**

  ```bash
  git add scripts
  git commit -m "test: K1 payment retry, K4 payment and wallet outage, M1 slow wallet charged once"
  ```

---

