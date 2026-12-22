### Task 6: Toxiproxy trong chart, K4 và K6 trên k3d

**Files:**
- Create: `deploy/helm/marketplace/templates/toxiproxy.yaml`
- Modify: `deploy/helm/marketplace/values.yaml`, `templates/app.yaml`, `scripts/lib.sh` (`chaos_up`), `scripts/k4-payment-outage.sh`, `scripts/k6-duplicate-replay.sh`

**Interfaces:**
- Consumes: `stack_stop`, `stack_start`, `stack_kill`, `k3d_upgrade`, `k3d_restore`, `kafka_cli`, `sql`.
- Produces:
  - `chaos.enabled` (mặc định `false`): tạo Deployment và Service `toxiproxy`, dùng ConfigMap `toxiproxy-config`, cổng `8474` mở ra host, cổng nghe `18082`, `18085` trong cluster.
  - Khi bật, template ghi đè `INVENTORY_URL` của `gateway` thành `http://toxiproxy:18082` và `WALLET_URL` của `payment` thành `http://toxiproxy:18085`, giống `chaos_up` của Compose.
  - `chaos_up` trên k3d: `k3d_upgrade --set chaos.enabled=true "$@"`. Script truyền thêm `--set` cho biến riêng của nó.

- [ ] **Step 1: Thêm Toxiproxy vào chart.** `helm template --set chaos.enabled=true deploy/helm/marketplace | grep -A1 'name: WALLET_URL'` cho `http://toxiproxy:18085`. `check-chart-env.sh` vẫn xanh (chỉ so tên).
- [ ] **Step 2: Sửa K4.**
  - Trên k3d, `ORDER_PAYMENT_DEADLINE=30s chaos_up` trở thành `chaos_up --set apps.order.env.ORDER_PAYMENT_DEADLINE=30s`.
  - `restore` gọi `k3d_restore`. `docker compose stop/start payment` đổi thành `stack_stop/stack_start payment`. Các truy vấn `psql` đi qua `sql`.
  - Thêm phần (c), chỉ trên k3d: đơn `RESERVED`, nạp tiền, `POST /pay`, rồi `stack_kill payment` ngay sau `202`. Chờ `PAID` trong 120 s, gọi `check_charged_once`, in `recovered <s> s after the pod was deleted`.
  - Phần (a) và (b) giữ kỳ vọng cũ.
- [ ] **Step 3: Sửa K6.** Đổi `docker compose up -d shipping` với độ trễ 2 s thành `k3d_upgrade --set apps.shipping.env.SHIPPING_DISPATCH_DELAY=2s --set apps.shipping.env.SHIPPING_DELIVERY_DELAY=2s` trên k3d. `stop`/`start` bảy service đổi sang `stack_stop`/`stack_start`; reset offset đi qua `kafka_cli`; `restore` gọi `k3d_restore`. Trên Compose hành vi giữ nguyên.
- [ ] **Step 4: Chạy trên k3d.**
  - `helm get values marketplace -n marketplace -o json > /tmp/before.json`, rồi `STACK=k3d bash scripts/k4-payment-outage.sh`. Kỳ vọng: `K4 OK`, có dòng của phần (c).
  - `helm get values … -o json | diff - /tmp/before.json` không có khác biệt. Mọi Deployment có replica như trước.
  - `STACK=k3d bash scripts/k6-duplicate-replay.sh`. Kỳ vọng: `K6 OK`, và cùng phép so values như trên.
- [ ] **Step 5: Kiểm tra lần bị ngắt.** `STACK=k3d timeout -s INT 45 bash scripts/k4-payment-outage.sh` (dừng giữa phần (a), lúc payment đang 0 replica). Kỳ vọng: `helm get values` như `/tmp/before.json`; `kubectl -n marketplace get deploy payment -o jsonpath='{.spec.replicas}'` → `1`; Toxiproxy đã gỡ (`chaos.enabled` không còn).
- [ ] **Step 6: Chạy lại K4, K6 trên Compose** (`k3d-down.sh`, `docker compose start`). Kỳ vọng: `K4 OK`, `K6 OK` như trước.
- [ ] **Step 7: Commit** `feat(scripts): run K4 and K6 on k3d`.

