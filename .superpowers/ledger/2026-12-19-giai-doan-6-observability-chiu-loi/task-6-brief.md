### Task 6: Hai dashboard

**Files:**
- Create: `observability/dashboards.yaml`, `observability/dashboards/orders.json`, `observability/dashboards/services.json`, `scripts/check-dashboards.sh`
- Modify: `compose.yaml`; `pom.xml` của gateway và order nếu Step 1 cho thấy thiếu metrics Resilience4j

**Interfaces:**
- Consumes: metrics của Task 1, 3 và 4; nhãn `service_name` (image đã đưa `service.name` thành nhãn).
- Produces: dashboard uid `orders` và `services`.

- [ ] **Step 1: Lấy tên metrics thật.** Sau khi chạy `smoke.sh`, đọc `GET $PROMETHEUS_URL/api/v1/label/__name__/values`. Phải có metrics bắt đầu bằng `http_server_requests_seconds`, `hikaricp_connections`, `tomcat_threads`, `kafka_consumer_fetch_manager_records_lag`, `resilience4j_circuitbreaker_state`, `marketplace_`. Thiếu nhóm Resilience4j thì thêm `io.github.resilience4j:resilience4j-micrometer`. Chỉ dùng tên đọc được ở bước này trong các bước sau.

- [ ] **Step 2: Viết `scripts/check-dashboards.sh`.** Với mỗi `expr` trong hai file JSON (kể cả panel nằm trong hàng thu gọn), thay `$__rate_interval` bằng `1m` và `$service` bằng `.*`, gọi `/api/v1/query`. Truy vấn lỗi hoặc không có chuỗi nào thì in tên panel và thoát khác 0. Đủ thì in `DASHBOARDS OK: <n> queries`. Counter có thể chưa từng tăng phải viết `… or vector(0)` trong chính dashboard.

  Run: `bash scripts/check-dashboards.sh`
  Expected: FAIL, chưa có dashboard.

- [ ] **Step 3: Dashboard "Đơn hàng và Saga" (`orders.json`).** Chữ tiếng Việt, từ trên xuống:
  1. Ba ô SLO trong 30 phút: checkout không `5xx` (99,5%), checkout dưới 250 ms (95%), giữ hàng trong 1 s (95%). Đỏ khi dưới mục tiêu.
  2. Checkout mỗi giây, và p50, p95, p99.
  3. Đơn đổi trạng thái theo loại event.
  4. Đơn đang chờ (`PENDING`, `PAYING`); lần thử thanh toán đang mở, `NEEDS_REVIEW` màu đỏ khi lớn hơn 0.
  5. Thời gian giữ hàng p50, p95, p99.
  6. Outbox: số dòng chờ và tuổi dòng cũ nhất, theo service.
  7. Consumer lag theo service; message vào dead-letter topic.

- [ ] **Step 4: Dashboard "Service" (`services.json`)**, biến `$service`:
  1. RED: request mỗi giây, tỉ lệ `5xx`, p95.
  2. Trạng thái breaker theo service và tên; lời gọi bị từ chối.
  3. HikariCP: đang dùng, đang chờ, tối đa.
  4. Thread Tomcat: đang bận, tối đa.
  5. Heap đang dùng so với tối đa; thời gian GC.

- [ ] **Step 5: Nạp sẵn dashboard.** Gắn `observability/dashboards.yaml` vào `/otel-lgtm/grafana/conf/provisioning/dashboards/marketplace.yaml` và thư mục JSON vào `/otel-lgtm/marketplace-dashboards`, cả hai chỉ đọc. `orders.json` là trang chủ (`GF_DASHBOARDS_DEFAULT_HOME_DASHBOARD_PATH`).

  Run: `docker compose --profile observability up -d lgtm && bash scripts/smoke.sh && bash scripts/check-dashboards.sh`
  Expected: `SMOKE OK`, `DASHBOARDS OK`.

- [ ] **Step 6: Commit.**

  ```bash
  git add observability compose.yaml scripts/check-dashboards.sh gateway/pom.xml order-service/pom.xml
  git commit -m "feat: dashboards for orders and services, with SLOs; check-dashboards.sh runs every query"
  ```

---

## Mốc 6c — Dùng nó

Số đo chính thức của Task 7 và 8 lấy trên máy local 16 nhân, để so được với 5c.

**Khi chạy bằng workflow `Execute plan`**, runner vẫn làm hai task này, theo các quy tắc sau:
- Ghi `nproc`, RAM và chữ "đo trên runner" cạnh mọi số liệu. Không so với 5c hay với baseline "before". Chỉ so các lần đo trên cùng runner, trong cùng một vòng chạy.
- Không đổi giá trị mặc định nào (`TRACING_SAMPLING`, pool, timeout) chỉ dựa vào số đo của runner. Code chỉ được sửa khi bằng chứng không phụ thuộc cấu hình máy, ví dụ outbox còn việc mà vẫn nghỉ (D3), và phải có test.
- Yêu cầu về tính đúng đắn của K1 đến K6 giữ nguyên. Kịch bản trượt chỉ vì máy yếu (`5xx` do quá tải, ngưỡng độ trễ) thì ghi đúng output, không sửa ngưỡng, không ghi là đạt.
- Mục nào của D1 đến D4 chưa đủ bằng chứng thì ghi "chưa kết luận, cần đo trên máy local".
- Những phép đo phải làm lại trên máy local được liệt kê, kèm lệnh, dưới "Cần người kiểm tra" trong ledger và trong journal. Hai task vẫn được coi là `complete` khi các quy tắc này đã được thực hiện.

Tạo `docs/journal/phase-6-observability-and-resilience.md` ngay từ Task 7 và ghi số liệu tới đâu đo tới đó.

