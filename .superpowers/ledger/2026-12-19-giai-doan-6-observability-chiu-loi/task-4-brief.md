### Task 4: Grafana trong Compose, và kiểm tra trace trên stack thật

**Files:**
- Modify: `compose.yaml`, `.env.example`, `application.yml` của cả mười app
- Keep as drafted: `gateway/pom.xml`, `web/pom.xml`, `wallet-provider/pom.xml`
- Create: `scripts/trace-order.sh`
- Modify: `scripts/lib.sh`

**Interfaces:**
- Consumes: `orders.trace_context` (Task 3).
- Produces: service Compose `lgtm`, profile `observability`, cổng 3000 (Grafana), 3200 (Tempo), 9090 (Prometheus), 4318 (OTLP). Trong `lib.sh`: `TEMPO_URL`, `PROMETHEUS_URL`, `observability_up`, `trace_id_of ORDER_ID`.

- [ ] **Step 1: Thêm khối này vào `application.yml` của mười app**, gộp với khối `management` đang có.

  ```yaml
  management:
    tracing:
      sampling:
        probability: ${TRACING_SAMPLING:1.0}
      export:
        enabled: ${TELEMETRY_ENABLED:false}
    opentelemetry:
      tracing:
        export:
          otlp:
            endpoint: ${OTLP_URL:http://localhost:4318}/v1/traces
    otlp:
      metrics:
        export:
          enabled: ${TELEMETRY_ENABLED:false}
          url: ${OTLP_URL:http://localhost:4318}/v1/metrics
          step: 10s
          base-time-unit: seconds
    logging:
      export:
        enabled: false
    observations:
      enable:
        # The outbox polls every 200 ms: a span for each run would bury the real traces.
        tasks.scheduled.execution: false
        spring.security: false
    metrics:
      distribution:
        percentiles-histogram:
          "[http.server.requests]": true
        slo:
          "[http.server.requests]": 250ms
  server:
    tomcat:
      mbeanregistry:
        enabled: true
  ```

- [ ] **Step 2: Compose.** Neo YAML `x-telemetry` gồm `TELEMETRY_ENABLED: ${TELEMETRY_ENABLED:-false}`, `TRACING_SAMPLING: ${TRACING_SAMPLING:-1.0}`, `OTLP_URL: http://lgtm:4318`, gộp vào `environment` của mười app bằng `<<: *telemetry`. Service `lgtm`:
  - image `grafana/otel-lgtm:0.44.0`, `profiles: ["observability"]`, `mem_limit: 2g`
  - `GF_AUTH_ANONYMOUS_ENABLED: "true"`, `GF_AUTH_ANONYMOUS_ORG_ROLE: Admin`
  - bốn cổng ở trên, không gắn volume cho `/data`
  - không app nào `depends_on` nó

  Run: `docker compose config -q && docker compose --profile observability config -q`
  Expected: thoát 0.

- [ ] **Step 3: `lib.sh`.**
  - `observability_up`: `TELEMETRY_ENABLED=true docker compose --profile observability up -d "$@"`, rồi chờ Grafana (`/api/health`) và Tempo (`/ready`).
  - `trace_id_of ORDER_ID`: đọc `trace_context` trong database `orders`, in 32 ký tự trace id, `fail` nếu trống.

- [ ] **Step 4: `scripts/trace-order.sh [ORDER_ID]`.** Không có tham số thì tự tạo sản phẩm, checkout, nạp tiền, thanh toán, xác nhận, chờ `DELIVERED`. Sau đó hỏi `GET $TEMPO_URL/api/traces/<id>` tới khi đủ tám `service.name` sau, tối đa 60 s: `gateway`, `order-service`, `inventory-service`, `payment-service`, `wallet-provider`, `shipping-service`, `cart-service`, `notification-service`. Thiếu thì in tên service thiếu và thoát khác 0. Đủ thì in số span, thời gian chờ dài nhất trong outbox, link Grafana và `TRACE OK`.

- [ ] **Step 5: Chạy trên stack thật.**

  ```bash
  export TELEMETRY_ENABLED=true SHIPPING_DISPATCH_DELAY=2s SHIPPING_DELIVERY_DELAY=2s
  docker compose --profile observability up -d --build
  bash scripts/seed-demo.sh && bash scripts/trace-order.sh
  ```

  Expected: `TRACE OK`. Thiếu service nào thì lần theo chỗ đứt đầu tiên bằng superpowers:systematic-debugging.

- [ ] **Step 6: Kiểm tra nhiễu.** Để stack không tải 60 s, rồi tìm trace mới trong Tempo (`/api/search`). Expected: không có trace nào của job theo lịch. Có thì sửa tên trong `management.observations.enable`.

- [ ] **Step 7: `smoke.sh` trong ba trường hợp.**
  1. Telemetry bật: `SMOKE OK`.
  2. `docker compose --profile observability stop lgtm`: `SMOKE OK`. Đếm cảnh báo export của một service trong 60 s và ghi lại. Nếu quá 1 dòng mỗi 10 s thì hạ mức log của logger đó.
  3. Telemetry tắt, không có profile: `SMOKE OK`, và `docker compose ps` không có `lgtm`.

- [ ] **Step 8: Commit.**

  Run: `./mvnw -B verify`
  Expected: BUILD SUCCESS.

  ```bash
  git add compose.yaml .env.example scripts/lib.sh scripts/trace-order.sh '*/src/main/resources/application.yml' gateway/pom.xml web/pom.xml wallet-provider/pom.xml
  git commit -m "feat: traces and metrics to Grafana behind the observability profile; trace-order.sh checks a whole order"
  ```

---

## Mốc 6b — Breaker và dashboard

