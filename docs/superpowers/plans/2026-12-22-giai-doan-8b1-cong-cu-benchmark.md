# Giai đoạn 8b-1 — Công cụ benchmark: S1, S2, một lệnh chạy và report Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** `scripts/bench/bench.sh s1|s2 layer1|layer2` làm trọn một lần đo trên k3d: chờ máy rảnh, đưa state về ban đầu, chạy k6, dừng khi vỡ ngưỡng, kiểm tra độ đúng, lấy số liệu từ Prometheus và sinh report Markdown. Có thêm dashboard "Benchmark". Chạy thử bằng profile `probe` trên k3d của runner.

**Architecture:**
- k6 chạy trong Docker ngoài k3d. Nó gọi gateway (`localhost:8080`) và ghi số liệu bằng `-o opentelemetry` vào `localhost:4318`, tức LGTM của chart monitor. Mọi số liệu gắn tag `run_id`.
- Chart `marketplace` thêm CPU limit và hai file values cho hai lớp đo. Mỗi lần đo cài lại release `marketplace` và xoá PVC. Release `monitor` giữ nguyên, nên Prometheus còn số liệu của các lần trước.
- `scripts/bench/benchctl.py` (Python 3, chỉ dùng thư viện chuẩn) có bốn lệnh: `judge` chấm từng bậc trong lúc chạy, `collect` hỏi Prometheus rồi ghi số thô JSON, `report` sinh Markdown từ số thô, `summary` sinh trang tổng hợp. Phần logic có unittest với dữ liệu giả, không cần cluster.

**Tech Stack:** k6 `grafana/k6:2.4.0` (output `opentelemetry`), Prometheus trong `grafana/otel-lgtm:0.44.0` (HTTP API), Helm, kubectl, bash + curl + jq, Python 3 (thư viện chuẩn, `unittest`).

**Spec:** `docs/superpowers/specs/2026-12-22-giai-doan-8-monitor-va-benchmark-design.md`: mục 7.2 (dashboard "Benchmark"), 8 và 9. Mục 10 tiêu chí 4. Các mục còn lại của 8b (đo thật, report, kết luận) nằm ở plan `2026-12-22-giai-doan-8b2-do-va-report.md` và chạy trên máy của người làm dự án, không chạy trên runner *(người làm dự án chọn, 2026-12-22)*.

## Đã kiểm chứng khi lập kế hoạch (2026-12-22, máy local)

Đã chạy `grafana/k6:2.4.0 run -o opentelemetry` với `K6_OTEL_EXPORTER_PROTOCOL=http/protobuf`, `K6_OTEL_HTTP_EXPORTER_INSECURE=true`, `K6_OTEL_HTTP_EXPORTER_ENDPOINT=<host>:<port>`, ghi vào một container `grafana/otel-lgtm:0.44.0`. Kết quả:
- Tên metric trong Prometheus không có tiền tố: `http_reqs_total`, `http_req_duration_milliseconds_bucket|_count|_sum`, `http_req_failed_total`, `iterations_total`, `vus`, `vus_max`. Trend tự định nghĩa thành `<tên>_milliseconds_bucket` (khi khai báo `Trend(name, true)`).
- Tag của k6 thành nhãn: `run_id`, các tag tự đặt (`action`), `name`, `status`, `method`, `expected_response`, `scenario`, `url`. Có thêm `job="k6"`.
- Bucket mặc định (ms): `0 5 10 25 50 75 100 250 500 750 1000 2500 5000 7500 10000 +Inf`. Nghĩa là p95 tính từ Prometheus rất thô, nhưng tỉ lệ "dưới 250 ms" thì chính xác, vì 250 là một biên bucket.
- Chưa kiểm chứng: `K6_OTEL_*` có đổi được biên bucket hay không (không cần cho plan này).

## Global Constraints

- **Chỉ chạy trên k3d** (`STACK=k3d`). `bench.sh` gặp `STACK` khác thì thoát mã 2 kèm thông báo, trước khi gọi bất kỳ lệnh nào.
- **Ngưỡng SLO, tính riêng trong từng bậc** (mục 8.3), lấy y nguyên:
  - checkout không `5xx` ≥ 99,5%;
  - checkout dưới 250 ms ≥ 95%;
  - đơn giữ được hàng trong 1 s ≥ 95%;
  - lỗi HTTP chung (phía k6, `expected_response="false"`) < 1%;
  - hành động "xem" dưới 250 ms ≥ 95% (phía k6).
  Ba SLO đầu lấy từ số liệu của server. Truy vấn giống dashboard "Hệ thống" (`order-service`, `POST /api/checkout`, `marketplace_order_reservation_seconds`), chỉ khác là dùng `increase(...[<cửa sổ của bậc>])` tại thời điểm cuối bậc.
- **Tỉ lệ hành vi của S1** (mục 8.1): 70% xem, 20% giỏ, 10% mua; nghỉ ngẫu nhiên 1–3 s giữa hai hành động; mỗi VU là một người mua riêng; mọi người mua đều thanh toán.
- **Rate limit của gateway vẫn bật** (5 request/s, burst 10, tính theo người dùng). Mọi request của k6 gửi kèm token, kể cả khi xem sản phẩm. Không có token thì gateway tính theo IP, và mọi VU chung một IP.
- **Token lấy trước khi đo**, qua client Keycloak riêng `marketplace-bench` có thời hạn access token 14400 s. Không đổi `accessTokenLifespan` của realm, cũng không đổi client `marketplace-cli`.
- **Người mua ảo** tên `bench-buyer-%05d` (mật khẩu bằng tên), ví nạp 1000000.00. **Sản phẩm benchmark**: 200 sản phẩm trong một shop của `seller1`, giá 10.00, tồn kho mỗi sản phẩm 1000000. Đây là mức seed dư (mục 8.1).
- **Trạng thái ban đầu** (mục 8.4, để lại cho người làm, chọn ở đây): mỗi lần đo cài lại release `marketplace` và xoá mọi PVC của namespace `marketplace`. Kafka, PostgreSQL, Redis, Keycloak đều bắt đầu rỗng. Release `monitor` không đụng tới.
- **k6 ghi vào Prometheus bằng OTLP** (mục 9.1, đã kiểm chứng ở trên). `--system-tags` = `status,method,name,scenario,expected_response`; bỏ `url` để số series không tăng theo id sản phẩm.
- **p95 phía client theo bậc lấy chính xác từ `--summary-export` của k6**, không lấy từ bucket của Prometheus. Mỗi request mang tag `step`; script khai báo trước threshold luôn đúng `'http_req_duration{action:<a>,step:<n>}': ['max>=0']` cho mọi cặp, giống cách K2 và baseline đang làm.
- **Hai lớp đo:**
  - Lớp 1: mọi app 1 replica, HPA tắt.
  - Lớp 2: HPA bật cho `inventory` (1–3 replica, CPU 70%). Danh sách service HPA khác do plan 8b-2 điền sau lớp 1.
  - Cả hai lớp: CPU `requests` app 500m, `limits` 1000m; `TRACING_SAMPLING` 0.1; RAM như `values.yaml` hiện có (order và inventory 512Mi, lệch Compose, ghi vào điều kiện đo). Hạ tầng không đặt CPU limit (giới hạn 12 của thiết kế: hạ tầng không được scale). Các con số này là giá trị khởi đầu. Plan 8b-2 chốt lại một lần sau lần chạy dò, rồi giữ nguyên.
- **Máy bắn tải:** k6 dùng trung bình quá 2 nhân trong một bậc thì bậc đó bị đánh dấu "máy bắn tải có thể là chỗ nghẽn" và lần đo dừng (mục 8.3, 8.5).
- **Chờ máy rảnh:** chờ load average 1 phút < `BENCH_LOAD_MAX` (mặc định 3), tối đa 300 s. Quá hạn thì đi tiếp và ghi load lúc bắt đầu.
- **Số thô và report:** kết quả mặc định ghi vào `docs/benchmarks/`:
  - số thô `docs/benchmarks/raw/<YYYY-MM-DD>-<s1|s2>-<layer1|layer2>-run<k>.json`;
  - report `docs/benchmarks/<YYYY-MM-DD>-<s1|s2>-<layer1|layer2>.md` gộp các lần chạy.
  `BENCH_OUT` đổi được thư mục. **Trên runner luôn đặt `BENCH_OUT` ra ngoài repo và không commit số đo nào.** Token và file người mua nằm trong `${XDG_CACHE_HOME:-$HOME/.cache}/marketplace-bench/<run_id>/`, không bao giờ nằm trong repo.
- **Đo với profile `full` thì cây làm việc phải sạch**, không có thay đổi nào ở file đã track. Commit ghi vào report. Profile `probe` không cần điều này.
- Code, comment, commit viết tiếng Anh; report, dashboard, tài liệu viết tiếng Việt. Commit scope là `bench`, `k8s`, `monitor`.
- **Chạy trên runner GitHub Actions:** mỗi vòng là một máy mới (4 CPU). Task nào cần cluster thì tự dựng bằng `scripts/k3d-up.sh` (k3d, kubectl, helm cài vào `~/.local/bin` như 8a). Trên runner chạy bench với `BENCH_CPU_REQUEST=100m`, vì 11 × 500m không xếp được trên node 4 CPU. Số đo trên runner chỉ để chứng minh công cụ chạy được, không ghi làm kết luận.

## Review Focus

- **k6 bị dừng giữa chừng** (watcher gửi SIGINT, hoặc Ctrl-C). Kỳ vọng: vẫn có `summary.json`, `collect` và `report` vẫn chạy, report ghi bậc cuối là "dở dang" và không tính nó. Kiểm tra ở Task 6, Step 4.
- **Đơn dở dang khi dừng** (đã `RESERVED` nhưng chưa trả tiền, hoặc đang `PAYING`). Kỳ vọng: kiểm tra độ đúng chỉ dùng bất biến đúng ở mọi thời điểm, sau khi chờ hết `PAYING`, nên không báo sai. Kiểm tra ở Task 6, Step 4.
- **Prometheus chưa có số liệu của bậc cuối** (k6 xuất mỗi 5 s, collector 10 s). Kỳ vọng: `judge` chờ 15 s sau khi bậc kết thúc rồi mới chấm. Bậc không có mẫu nào thì là "không đủ số liệu", không phải "đạt". Unittest ở Task 4.
- **Bậc không có checkout nào** (VU ít, chỉ 10% mua). Kỳ vọng: SLO của checkout ở bậc đó là "không có mẫu", không chia cho 0, không tính là vỡ; report ghi rõ. Unittest ở Task 4.
- **Chạy hai lần trong cùng một ngày** (cùng kịch bản, cùng lớp). Kỳ vọng: `run<k>` tăng dần, không ghi đè số thô cũ; report gộp mọi lần chạy cùng ngày, kịch bản và lớp. Kiểm tra ở Task 6, Step 5.

## Cấu trúc file

```
deploy/helm/marketplace/templates/app.yaml        CPU request/limit theo app hoặc chung (Task 1)
deploy/helm/marketplace/values.yaml               appCpuLimit: "" (Task 1)
deploy/helm/marketplace/values-bench-layer1.yaml  (mới, Task 1)
deploy/helm/marketplace/values-bench-layer2.yaml  (mới, Task 1)
deploy/helm/marketplace/values-bench-example.yaml (xoá, Task 1; hai file trên thay nó)
keycloak/marketplace-realm.json                   client marketplace-bench (Task 1)
scripts/lib.sh                                    ensure_buyers (Task 2)
scripts/k2-flash-sale.sh                          dùng ensure_buyers (Task 2)
scripts/bench/profiles.json                       profile probe/full của S1, S2 (Task 3)
scripts/bench/prepare.sh                          đặt lại state, người mua, sản phẩm, token (Task 2)
scripts/k6/s1-mixed-journey.js                    (Task 3)
scripts/k6/s2-flash-sale.js                       (Task 5)
scripts/bench/benchctl.py                         judge, collect, report, summary (Task 4)
scripts/bench/tests/test_benchctl.py, tests/fixtures/*.json (Task 4)
scripts/bench/bench.sh                            một lệnh cho một lần đo (Task 6)
observability/dashboards-k8s/benchmark.json       dashboard "Benchmark" (Task 7)
scripts/check-dashboards.sh                       CHECK_AT, RUN_ID (Task 7)
.github/workflows/ci.yml, README.md, docs/guides/*.md, docs/journal/phase-8-kubernetes-and-benchmark.md (Task 8)
```

---

### Task 1: CPU limit trong chart, hai file values của lớp đo, client Keycloak cho benchmark

**Files:**
- Modify: `deploy/helm/marketplace/templates/app.yaml`, `deploy/helm/marketplace/values.yaml`, `keycloak/marketplace-realm.json`
- Create: `deploy/helm/marketplace/values-bench-layer1.yaml`, `deploy/helm/marketplace/values-bench-layer2.yaml`, `scripts/bench/tests/chart_test.sh`
- Delete: `deploy/helm/marketplace/values-bench-example.yaml` (sửa mọi chỗ README/guides/journal trỏ tới nó)

**Interfaces:**
- Produces:
  - values `appCpuLimit` (mặc định `""`, tức không có limit), `apps.<x>.resources.cpu` (request riêng, mặc định lấy `appCpuRequest`), `apps.<x>.resources.cpuLimit` (mặc định lấy `appCpuLimit`).
  - Hai file layer đặt `appCpuRequest: 500m`, `appCpuLimit: 1000m`, `env.TRACING_SAMPLING: "0.1"` cho mọi app. Riêng `values-bench-layer2.yaml` có thêm `apps.inventory.hpa: {enabled: true, minReplicas: 1, maxReplicas: 3, cpuUtilization: 70}`.
  - Client Keycloak `marketplace-bench`.

- [ ] **Step 1: Viết test chart `scripts/bench/tests/chart_test.sh`.** Test chạy `helm template` và dùng `yq` (image `mikefarah/yq:4`, chạy qua Docker như cách `check-chart-env.sh` đang làm) để khẳng định:
  - Values mặc định: Deployment `inventory` có `resources.requests.cpu == "200m"` và không có `resources.limits.cpu`.
  - Với `-f values-bench-layer1.yaml`: mọi Deployment app có `requests.cpu == "500m"`, `limits.cpu == "1000m"`, env `TRACING_SAMPLING == "0.1"`. Không có HPA nào. Có `spec.replicas == 1`.
  - Với `-f values-bench-layer2.yaml`: có đúng một HPA tên `inventory`, `maxReplicas == 3`, `averageUtilization == 70`. Deployment `inventory` không có `spec.replicas`.
  - Với `--set apps.cart.resources.cpu=300m`: chỉ `cart` có `requests.cpu == "300m"`.
  - In `CHART TESTS OK: <n> checks`, lỗi thì thoát 1.
- [ ] **Step 2: Chạy test.** `bash scripts/bench/tests/chart_test.sh`. Kỳ vọng: thất bại, vì thiếu file layer và chưa có `limits.cpu`.
- [ ] **Step 3: Sửa template, values; tạo hai file layer.** Comment đầu mỗi file layer giải thích lớp đó dùng để làm gì (mục 8.4) và rằng các con số là giá trị khởi đầu, plan 8b-2 sẽ chốt.
- [ ] **Step 4: Chạy lại test và `helm lint`.** `bash scripts/bench/tests/chart_test.sh && helm lint deploy/helm/marketplace && bash scripts/check-chart-env.sh`. Kỳ vọng: cả ba đạt.
- [ ] **Step 5: Thêm client `marketplace-bench` vào realm.** Client public, `directAccessGrantsEnabled: true`, `standardFlowEnabled: false`, `attributes."access.token.lifespan": "14400"`, cùng client scope mặc định với `marketplace-cli`. Kiểm tra trên k3d:
  1. `scripts/k3d-up.sh`.
  2. Lấy token của `buyer1` qua `marketplace-bench`; `exp - iat` của token phải bằng `14400`.
  3. Token đó gọi `GET /api/cart` qua gateway phải trả `200`. Nếu audience hay role khác `marketplace-cli` khiến kết quả không phải `200`, sửa client scope cho tới khi đạt.
  4. Token của `marketplace-cli` vẫn có `exp - iat == 1800`.
  Nếu attribute không làm đổi thời hạn thì dừng task, báo `BLOCKED` kèm token đã giải mã. Không được đổi thời hạn của realm.
- [ ] **Step 6: Kiểm tra throttle thật.** Áp file layer 1: `helm upgrade marketplace deploy/helm/marketplace -n marketplace --reset-then-reuse-values -f deploy/helm/marketplace/values-bench-layer1.yaml --set appCpuRequest=100m --wait --timeout 15m`. Chạy `STACK=k3d bash scripts/smoke.sh`, rồi hỏi Prometheus xem có `container_cpu_cfs_throttled_periods_total` và `container_cpu_cfs_periods_total` cho pod `marketplace` không.
  - Có: đổi panel "CPU bị throttle" của `system.json` thành `rate(throttled_periods) / rate(periods)` theo pod, cập nhật mô tả panel, và ghi tên metric vào journal (Task 8).
  - Không có: giữ panel như cũ, ghi "không có metric CFS dù đã đặt limit" vào journal.
  Sau đó `helm rollback` về revision trước, rồi `STACK=k3d bash scripts/smoke.sh`. Kỳ vọng: `SMOKE OK`.
- [ ] **Step 7: Commit** `feat(k8s): CPU limits and the two benchmark layers`.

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

### Task 4: `benchctl.py`: chấm bậc, lấy số liệu, sinh report

**Files:**
- Create: `scripts/bench/benchctl.py`, `scripts/bench/tests/test_benchctl.py`, `scripts/bench/tests/fixtures/` (phản hồi Prometheus giả, `summary.json` giả, số thô giả)

**Interfaces:**
- Consumes: `profiles.json` (Task 3); định dạng `summary.json` của k6 (Task 3, Step 2; chép một bản thật làm fixture).
- Produces, gọi được từ dòng lệnh:
  - `benchctl.py judge --prom URL --run-id ID --scenario s1 --profile P --start EPOCH --step N`.
    - In một dòng JSON `{"step":N,"vus":…,"verdict":"pass|fail|no-data","failed":["checkout_non5xx",…],"values":{…}}`.
    - Mã thoát: 0 khi đạt hoặc không có dữ liệu; 3 khi vỡ.
    - Chấm năm ngưỡng của Global Constraints trên cửa sổ giữ của bậc. Một SLO không có mẫu nào thì là `null`, không tính là vỡ. Cả năm đều `null` thì kết quả là `no-data`.
  - `benchctl.py collect --prom URL --meta META.json --summary SUMMARY.json --samples SAMPLES.jsonl --out RAW.json`.
    - Hỏi Prometheus (`query`, `query_range` bước 15 s) cho từng bậc.
    - Ghi số thô theo khuôn `{"meta":{…},"steps":[…],"services":{"<svc>":{"steps":[…]}},"series":{…},"k6":{…},"correctness":{…}}`.
  - `benchctl.py report RAW.json... --out REPORT.md`: sinh report của một kịch bản, một lớp, gộp nhiều lần chạy.
  - `benchctl.py summary --dir docs/benchmarks --out docs/benchmarks/README.md`.
  - Hàm thuần, unittest gọi trực tiếp, không mạng:
    - `step_windows(profile: dict, start: float) -> list[Window]`
    - `verdict(values: dict) -> tuple[str, list[str]]`
    - `capacity(steps: list) -> dict | None`
    - `bottleneck_candidates(services: dict, step: int) -> list[dict]`
    - `median_runs(raws: list) -> dict`
    - `render_report(raws: list) -> str`
    - `render_summary(reports: list) -> str`
  - Mọi lời gọi Prometheus đi qua một hàm `prom_query(url, expr, at)` / `prom_range(url, expr, start, end, step)`. Test thay hàm này bằng fixture.

**Các quyết định mà test khoá lại** (mục 9.2 và 11, chọn ở đây):
- **Sức chịu tải của một lần chạy** là bậc cuối cùng có `verdict == "pass"` mà mọi bậc trước nó cũng pass. Trả về `{"step","vus","rps_total","rps":{action:…}}`. Bậc 1 đã vỡ thì trả `None`, và report ghi "dưới mức bắt đầu".
- **Bậc dở dang** (cửa sổ giữ chưa chạy hết vì k6 bị dừng) không được chấm.
- **Ứng viên chỗ nghẽn** ở một bậc: mọi service thoả ít nhất một luật dưới đây, xếp theo thứ tự luật rồi theo mức vượt:
  1. CPU trung bình ≥ 90% `limits.cpu`;
  2. tỉ lệ throttle ≥ 25% (chỉ khi có metric CFS);
  3. HikariCP pending trung bình > 1;
  4. consumer lag cuối bậc > 100 và lớn hơn đầu bậc;
  5. với hạ tầng (không có limit): CPU trung bình ≥ 1,0 nhân và tăng ≥ 50% so với bậc trước.
  Không service nào thoả thì kết quả là "chưa xác định được".
- **Trung vị** tính trên ba lần chạy cho `vus`, `rps_total` và p95 từng hành động ở bậc sức chịu tải. Số lần chạy chẵn thì lấy trung bình hai giá trị giữa.
- **Biểu đồ** dùng `mermaid` `xychart-beta`:
  - VU theo bậc;
  - RPS theo bậc;
  - p95 checkout theo bậc, kèm một đường hằng 250.
  CPU từng service theo bậc là **bảng**, không vẽ biểu đồ, vì `xychart` không có chú thích cho nhiều đường. Report ghi lý do này một lần.
- Report theo đúng thứ tự 7 phần của mục 9.2. Phần "Điều kiện" gồm: commit, ngày, `nproc`, RAM, load trước/trong/sau, k3d và k3s, replica, `requests`/`limits` từng service, RAM thật của namespace `monitoring`, CPU/RAM của k6, tỉ lệ hành vi, ngưỡng SLO, `state.json`, và mọi điểm lệch Compose (order/inventory 512Mi, `TRACING_SAMPLING` 0.1).
- Report của S2 thay phần "Theo bậc" bằng "Theo đợt sale": người mua, request/s, p95 người thắng/thua, `desired`/`current` replica của HPA, và mốc thời gian HPA lần đầu lên quá 1. Report ghi S2 khác K2 ở những điểm nào: số người mua theo đợt, quota, nhiều đợt nối nhau, mọi người thắng đều trả tiền, người thua thử lại mỗi giây suốt đợt.

- [ ] **Step 1: Viết test.** Các test trong `test_benchctl.py`, tên theo `hànhĐộng_kếtQuả`:
  - `verdict_allPassing_passes`;
  - `verdict_checkout5xxAt99_4_fails` (ngưỡng 99,5%);
  - `verdict_browseUnder250At94_fails`;
  - `verdict_noCheckouts_isNullNotFail`;
  - `verdict_allNull_isNoData`;
  - `capacity_breaksAtStep4_returnsStep3`;
  - `capacity_breaksAtStep1_returnsNone`;
  - `capacity_skipsUnfinishedLastStep`;
  - `stepWindows_probeProfile_matchesDurations` (warmup 60 s + ramp 15 + giữ 60 cho từng bậc);
  - `bottleneck_cpuAt95PercentOfLimit_isFirst`;
  - `bottleneck_nothingHot_isUndetermined`;
  - `medianRuns_threeRuns_takesMiddle`;
  - `medianRuns_twoRuns_averagesMiddle`;
  - `renderReport_hasSevenSectionsInOrder` (dò tiêu đề `## 1.` … `## 7.`);
  - `renderReport_containsXychartWithSloLine`;
  - `renderReport_failedCorrectness_hasNoCapacityNumber` (phản mục tiêu ở mục 2);
  - `judge_waitsUntilStepEndPlus15s` (hàm `judge_at(window) == window.end + 15`);
  - `renderSummary_answersBothQuestions` (có "bao nhiêu user" và "service nào" kèm điều kiện).
- [ ] **Step 2: Chạy test.** `python3 -m unittest discover -s scripts/bench/tests -v`. Kỳ vọng: thất bại, vì chưa có `benchctl`.
- [ ] **Step 3: Viết `benchctl.py`.** Chỉ dùng thư viện chuẩn (`argparse`, `json`, `urllib`, `statistics`). Truy vấn PromQL của từng chỉ số để thành hằng có tên ở đầu file, tái dùng đúng biểu thức của `system.json`. `$service` thay bằng tên service cụ thể; `$__rate_interval` thay bằng `[<giây của cửa sổ>s]`.
- [ ] **Step 4: Chạy test.** Lệnh như Step 2. Kỳ vọng: mọi test đạt.
- [ ] **Step 5: Commit** `feat(bench): judge steps, collect from Prometheus and render the report`.

### Task 5: Kịch bản S2, flash sale phóng to

**Files:**
- Create: `scripts/k6/s2-flash-sale.js`

**Interfaces:**
- Consumes: `tokens.json`, `seller-token`, `products.json` (dùng `products[0..waves-1]`, mỗi đợt một sản phẩm), `profiles.json` mục `s2`.
- Produces:
  - Mỗi đợt `w` (đánh số từ 1):
    - seller tạo sale `POST /api/inventory/flash-sales` (giá 5.00, `quota`, mở sau 15 s, kéo dài `saleSeconds`);
    - `waves[w-1]` người mua bấm "Mua ngay" (`POST /api/flash-sales/<id>/orders`) trong vòng 1 s sau khi mở;
    - người thua (`409`) thử lại mỗi `retryEverySeconds` cho tới 5 s trước khi đợt kết thúc;
    - mọi người thắng đều trả tiền (chờ `RESERVED`, gọi `pay`, chờ `PAID`).
  - Giữa hai đợt nghỉ `gapSeconds`.
  - Tag: `wave` (số đợt), `action` ∈ {`buy_now`,`buy_poll`,`pay`}, `outcome` ∈ {`winner`,`loser`} cho `buy_now`.
  - Trend `buy_now_winner`, `buy_now_loser` (ms). Threshold luôn đúng cho `{wave:<w>}` của hai Trend này, để summary có p95 theo đợt.
  - Ghi `sales.json` (`[{wave, saleId, productId, quota, opensAt, endsAt}]`) vào `/work`, qua `handleSummary`.

- [ ] **Step 1: Viết `s2-flash-sale.js`.** Dựa trên `k2-flash-sale.js`; ghi trong comment đầu file những điểm S2 khác K2 (như Task 4). Thời điểm mở của đợt `w` tính từ thời điểm đã tạo sale, không dùng thời gian của máy.
- [ ] **Step 2: Chạy thử trên k3d với profile `probe` ở lớp 2.**
  1. `STACK=k3d BENCH_CPU_REQUEST=100m bash scripts/bench/prepare.sh layer2 40 /tmp/bench-prep`.
  2. Chạy k6 như Task 3, Step 2, với `s2-flash-sale.js` và `RUN_ID=probe-s2`.
  3. Kiểm tra từng sale trong `sales.json`:
     - `sql orders "SELECT count(*) FROM orders WHERE flash_sale_id='<id>' AND status='PAID'"` bằng `quota`;
     - số người mua có hơn một đơn trong sale là 0;
     - `remaining` của sale là 0.
  4. Trong Prometheus có `kube_horizontalpodautoscaler_status_desired_replicas{horizontalpodautoscaler="inventory"}`.
  Ghi lại HPA có scale hay không. Trên runner, với profile probe, không bắt buộc phải scale.
- [ ] **Step 3: Commit** `feat(bench): the S2 scaled-up flash sale`.

### Task 6: `bench.sh`, một lệnh cho một lần đo

**Files:**
- Create: `scripts/bench/bench.sh`

**Interfaces:**
- Consumes: `prepare.sh` (Task 2), hai script k6 (Task 3, 5), `benchctl.py` (Task 4), `profiles.json`.
- Produces: `scripts/bench/bench.sh <s1|s2> <layer1|layer2> [--profile probe|full] [--runs N]`. Mặc định là profile `full` và 1 lần chạy. Mỗi lần chạy làm 9 bước:
  1. **Kiểm tra trước khi chạy.** `STACK=k3d`. Profile `full` thì cây làm việc phải sạch. `run_id = <YYYYMMDD-HHMMSS>-<s>-<layer>-run<k>`; `k` là số lần chạy đã có trong ngày cộng 1, đếm từ `BENCH_OUT/raw`.
  2. **Chờ máy rảnh**, theo Global Constraints.
  3. **Chuẩn bị.** Gọi `prepare.sh <layer> <số VU tối đa của profile, hoặc tổng người mua lớn nhất của S2> <workdir>`.
  4. **Bắt đầu lấy mẫu nền mỗi 5 s** vào `samples.jsonl`: `/proc/loadavg`, `docker stats --no-stream` của container k6 (CPU tính bằng nhân, RAM theo MiB), `kubectl top pods -n monitoring` (RAM của monitor).
  5. **Chạy k6 trong một container có tên** (`bench-k6-<run_id>`), với các cờ như Task 3, Step 2, và `--summary-export`.
  6. **Chấm từng bậc trong lúc k6 chạy** (chỉ S1; S2 chạy hết mọi đợt). Ở mỗi `window.end + 15 s`, gọi `benchctl.py judge`. Gặp một trong hai trường hợp sau thì gửi `docker kill --signal=SIGINT bench-k6-<run_id>`, rồi ghi lý do dừng vào `meta.json`:
     - `judge` thoát 3;
     - CPU trung bình của k6 trong bậc vượt 2 nhân (khi đó `stopReason = "load-generator"`).
  7. **Kiểm tra độ đúng**, sau khi chờ tối đa 60 s cho tới khi không còn đơn `PAYING`. Ghi kết quả vào `correctness.json`, mỗi kiểm tra `{name, ok, detail}`:
     - mọi sản phẩm có `available + reserved + committed == tồn kho ban đầu` và `available >= 0`;
     - mọi dòng `checkouts` có đúng một đơn;
     - số dòng `checkouts` nằm giữa `checkouts_ok` và `checkouts_attempted` của k6;
     - số debit `SUCCEEDED` bằng số đơn `PAID`, và tổng tiền của chúng bằng nhau;
     - với S2, thêm ba kiểm tra theo từng sale như Task 5, Step 2.
  8. **Lấy số liệu.** `benchctl.py collect` ghi `BENCH_OUT/raw/<date>-<s>-<layer>-run<k>.json`.
     - `meta.json` gồm: `run_id`, commit, `imageTag`, profile, layer, `nproc`, `free -m`, load trước/sau, phiên bản k3d, k3s, k6, `helm get values marketplace -o json`, `kubectl get deploy,hpa -n marketplace -o json` gọn lại thành replica và resources, `state.json`, `stopReason`.
     - Token không bao giờ được ghi vào số thô.
  9. **Sinh report.** Sau lần chạy cuối, `benchctl.py report` gộp mọi file số thô cùng ngày, kịch bản và lớp vào `BENCH_OUT/<date>-<s>-<layer>.md`. In `BENCH OK: <report>`, hoặc `BENCH FAILED: <lý do>` (thoát 1) khi một kiểm tra độ đúng thất bại. Report vẫn được sinh và ghi rõ là thất bại.
  - Ngắt giữa chừng (`trap` cho `INT`/`TERM`/`EXIT`): dừng container k6, dừng việc lấy mẫu, giữ những gì đã có, không xoá `BENCH_OUT`.

- [ ] **Step 1: Viết `bench.sh`.** Theo khuôn của các script hiện có: `set -euo pipefail`, `source scripts/lib.sh`, `FAIL_PREFIX="BENCH FAILED"`.
- [ ] **Step 2: Kiểm tra lối thoát sớm.** `STACK=compose bash scripts/bench/bench.sh s1 layer1` phải thoát mã 2 với thông báo chỉ chạy trên k3d. Thêm một thay đổi giả vào `README.md`, rồi chạy `STACK=k3d bash scripts/bench/bench.sh s1 layer1 --profile full`: kỳ vọng thoát mã 2, thông báo "cây làm việc chưa sạch". Sau đó `git checkout README.md`.
- [ ] **Step 3: Chạy S1 trọn vẹn bằng profile probe.** `STACK=k3d BENCH_CPU_REQUEST=100m BENCH_OUT=/tmp/bench-out bash scripts/bench/bench.sh s1 layer1 --profile probe`. Kỳ vọng:
  - in `BENCH OK`;
  - report trong `/tmp/bench-out` có đủ 7 phần, có ít nhất một khối `xychart-beta`, có bảng CPU từng service;
  - trong số thô không có chuỗi nào khớp `eyJ` (dấu hiệu của JWT).
- [ ] **Step 4: Ngắt giữa chừng.** Chạy lại lệnh ở Step 3 với `timeout -s INT 150` (rơi vào khoảng bậc 1). Kỳ vọng:
  - không còn container `bench-k6-*` (`docker ps`);
  - số thô có `stopReason = "interrupted"`;
  - report ghi bậc dở dang là "dở dang" và không chấm nó;
  - các kiểm tra độ đúng đều `ok`.
- [ ] **Step 5: Chạy hai lần.** Chạy lại lệnh ở Step 3 với `--runs 2`. Kỳ vọng: hai file số thô mới mang số `run<k>` tiếp theo số lớn nhất đã có trong ngày, không ghi đè file cũ; report có một hàng cho mỗi lần chạy và một hàng trung vị.
- [ ] **Step 6: Chạy S2 bằng profile probe.** `STACK=k3d BENCH_CPU_REQUEST=100m BENCH_OUT=/tmp/bench-out bash scripts/bench/bench.sh s2 layer2 --profile probe`. Kỳ vọng: `BENCH OK`; report có phần "Theo đợt sale" và cột HPA.
- [ ] **Step 7: Commit** `feat(bench): one command for a measured run`.

### Task 7: Dashboard "Benchmark"

**Files:**
- Create: `observability/dashboards-k8s/benchmark.json`
- Modify: `scripts/check-dashboards.sh`

**Interfaces:**
- Produces:
  - Dashboard uid `benchmark`, tên "Benchmark", làm mới 5 s, biến `run_id` (`label_values(http_reqs_total{job="k6"}, run_id)`).
  - Hàng trên, phía k6, lọc theo `run_id="$run_id"`:
    - VU (`vus`);
    - request/giây theo `action`;
    - tỉ lệ "xem dưới 250 ms" và "checkout dưới 250 ms" (từ bucket `le="250"`);
    - lỗi theo `action` (`expected_response="false"`);
    - p95 người thắng/thua của S2 theo `wave`.
  - Hàng dưới, phía server, cùng trục thời gian:
    - p95 checkout của `order-service`;
    - CPU theo pod so với limit;
    - HikariCP pending;
    - consumer lag;
    - replica hiện có / mong muốn của HPA.
  - `check-dashboards.sh` nhận thêm hai biến:
    - `CHECK_AT` (epoch giây): truyền `time=` cho mọi truy vấn;
    - `RUN_ID`: thay `$run_id`.
    Khi `RUN_ID` được đặt, `benchmark.json` có trong danh sách kiểm tra. Khi không đặt, dashboard này được bỏ qua. Panel S2 nằm trong `EMPTY_OK` khi `run_id` là của S1, và ngược lại với panel của S1.

- [ ] **Step 1: Viết `benchmark.json`.** Dùng lại khuôn panel, đơn vị và tiếng Việt của `system.json`.
- [ ] **Step 2: Sửa `check-dashboards.sh`.**
- [ ] **Step 3: Kiểm tra.** Sau một lần chạy probe S1 (Task 6, Step 3), chạy `STACK=k3d RUN_ID=<run_id> CHECK_AT=<thời điểm giữa bậc 3> bash scripts/check-dashboards.sh`. `<run_id>` và thời điểm lấy trong `meta.json`. Kỳ vọng: `DASHBOARDS OK`. Chạy thêm `STACK=k3d bash scripts/check-dashboards.sh`, không đặt `RUN_ID`: kỳ vọng vẫn `DASHBOARDS OK` như trước.
- [ ] **Step 4: Cập nhật `k3d-up.sh` nếu cần** để ConfigMap `dashboards` chứa file mới (`--from-file=observability/dashboards-k8s` đã lấy cả thư mục, nên chỉ cần kiểm tra). Mở `http://localhost:3000/d/benchmark` qua `curl` API `/api/dashboards/uid/benchmark`. Kỳ vọng: `200`.
- [ ] **Step 5: Commit** `feat(monitor): the benchmark dashboard`.

### Task 8: CI và tài liệu

**Files:**
- Modify: `.github/workflows/ci.yml`, `README.md`, `docs/guides/development.md`, `docs/guides/troubleshooting.md`, `docs/journal/phase-8-kubernetes-and-benchmark.md`, `docs/superpowers/specs/2026-12-08-marketplace-microservices-design.md` (mục 9)
- Create: `docs/benchmarks/README.md` (khung, chưa có số)

- [ ] **Step 1: CI.**
  - Job `chart` chạy thêm `bash scripts/bench/tests/chart_test.sh`.
  - Job mới `bench-tools` chạy `python3 -m unittest discover -s scripts/bench/tests -v` và shellcheck (`koalaman/shellcheck:v0.12.0`) cho `scripts/bench/*.sh`.
  - Chạy `docker run --rm -v "$PWD:/repo" -w /repo rhysd/actionlint:1.7.12`. Kỳ vọng: sạch.
- [ ] **Step 2: README.** Thêm mục "Benchmark":
  - một lệnh;
  - hai kịch bản, hai lớp, profile `probe`/`full`;
  - kết quả nằm ở `docs/benchmarks/`;
  - đo cần máy rảnh và cây làm việc sạch;
  - con số chỉ đúng trên máy đã đo;
  - dashboard "Benchmark".
  Ghi rõ là chưa có số đo; số đo đến từ plan 8b-2. Đổi mọi chỗ còn trỏ tới `values-bench-example.yaml`.
- [ ] **Step 3: Hướng dẫn.**
  - `development.md`: checklist "thêm một endpoint vào benchmark" (tag `action`/`name` trong k6; nếu cần thì thêm truy vấn mới vào `benchctl.py` và `benchmark.json`).
  - `troubleshooting.md`:
    - `prepare.sh` treo ở `helm uninstall` thì xoá release bằng tay rồi xoá PVC;
    - k6 nhận `429` thì có VU dùng chung token, hoặc request thiếu token;
    - `judge` báo `no-data` thì kiểm tra `K6_OTEL_*` và cổng 4318;
    - pod `Pending` ở lớp 2 thì giảm `BENCH_CPU_REQUEST`.
- [ ] **Step 4: `docs/benchmarks/README.md`.** Khung từ `benchctl.py summary` khi chưa có report nào: một câu nói chưa có lần đo nào, và cách chạy.
- [ ] **Step 5: Journal và trạng thái.**
  - Journal giai đoạn 8 thêm mục "Mốc 8b-1: công cụ benchmark":
    - quyết định của plan này (mục "Đã kiểm chứng", cách đặt lại state, luật ứng viên chỗ nghẽn, lý do không vẽ CPU bằng biểu đồ);
    - kết quả Task 1, Step 5 và 6 (thời hạn token, metric CFS);
    - thời gian `prepare.sh` và thời gian một lần chạy probe trên runner (ghi rõ runner 4 CPU, không phải số sức chịu tải);
    - "Cần người kiểm tra": xem dashboard "Benchmark" bằng mắt trong một lần chạy.
  - Mục 9 của thiết kế tổng: 8b-1 xong, 8b-2 chưa.
- [ ] **Step 6: Kiểm tra cuối.**
  - `python3 -m unittest discover -s scripts/bench/tests -v` xanh.
  - `bash scripts/bench/tests/chart_test.sh` xanh.
  - `helm lint` hai chart xanh.
  - `bash scripts/check-chart-env.sh` xanh.
  - Trên k3d dựng từ đầu: `STACK=k3d bash scripts/smoke.sh` xanh; `STACK=k3d BENCH_CPU_REQUEST=100m BENCH_OUT=/tmp/bench-final bash scripts/bench/bench.sh s1 layer1 --profile probe` in `BENCH OK`.
  - `./mvnw -B verify` xanh, vì realm có đổi.
  - `bash scripts/smoke.sh` trên Compose xanh.
- [ ] **Step 7: Commit** `docs: phase 8b-1, the benchmark tools`.
