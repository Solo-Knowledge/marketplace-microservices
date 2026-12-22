# Phát triển

Cần JDK 25 và Docker; script cần thêm `curl` và `jq`. Maven đã có sẵn qua `./mvnw`.

## Vòng lặp hằng ngày

Cách nhanh nhất là viết test rồi chạy riêng test đó. Test tự dựng PostgreSQL, Kafka và Redis bằng Testcontainers, không cần stack đang chạy:

```bash
./mvnw -pl order-service -am test -Dtest=CheckoutTests -Dsurefire.failIfNoSpecifiedTests=false
```

- `-am` build luôn `common`. Thiếu nó, Maven lấy bản `common` cũ trong `~/.m2`.
- `-Dsurefire.failIfNoSpecifiedTests=false` để Maven không báo lỗi vì `common` không có test tên đó.

Muốn thử trên stack thật thì build lại đúng service vừa sửa:

```bash
docker compose up -d --build order
bash scripts/smoke.sh
```

Trước khi mở PR, chạy `./mvnw verify`. CI chạy lại lệnh này rồi chạy `smoke.sh` trên một stack mới.

### Debug một service trong IDE

Lấy `order-service` làm ví dụ, phần còn lại vẫn chạy trong Compose:

1. `docker compose stop order gateway web`. Phải dừng container `order`, nếu không hai bản cùng consumer group sẽ chia nhau message và breakpoint của bạn chỉ dừng ở một phần trong số đó. Gateway và web cũng phải chạy ngoài, vì gateway trong container gọi `http://order:8084`.
2. Chạy `OrderApplication` trong IDE.
3. `./mvnw install -DskipTests` một lần, rồi `./mvnw -pl gateway spring-boot:run` và `./mvnw -pl web spring-boot:run`, mỗi lệnh một terminal.

App chạy ngoài Compose mặc định tìm các bên khác ở `localhost`, nên không cần đặt biến môi trường. Nếu bạn đã đổi mật khẩu trong `.env` thì phải `export` chúng, vì Maven không đọc `.env`.

## Viết test

| Cần kiểm tra | Cách làm | Mẫu |
|---|---|---|
| API và phân quyền | `@SpringBootTest`, `MockMvcTester`, token giả từ `TestUsers` | `OrderApiTests` |
| Service gọi sang service khác | WireMock | `CheckoutTests`, `CatalogStubs` |
| Nhận và gửi message | Kafka thật, gửi message rồi chờ bằng Awaitility | `ShippingTests` |
| Job định kỳ | Đặt chu kỳ thành `1h`, rồi gọi thẳng method của job | `ShippingTests` |
| Tranh chấp | Nhiều luồng chờ chung một `CountDownLatch` | `ConcurrentReserveTests` |
| Trang web | `@MockApiServer`, API bị thay bằng `MockRestServiceServer` | `CartPageTests` |

Dùng id ngẫu nhiên cho mỗi test: topic Kafka giữ lại message của các test trước. Chờ một điều kiện thay vì `sleep`. Muốn chứng minh một message **bị bỏ qua**, gửi thêm một message đánh dấu phía sau rồi chờ nó được xử lý (xem `otherOrderEvents_areIgnored`).

## Checklist theo việc

### Thêm endpoint

1. Viết controller và DTO là `record`, đầu vào có `@Valid`.
2. Khai báo path trong `SecurityConfig` của service. Quên bước này thì nhận `403`, vì rule cuối là `denyAll()`.
3. Kiểm tra quyền sở hữu trong service bằng `CurrentUser.id()`. Đơn của người khác trả `404` thay vì `403`, để không dò được id.
4. Báo lỗi bằng `NotFoundException`, `ConflictException` hay `UnprocessableException` của `common`; chúng tự thành ProblemDetail.
5. Kiểm tra route trong `gateway/…/Routes.java`. Đường dẫn `/api/**` không khớp route nào thì gateway trả `404`, nên path mới phải được thêm vào route của service.
6. Cập nhật bảng API trong README, và file trong `http/` nếu hợp.

Endpoint cho service khác gọi thì đặt dưới `/internal/**`, yêu cầu vai trò `service`, và **không** thêm route ở gateway.

### Thêm hoặc sửa một message

1. Bên gửi: tạo `record` và gọi `Outbox.append(topic, key, type, payload)` trong transaction đang đổi dữ liệu. Key là id đơn, để các message của một đơn giữ thứ tự.
2. Bên nhận: tự khai báo `record` chỉ gồm field cần đọc. Kiểm tra field bắt buộc, thiếu thì ném `InvalidMessageException` để message vào dead-letter topic ngay.
3. Xử lý trong `IdempotentConsumer.process`. Gặp loại message không biết thì bỏ qua.
4. Viết test cho message trùng, message hỏng và message đến sai thứ tự.
5. Topic mới: thêm hằng vào `Topics`, khai báo ở `MessagingConfig` của cả bên gửi (`published`) và bên nhận (`consumed`). Kafka không tự tạo topic.

Message đã có thì chỉ **thêm** field, và bên nhận phải chịu được khi field đó vắng mặt: `order-events` được giữ vĩnh viễn và K6 đọc lại từ đầu.

**Thêm field vào `OrderSnapshot`** (payload của `order-events`) và muốn xem nó qua API: Order Query chỉ có nó khi bạn (1) thêm field vào `OrderEvent` của `order-query-service`, vắng mặt thì để `null`; (2) thêm cột bằng migration mới của `order-query-service` và ghi cột đó trong `OrderProjection`; (3) đọc nó ở `OrderViews` và DTO. Read model chỉ có giá trị đó sau khi đã thêm cột **và** dựng lại (`bash scripts/rebuild-order-query.sh`): không dựng lại thì đơn đã có chỉ nhận giá trị khi có event mới của đơn đó. Event gửi trước khi Order thêm field thì không bao giờ mang nó, nên cột phải cho phép `NULL`. Order Query không bao giờ gọi Order để lấy phần còn thiếu.

**Thêm cột vào `search_text`, hay đổi cách bỏ dấu** (biểu thức `lower(unaccent(normalize(…)))` ở `OrderProjection` và ở `OrderViews`, hai chỗ phải giống hệt nhau): các đơn đã có giữ giá trị cũ, nên **phải dựng lại read model** (`bash scripts/rebuild-order-query.sh`), nếu không tìm kiếm cho kết quả khác nhau giữa đơn cũ và đơn mới. Đổi dạng index hay truy vấn tìm kiếm thì đo lại bằng `bash scripts/measure-order-search.sh` (ADR-009 ghi cách đọc kết quả); đo trên máy khác thì số khác.

Lỗi trong listener được xử lý theo loại: `InvalidMessageException` vào `<topic>-dlt` ngay; lỗi hạ tầng tạm thời (database chết, `TransientFailureException`) thử lại không giới hạn; lỗi khác thử lại 3 lần rồi vào `<topic>-dlt`.

### Đổi schema

Thêm file `V<n+1>__mo_ta.sql` trong `src/main/resources/db/migration/` của service, với tên mô tả bằng tiếng Anh như các file hiện có. Không sửa migration đã commit, kể cả comment: Flyway kiểm tra checksum và app sẽ không khởi động. Hibernate chạy ở chế độ `validate`, nên entity phải khớp schema.

### Thêm job có việc chờ trong database

Việc được ghi vào một dòng để một job làm sau (như `payment_attempts`, `shipments`) thì mất ngữ cảnh trace, trừ khi lưu nó:

1. Thêm cột `trace_context VARCHAR(512)` bằng migration mới.
2. Lúc ghi dòng, lưu `traces.current()` (đang trong request hay listener) vào cột đó, cùng transaction.
3. Trong job, bọc việc bằng `traces.continueIn(row.getTraceContext(), "<tên span>", () -> …)`. Xem `AttemptRunner` (payment) và `ShipmentJob` (shipping).
4. Ngữ cảnh `NULL` hay hỏng thì việc vẫn phải chạy; viết test cho dòng không có ngữ cảnh.

Message đi qua `Outbox.append` thì đã tự mang trace; với đơn, dùng `traces.continuing(order.getTraceContext())` để lệnh nằm trong trace của hành trình (xem `SagaCommands`).

### Gọi sang service khác

Trước hết hỏi có cần câu trả lời ngay không; nếu không, dùng message. Nếu có:

1. Khai báo client và DTO trong service gọi, theo mẫu `order-service/…/order/remote/`.
2. Đặt base URL và timeout trong `application.yml`.
3. Với order-service, bọc lời gọi trong `ResilientCalls` và khai báo **cả ba** khối `circuitbreaker`, `bulkhead`, `retry` cho tên đích. Thiếu khối nào thì app vẫn chạy nhưng lặng lẽ dùng mặc định.
4. Chỉ thử lại lời gọi idempotent.
5. Gọi ở ngoài transaction, để bên kia chậm không giữ kết nối database.

### Thêm biến môi trường cho một service

- [ ] Sửa **cả** `compose.yaml` **và** `deploy/helm/marketplace/values.yaml` (mục của app trong `apps`). `bash scripts/check-chart-env.sh` so tên biến của hai bên và job `chart` trong CI chạy nó; giá trị được phép khác nhau (như `OTLP_URL`), tên thì không. Biến chỉ Kubernetes cần (`POD_NAME`, `OTEL_RESOURCE_ATTRIBUTES`, `MANAGEMENT_ENDPOINT_HEALTH_PROBES_ENABLED`) nằm trong `CHART_ONLY` của script.
- [ ] Mật khẩu hay khoá dev: giá trị mặc định giống `${X:-default}` của Compose, đặt trong values và ghi đè được; không thêm Secret nào khác.
- [ ] Thêm cổng mở ra máy host: sửa cả `compose.yaml`, `values.yaml` và mảng `PORTS` trong `scripts/k3d-up.sh` (nó kiểm tra cổng bận và tạo cổng cho cluster).

### Thêm service mới

`shipping-service` là mẫu nhỏ nhất. Những chỗ phải sửa ngoài thư mục của service:

- [ ] `pom.xml` gốc: thêm vào `<modules>`
- [ ] `Dockerfile`: dòng `COPY <service>/pom.xml`, cổng ở `EXPOSE`, danh sách `MODULE` ở comment đầu. Thiếu dòng `COPY` thì **mọi** image đều build hỏng
- [ ] `compose.yaml`: service, `mem_limit`, biến môi trường, mật khẩu database ở service `postgres`; `<<: *telemetry` trong `environment` để nhận `TELEMETRY_ENABLED`, `TRACING_SAMPLING`, `OTLP_URL` từ neo `x-telemetry`
- [ ] `application.yml`: chép khối `management` (tracing, OTLP, tắt observation của `tasks.scheduled.execution` và `spring.security`) và khối `logging.level` của exporter từ `shipping-service`; `spring.kafka.listener.observation-enabled: true` nếu nghe Kafka. Thiếu thì service vắng mặt trong trace và dashboard
- [ ] `pom.xml` của service: `spring-boot-starter-opentelemetry` đến qua `common`; service không dùng `common` (như `gateway`, `web`, `wallet-provider`) phải tự khai báo
- [ ] `postgres/init/01-databases.sh`: database và user, nếu cần
- [ ] `redis/users.acl`: user chỉ được dùng khoá có tiền tố của service, nếu cần
- [ ] `keycloak/marketplace-realm.json`: client riêng, nếu service gọi `/internal/**`
- [ ] `gateway/…/Routes.java`: route và tài liệu API, nếu có API công khai
- [ ] `scripts/smoke.sh`: chờ service khoẻ. `scripts/k6-duplicate-replay.sh`: thêm consumer group, nếu nghe Kafka
- [ ] `deploy/helm/marketplace/values.yaml`: mục của service trong `apps` (biến môi trường, `mem_limit` thành `requests` và `limits` bộ nhớ, cổng). Danh sách app trong `apps` phải khớp `compose.yaml`; thêm cổng mở ra máy host thì sửa cả mảng `PORTS` trong `scripts/k3d-up.sh`
- [ ] `scripts/k3d-up.sh`: thêm service vào map `modules` (tag → thư mục module) để ảnh được build và import vào k3d
- [ ] README: bảng cổng, sơ đồ, ghi chú nâng cấp

Class chính quét cả `com.marketplace.common` (xem `ShippingApplication`). Bảng `outbox` và `processed_messages` chép từ migration của `shipping-service`.

Database, user Redis và client Keycloak mới không xuất hiện trên stack đang chạy. Database mới thì tạo bằng tay trên volume cũ, như ghi chú nâng cấp lên 7a trong README (`CREATE USER`, `CREATE DATABASE`), không mất dữ liệu. User Redis và client Keycloak thì cần `docker compose down -v` (hoặc tạo lại container `keycloak`); `down -v` **xoá toàn bộ dữ liệu cục bộ**.

### Thêm một endpoint vào benchmark

Benchmark (mục "Benchmark" của [README](../../README.md#benchmark)) gồm kịch bản k6 `scripts/k6/s1-mixed-journey.js` và `s2-flash-sale.js`, `scripts/bench/benchctl.py` (chấm bậc, lấy số, sinh report) và dashboard `observability/dashboards-k8s/benchmark.json`.

- [ ] Gọi endpoint qua hàm `call(...)` của kịch bản, để request mang tag `action` (S1: `browse`, `cart`, `buy`, và `buy_poll` cho việc hỏi trạng thái đơn) và `name` (tên ngắn, cố định, không chứa id: `url` không nằm trong `--system-tags` để số series không tăng theo id). S1 tự gắn thêm `step`; S2 gắn `wave`.
- [ ] Gửi kèm token của VU, kể cả request chỉ để xem: thiếu token thì gateway tính rate limit theo IP và mọi VU chung một IP, nên nhận `429`.
- [ ] Status trả về mà vẫn đúng (như `404` khi hỏi đơn vừa đặt) thì khai báo bằng `responseCallback: http.expectedStatuses(...)` cho riêng request đó; nếu không, k6 tính nó vào "lỗi HTTP chung" (`expected_response="false"`) và bậc bị chấm vỡ ở ngưỡng 1%.
- [ ] Thêm `action` mới thì thêm vào `ACTIONS` của `s1-mixed-journey.js` (để k6 tách p95 theo bậc của nó trong `summary.json`) **và** `ACTIONS` của `benchctl.py` (để report đọc nó). Hiện `buy_poll` chỉ có trong `benchctl.py`: report có RPS của nó nhưng không có p95 (p95 chỉ tính ba action đầu).
- [ ] Muốn report hay dashboard có một số mới (một SLO, một metric của service): thêm hằng PromQL và chỗ dùng trong `benchctl.py` (cùng unittest ở `scripts/bench/tests/`), và panel trong `benchmark.json`. Chạy `python3 -m unittest discover -s scripts/bench/tests -v`, rồi `RUN_ID=<run_id> CHECK_AT=<epoch giữa một bậc> STACK=k3d bash scripts/check-dashboards.sh` trên một lần chạy thật.

## Quy ước

- Code, comment và commit viết bằng tiếng Anh; tài liệu và giao diện web viết bằng tiếng Việt.
- Commit theo Conventional Commits, ví dụ `fix(order): …`.
- Quyết định kiến trúc mới thì viết một ADR trong `docs/adr/`. Kết quả đo ghi vào `docs/journal/` kèm cấu hình máy, vì số đo ở hai máy khác nhau không so được.
- CI bỏ qua thay đổi chỉ nằm ở tài liệu và script đo tải.

Chạy một plan tự động trên GitHub Actions: xem [README](../../README.md#chạy-plan-trên-github-actions).
