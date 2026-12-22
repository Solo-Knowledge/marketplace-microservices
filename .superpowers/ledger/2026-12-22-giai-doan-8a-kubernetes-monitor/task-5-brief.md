### Task 5: Dashboard "Hệ thống" và `check-dashboards.sh`, `trace-order.sh` trên k3d

**Files:**
- Create: `observability/dashboards-k8s/system.json`, `scripts/check-monitor-k3d.sh`
- Modify: `scripts/check-dashboards.sh`, `scripts/trace-order.sh`, `scripts/lib.sh` (`observability_up`), `observability/dashboards/orders.json`, `services.json`

**Interfaces:**
- Consumes: tên metric đã ghi ở Task 4, Step 4.
- Produces:
  - Dashboard uid `system`, tiêu đề "Hệ thống", `refresh: "5s"`, biến `$service`.
  - Mỗi panel dùng `$__rate_interval`. Không panel nào dùng cửa sổ dài hơn `1m`, để một thay đổi hiện ra trong khoảng 30 s.
  - Panel theo service:
    - "Pod sẵn sàng / mong muốn"
    - "CPU (nhân)", kèm `requests`
    - "RAM so với limit (%)"
    - "CPU bị throttle"
    - "Restart (15 phút)"
    - "OOM kill gần đây"
    - "Request/giây"
    - "Tỉ lệ 5xx"
    - "p95"
  - Panel chung:
    - "Consumer lag theo group"
    - "HikariCP đang chờ"
    - "HPA: replica hiện có / mong muốn"
    - Ba stat SLO, dùng cùng biểu thức với dashboard "Đơn hàng và Saga"
  - Hạ tầng (`postgres`, `kafka`, `redis`, `keycloak`) có mặt ở các panel CPU, RAM, restart.
  - `check-monitor-k3d.sh` in `MONITOR OK: pod restart seen in <s>s, OOM kill seen in <s>s`, và fail nếu một trong hai quá 30 s.

- [ ] **Step 1: Sửa `check-dashboards.sh` trước.** Trên k3d, thêm `observability/dashboards-k8s/system.json` vào danh sách; trên Compose giữ hai file cũ. Chạy `STACK=k3d bash scripts/check-dashboards.sh`. Kỳ vọng: FAIL, vì `system.json` chưa có.
- [ ] **Step 2: Viết `system.json` theo Interfaces.** Đổi `refresh` của `orders.json` và `services.json` từ `30s` thành `10s` (cả trên Compose).
- [ ] **Step 3: Chạy** `STACK=k3d bash scripts/check-dashboards.sh` sau `smoke.sh`. Kỳ vọng: `DASHBOARDS OK`.
- [ ] **Step 4: Sửa `trace-order.sh` và `observability_up`.** Trên k3d, `observability_up` không gọi Compose, chỉ chờ Grafana và Tempo. Còn `trace-order.sh` thì cần lần giao hàng ngắn: trên k3d gọi `k3d_upgrade --set apps.shipping.env.SHIPPING_DISPATCH_DELAY=2s --set apps.shipping.env.SHIPPING_DELIVERY_DELAY=2s` và `trap k3d_restore EXIT`. Chạy `STACK=k3d bash scripts/trace-order.sh`. Kỳ vọng: trace chứa đủ tám service, như tiêu chí 1 của giai đoạn 6.
- [ ] **Step 5: Viết `check-monitor-k3d.sh`.**
  - **Phần 1**: `kubectl -n marketplace delete pod -l app.kubernetes.io/name=catalog`, rồi hỏi Prometheus mỗi 2 s tới khi thấy pod mới, hoặc thấy số ready của `catalog` giảm rồi hồi lại, theo biểu thức của panel "Pod sẵn sàng". In số giây.
  - **Phần 2**: tạo pod `oom-probe` (`busybox:1.37`, `limits.memory: 16Mi`, lệnh `tail /dev/zero`) trong `marketplace`. Hỏi Prometheus tới khi biểu thức của panel "OOM kill gần đây" trả pod đó. In số giây, rồi xoá pod.
- [ ] **Step 6: Chạy nó.** Kỳ vọng: `MONITOR OK`, cả hai số dưới 30 s. Mở Grafana `localhost:3000` để chụp một ảnh dashboard "Hệ thống" lúc `smoke.sh` đang chạy, lưu `docs/images/phase-8-system.png`. Người kiểm tra sẽ xem lại bằng mắt; ghi vào journal là ảnh do agent chụp.
- [ ] **Step 7: Commit** `feat(monitor): add the realtime system dashboard`.

