# Giai đoạn 7 — CQRS và read model

Thiết kế: [giai đoạn 7](../superpowers/specs/2026-12-21-giai-doan-7-cqrs-read-model-design.md). Plan 7a: [docs/superpowers/plans/2026-12-21-giai-doan-7a-tach-phan-doc.md](../superpowers/plans/2026-12-21-giai-doan-7a-tach-phan-doc.md).

## 7a — Tách phần đọc đơn

### Đã xây

- **`order-query-service`** (cổng 8090, database `order_query`, consumer group `order-query-service`, `mem_limit` 384m). Nghe `order-events` và dựng ba bảng: `orders` (mọi field API cần, cộng `paid_at` và `search_text` cho 7b), `order_lines`, `order_timeline`. Mỗi message chạy trong `IdempotentConsumer.process`; đơn chỉ bị ghi đè khi `version` mới lớn hơn, dòng thời gian thêm cả event tới muộn. Event thiếu field bắt buộc vào `order-events-dlt`. Truy cập dữ liệu bằng `JdbcClient`. Service không gọi ai, không gửi message, không có bảng `outbox`.
- **Ba đường dẫn đọc cũ** (`GET /api/orders`, `GET /api/orders/{id}`, `GET /api/seller/shops/{shopId}/orders`) chuyển sang Order Query, giữ nguyên hình dạng phản hồi và phân quyền.
- **Gateway** chia theo method: route `order` chỉ còn `POST`, route `order-query` chỉ nhận `GET`, timeout 2 s, breaker riêng tính mọi `5xx`, `503` khi không phản hồi. Phần đọc hỏng không chặn lệnh.
- **Order** bỏ ba endpoint `GET`, rule bảo mật và truy vấn của chúng; `V8__drop_read_indexes.sql` bỏ hai index không còn ai dùng. `GET` thẳng vào order-service giờ trả `403` (rule cuối `denyAll()`).
- **Web, đọc ngay sau khi ghi**: link sau "Mua ngay" và trang kết quả checkout mang `placed`; có `placed` mà API trả `404` thì trang hiện "Đang ghi nhận đơn…" và tự tải lại mỗi giây, tối đa 10 lần, rồi mới `404`. Phần tự cập nhật trạng thái gặp `404` thì giữ nguyên nội dung (`204`) và hỏi lại lượt sau.
- **Script**: `wait_order_routed` dò bằng một `POST` huỷ đơn không tồn tại; thêm `wait_order_query_routed`; các chỗ đọc đơn ngay sau một `POST` chuyển sang chờ trạng thái; K6 thêm group `order-query-service` và chụp ba bảng read model; `demo-outage-recovery.sh` kiểm tra Order chết vẫn xem được đơn; `smoke.sh` kiểm tra danh sách của người mua và người bán; `scripts/rebuild-order-query.sh` mới.

### Quyết định trong lúc làm

- **Nâng cấp không cần `down -v`** (đính chính mục 4 của thiết kế). Tạo database `order_query` bằng tay trên volume cũ là đủ, vì `order-events` giữ vĩnh viễn nên read model tự dựng lại lịch sử. Thử ở Task 6 trên runner: xoá database `order_query`, đưa offset về đầu, chạy lệnh trong README, 13 đơn của database `orders` đều có lại trong read model, `GET /api/orders` của `buyer1` liệt kê lại đúng 8 đơn cũ.
- **Script dựng lại chỉ so đơn có thể so.** Một đơn chỉ được so khi `version` của nó ở database `orders` không đổi giữa hai lần chụp **và** read model đã có đúng `version` đó trước khi dựng lại. Thiếu điều kiện thứ hai, đơn còn nằm trong outbox lúc chụp sẽ gây báo sai. Hệ quả: read model trống trước khi chạy thì không có gì để so, script in `REBUILD FAILED: no order to compare` dù lần phát lại đã dựng xong; chạy thêm một lần.
- **Thử ngược script dựng lại** (Task 6): tạm bỏ `processed_messages` khỏi `TRUNCATE`, mọi message phát lại bị bỏ qua vì trùng, read model trống và script in `REBUILD FAILED` kèm phần khác nhau. Nên phép so có bắt được lỗi.

### Số liệu

#### K1–K4 và tiêu chí 7a (đo trên runner)

Mọi số liệu trong mục này **đo trên runner GitHub Actions**: `nproc` = 4, RAM 15 GiB (`free -g`: total 15, swap 2), toàn bộ stack và k6 chạy trên cùng máy, ngày 2026-12-21, giờ UTC. Stack `mp7a` dựng lại từ volume trống (`docker compose -p mp7a down -v`, `up -d --build`), `seed-demo.sh`, rồi chạy lần lượt, không telemetry (`TELEMETRY_ENABLED` mặc định `false`). Load trung bình 1 phút ghi ngay trước mỗi script; máy còn nóng vì vừa build và khởi động stack. Cần đo lại trên máy local.

| Kịch bản | Bắt đầu–kết thúc | Load 1 phút lúc bắt đầu | Kết quả |
|---|---|---|---|
| K1 | 12:10:18–12:11:09 | 11,43 | `K1 OK` (`declined: balance 0.00, order 10.00`; `expired: RESERVED to CANCELLED in 30 s, stock back to 5`) |
| K2 (`redis`) | 12:11:09–12:15:30 | 5,59 | Độ đúng đạt, ngưỡng độ trễ trượt: `K2 FAILED: k6 exited with 99 (a threshold or a check failed); the counts above are right` |
| K3 | 12:15:30–12:15:57 | 3,01 | `K3 OK: rounds=300 checkouts_created=300 checkouts_replayed=1200 checkouts_empty_cart=0 checkout p50=77.4 ms p95=560.6 ms p99=776.8 ms` |
| K4 | 12:15:57–12:17:28 | 7,88 | `K4 OK` ((a) `recovered 10 s after payment started`; (b) `tries before the wallet came back: 3`, `recovered 3 s after the wallet came back`) |
| `smoke.sh` | 12:17:52–12:18:18 | 3,77 | `SMOKE OK` |
| `rebuild-order-query.sh` | 12:18:18–12:18:39 | 2,77 | `REBUILD OK: 706 messages in 12s (58/s), 328 orders compared, 0 changed meanwhile` |
| `k6-duplicate-replay.sh` | 12:18:52–12:21:27 | 2,87 | `K6 OK` (`Snapshots are identical`; `Replay finished 152s into the script, 78s after the start`) |

**K2** chi tiết (`scripts/k6/results/k2-flash-sale-redis-phase-7a.json`):

```
Orders of the sale: 16; PAID 10; cancelled OUT_OF_STOCK 0, PAYMENT_EXPIRED 6
Stock: available+reserved 90, sold 10, remaining 0, counter before the end 0
✓ 'count==0' count=0            (buy_now_429)
✗ 'p(95)<50' p(95)=5.26s        (buy_now_loser)
✗ 'p(95)<100' p(95)=842.82ms    (buy_now_winner)
checks_succeeded...: 100.00% 20 out of 20   (✓ order RESERVED within 10 s, ✓ pay accepted)
```

Đúng 10 đơn `PAID`, không bán vượt, kho khớp, không ai nhận `429`, không `5xx` ở "Mua ngay". Chỉ trượt hai ngưỡng độ trễ, như mọi lần chạy `redis` từ giai đoạn 5. So với lần K2 của giai đoạn 6 trên runner (telemetry bật): kiểm tra `pay accepted` giờ đạt 10/10 (giai đoạn 6: 10/14, 4 lần `503` khi breaker `gateway / order` mở); người thắng p95 843 ms (giai đoạn 6: 1,64 s); người thua p95 5,26 s (giai đoạn 6: 4,09 s).

Người thua chậm hơn nên đã xem có phải do 7a không. K2 giờ hỏi trạng thái đơn ở Order Query (check `order RESERVED within 10 s`, đạt 10/10), nhưng `buy_now_loser` đo `POST /api/flash-sales/*/orders`: request này vẫn đi route `order` như trước (route chỉ đổi từ "mọi method" sang "`POST`"), Order gọi Inventory giành suất và bị từ chối; Order Query không nằm trên đường đó. Hai lần đo cũng không cùng điều kiện (giai đoạn 6 bật telemetry, lần này không; load lúc bắt đầu 5,59 trên máy 4 lõi). Kết luận: không có dấu hiệu 7a làm chậm "Mua ngay"; độ trễ của người thua trên runner dao động lớn giữa các lần, một lần mỗi bên không đủ để so.

**Tiêu chí 1: Order chết vẫn xem được đơn** (12:21:43–12:21:55, ngay sau K6). `docker compose stop order`, rồi qua gateway:

```
order exited
buyer19 list: HTTP 200 totalElements=3
buyer19 detail d49ffe4b-…: HTTP 200 status=PAID
seller1 seller list (shop "Cheap shop" của đơn trên): HTTP 200 totalElements=4
seller2 seller list (cùng shop):                       HTTP 200 totalElements=0
POST cancel while order stopped: HTTP 503
```

Sau khi bật lại Order, `GET` thẳng vào `localhost:8084/api/orders/{id}` trả `403`; mã nguồn order-service không còn `@GetMapping` nào.

**Order Query chết thì checkout vẫn chạy** (12:22, cùng stack). `docker compose stop order-query`: `GET /api/orders` trả `503` (`"Orders cannot be shown right now, try again later"`, `/fallback/order-query`); `PUT /api/cart/items/…` `200`; `POST /api/checkout` `200`, đơn `PENDING`. Đơn đi tiếp trong database `orders` (tới `CANCELLED(OUT_OF_STOCK)` vì sản phẩm đã hết hàng sau K1–K4, không liên quan tới Order Query). Bật lại `order-query` thì `GET /api/orders/{id}` trả `200` với `CANCELLED`. Thanh toán khi Order Query chết **chưa thử** được trong lần này (đơn đã bị huỷ); đường thanh toán không đi qua Order Query (route `POST` tới `order`).

**Tốc độ dựng lại**: `58/s` ở trên tính từ lúc `docker compose start order-query`, nên gồm cả thời gian JVM khởi động (Task 6, với 22 message: `22 messages in 11s (2/s)`, tức gần như toàn bộ là thời gian khởi động). Đây không phải throughput của việc phát lại; phép đo dựng lại đúng nghĩa để 7b.

#### Checkout baseline trước và sau 7a

**Điều kiện** (đo trên runner GitHub Actions, `nproc` 4, RAM 15 GiB, swap 2 GiB; `free -g` trước mỗi lần: total 15, used 5–6, available 9–10; ngày 2026-12-21, cùng một job, lần lượt chứ không xen kẽ): "trước" là `f9a0009` (mốc xuất phát của giai đoạn 7) dựng từ một git worktree với project Compose `mp7before`; "sau" là `8a46637` (nhánh `phase-7a`, đủ 6 task) với project `mp7after`. Mỗi bên: volume trống, `up -d --build`, `seed-demo.sh`, một lần làm nóng bỏ đi, rồi ba lần `scripts/k6/run-baseline.sh` (20 người mua, 30 s tăng, 120 s giữ, 30 s giảm; script k6 giống hệt ở hai bên), mỗi lần chờ load trung bình 1 phút xuống dưới 3 (tối đa 2 phút) trước khi chạy; xong thì `down -v`. Không telemetry, không profile nào. Ở cả hai bên lần `seed-demo.sh` đầu trượt vì Inventory chưa sẵn sàng (`503` ở sản phẩm đầu tiên), chạy lại thì `SEED OK`; baseline tự tạo shop và sản phẩm riêng nên không phụ thuộc dữ liệu demo. Trong lúc chạy load 1 phút lên 5–13 (máy 4 lõi bão hoà).

| Lần (đo trên runner, 4 lõi, 15 GiB) | Load 1 phút lúc bắt đầu | p50 (ms) | p95 (ms) | p99 (ms) | max (ms) | checkout/s (120 s giữ) | lỗi HTTP | giỏ trượt 5 s |
|---|---|---|---|---|---|---|---|---|
| trước, làm nóng (không tính) | 3,22 | 28,7 | 108,0 | 156,2 | 954,0 | 77,4 | 0 | 0 |
| trước 1 | 2,77 | 14,7 | 37,5 | 50,8 | 125,8 | 95,1 | 0 | 0 |
| trước 2 | 2,88 | 12,7 | 33,3 | 45,0 | 752,8 | 94,8 | 0 | 0 |
| trước 3 | 2,94 | 12,8 | 31,8 | 42,3 | 101,8 | 95,4 | 0 | 0 |
| sau, làm nóng (không tính) | 2,81 | 31,9 | 122,6 | 168,8 | 900,6 | 72,5 | 0 | 0 |
| sau 1 | 2,89 | 14,9 | 36,4 | 48,2 | 76,6 | 95,1 | 0 | 0 |
| sau 2 | 2,99 | 13,5 | 33,7 | 45,9 | 736,9 | 94,4 | 0 | 0 |
| sau 3 | 2,96 | 14,0 | 36,9 | 50,9 | 108,8 | 94,6 | 0 | 0 |
| **trung vị trước** | | **12,8** | **33,3** | **45,0** | | **95,1** | | |
| **trung vị sau** | | **14,0** | **36,4** | **48,2** | | **94,6** | | |
| chênh lệch | | +9% | +9% | +7% | | −1% | | |

- **Không chậm đi rõ rệt** theo mục tiêu ở mục 9 của thiết kế. p95 trung vị tăng 3,1 ms (+9%), nhưng khoảng p95 giữa ba lần của cùng một bên đã là 31,8–37,5 ms ("trước") và 33,7–36,9 ms ("sau"); hai khoảng chồng lên nhau. Throughput gần như không đổi (95,1 và 94,6 checkout/s). Mọi lần đều 0 lỗi HTTP, mọi đơn `PENDING`, mọi giỏ rỗng trong 5 s.
- Đường checkout không đổi trong 7a, trừ việc gateway chọn route theo method; stack "sau" có thêm một JVM (`order-query`, 384m) nghe `order-events` trên cùng máy 4 lõi. Chưa tách được phần +9% (nếu có thật) là do JVM thêm, do thứ tự đo ("sau" chạy sau "trước", không xen kẽ), hay chỉ là dao động. Ba lần mỗi bên là ít.
- Không so với số của giai đoạn 6 (51,6 checkout/s trung vị khi telemetry tắt): lần đó `lgtm` chạy ở cả hai phía và lấy CPU.
- Max khoảng 750 ms xuất hiện ở lần 2 của cả hai bên; chưa tìm nguyên nhân.
- **Số đo từ runner, cần đo lại trên máy local.**

File kết quả: `scripts/k6/results/checkout-baseline-phase-7a-before.json` (lần "trước 2", p95 ở giữa) và `checkout-baseline-phase-7a-after.json` (lần "sau 1"). Các lần còn lại không lưu vào repo.

### Giới hạn đã biết

- **Đọc gián đoạn khi dựng lại.** `rebuild-order-query.sh` dừng `order-query` và xoá read model, nên trong lúc chạy xem đơn trả lỗi (`503` khi breaker mở), rồi thiếu đơn cho tới khi phát lại xong. Checkout và thanh toán vẫn chạy. Không dựng hai bản song song (phi mục tiêu của thiết kế).
- **Đơn vừa đặt chưa có trong danh sách** trong chốc lát. Trang chi tiết có trang chờ khi mang `placed`; danh sách đơn thì không, người mua tải lại là thấy. Độ trễ đọc chưa được đo (7b).
- **Nút "Thanh toán" có thể hiện lại trong chốc lát** sau khi bấm, vì lượt hỏi kế tiếp có thể còn đọc `RESERVED` từ read model. Bấm lần nữa vẫn an toàn: Order chỉ mở một lần thanh toán (`payTwice_startsOneAttempt`) và trả `202` hay `409` theo trạng thái của chính nó; lượt hỏi sau tự đúng lại.
- **Kafka chết thì đơn mới chưa xem được** dù checkout vẫn `200`: trang chờ dừng sau 10 lần và báo không tìm thấy (`placedOrder_stillMissingAfterTenTries_shows404`). Đơn hiện ra khi Kafka chạy lại.
- **`order-events-dlt` dùng chung** cho mọi bên nghe `order-events`; một message hỏng có thể nằm đó vì một consumer bất kỳ, phải đọc header.
- **`HEAD` và `OPTIONS`** trên đường dẫn đơn giờ trả `404` ở gateway, vì route `order` chỉ nhận `POST` và route `order-query` chỉ nhận `GET` (ghi nhận ở review Task 3, chưa thử trên stack; web và script không dùng hai method này).

### Cần người kiểm tra

- **Tiêu chí 4: "Mua ngay" trên web không bao giờ dừng ở trang 404 khi hệ thống khoẻ — chưa kiểm tra.** Cần người bấm trên trình duyệt: trang chờ "Đang ghi nhận đơn…" tự tải lại (header `Refresh`) và hiện đơn; nhãn trạng thái tự cập nhật vẫn hỏi lại mỗi 3 s khi nhận `204`. Test web (`OrderPageTests`, `FlashSalePageTests`, `CartPageTests`) đã phủ phía server, không thay được việc xem bằng mắt.

## 7b — Dòng thời gian, tổng quan, tìm kiếm

Kế hoạch: [docs/superpowers/plans/2026-12-21-giai-doan-7b-tong-quan-tim-kiem.md](../superpowers/plans/2026-12-21-giai-doan-7b-tong-quan-tim-kiem.md). Quyết định kho lưu: [ADR-009](../adr/0009-postgresql-for-the-order-read-model.md).

### Đã xây

- **Dòng thời gian** trong `GET /api/orders/{id}` (field `timeline[{type, status, cancelReason, paymentFailure, trackingCode, at}]`), hiện ở trang đơn của người mua; khi trạng thái đổi, phần tự cập nhật thêm dòng mới vào danh sách.
- **Tìm kiếm đơn của shop**: `GET /api/seller/shops/{shopId}/orders` nhận thêm `q` (tối đa 100 ký tự, bỏ dấu, mọi từ phải khớp tên sản phẩm), `from`, `to` (ngày đặt, tính cả hai đầu, giờ `Asia/Ho_Chi_Minh`), `minTotal`, `maxTotal`, kết hợp được với `status`; tham số sai trả `400`. Trang đơn của người bán có form lọc và giữ bộ lọc khi sang trang.
- **Tổng quan shop**: `GET /api/seller/shops/{shopId}/orders/summary?from=&to=` (số đơn theo trạng thái hiện tại, doanh thu theo ngày trả tiền, năm sản phẩm bán chạy; mặc định 30 ngày, tối đa 366) và trang web `/seller/shops/{id}/overview`, link từ trang shop, đơn và sản phẩm.
- **Script đo**: `scripts/measure-read-lag.sh` và `scripts/measure-order-search.sh` (database và container riêng, tự dọn); `rebuild-order-query.sh` nhận `REPLAY_TIMEOUT` và in dòng `Replay alone`; `smoke.sh` kiểm tra dòng thời gian, tìm kiếm không dấu và tổng quan.
- **Dashboard** "Đơn hàng và Saga": panel "Read model: message chưa đọc".
- **`ORDER_QUERY_CONSUMERS`** (số luồng consumer của Order Query, tối đa 3 vì `order-events` có 3 partition), mặc định đổi từ 1 sang **3** theo số đo bên dưới.

### Đính chính cho 7a

- "Độ trễ đọc chưa được đo" (giới hạn của 7a) nay đã đo: p95 226 và 230 ms trong hai lần (bảng dưới).
- Tốc độ dựng lại `58/s` của 7a gồm thời gian JVM khởi động; throughput đúng nghĩa là dòng `Replay alone` của 7b.

### Quyết định trong lúc làm

- **Chỉ PostgreSQL, không giữ index nào thêm** ([ADR-009](../adr/0009-postgresql-for-the-order-read-model.md)): trigram không bao giờ được chọn (`idx_scan` 0), index theo ngày trả tiền chỉ giúp tổng quan 30 ngày vốn đã đạt.
- **Số consumer mặc định 3.** Quy tắc đặt trước: đổi nếu nhanh hơn ít nhất 1,5 lần. Trung bình hai lần mỗi bên cho 1,60 lần, nên đổi. Số đo ồn (xem dưới).
- **Doanh thu theo ngày trả tiền** (`paid_at`), không theo ngày đặt. Danh sách đơn lọc theo ngày đặt, nên hai con số có thể lệch (xem [troubleshooting](../guides/troubleshooting.md)).
- **Search bỏ dấu ở database**: từ trong `q` được bỏ dấu bằng đúng biểu thức đã ghi `search_text`, để hai bên không lệch nhau; ký tự `%`, `_`, `\` trong `q` là chữ thường.

### Số liệu

Mọi số liệu trong mục này: **đo trên runner GitHub Actions, 4 CPU, 15 GB RAM, chạy lần lượt (không xen kẽ)**, ngày 2026-12-21. Trên runner, load 1 phút lúc bắt đầu mỗi bên của baseline là 14 đến 18 (JVM vừa khởi động). Không có số nào đo trên máy local; **cần đo lại trên máy local**. Nợ số đo của giai đoạn 6 và 7a **chưa trả** vì lý do đó.

#### Năm phép đo của mục 9 trong spec

| Đo | Mục tiêu | Kết quả | Đạt hay trượt |
|---|---|---|---|
| Độ trễ đọc (50 checkout lúc không tải, tài khoản `buyer2`, `measure-read-lag.sh`) | p95 < 1 s | Lần Task 6: p50 209 ms, p95 226 ms, max 227 ms. Lần cuối (code cuối): `READ LAG: n=50 p50=211ms p95=230ms max=275ms`. Một lần `GET` thành công mất trung vị 10 đến 11 ms (đó là độ phân giải). Chạy thử 5 lần: p50 171, p95 320 ms | **Đạt** |
| Dựng lại (`rebuild-order-query.sh`, `order` đã dừng, topic `order-events` 84.962 message, 3 partition, 42.482 đơn) | chỉ ghi nhận | Dòng `Replay alone`: 1 consumer 102,89 s (825/s) và 101,67 s (835/s); 3 consumer 53,96 s (1574/s) và 73,73 s (1152/s). Trung bình 102,3 s với 1 và 63,8 s với 3: nhanh hơn 1,60 lần (từng cặp: 1,88 và 1,40). `REBUILD OK` toàn bộ: 116 s và 115 s (1 consumer), 69 s và 92 s (3 consumer), 42.481 đơn được so, 0 đổi trong lúc chạy | Ghi nhận; mặc định thành 3 |
| Tìm kiếm (1.000.000 đơn, shop lớn 100.000 đơn, 100 lượt sau 5 lượt làm nóng) | p95 < 200 ms ở shop lớn | Bộ V1: p95 từ 94,4 đến 161,3 ms (Task 6) và từ 68,5 đến 181,3 ms (lần cuối), chưa kể dòng không lọc; dòng cao nhất là "hai từ". Chi tiết trong [ADR-009](../adr/0009-postgresql-for-the-order-read-model.md) | **Đạt**, lề hẹp ở lần cuối (181,3 ms) |
| Tổng quan 30 ngày (cùng dữ liệu, shop lớn) | p95 < 500 ms | 189,8 ms (Task 6), 221,2 ms (lần cuối) | **Đạt** |
| Tổng quan 366 ngày (cùng dữ liệu, shop lớn) | p95 < 500 ms | 1057,7 ms (Task 6), 1079,0 ms (lần cuối); p50 khoảng 735 đến 746 ms | **TRƯỢT** (hơn gấp đôi mục tiêu) |
| Checkout baseline trước và sau giai đoạn 7 | không chậm đi rõ rệt | Xem bảng dưới: p95 trung vị 53,3 ms trước, 62,1 ms sau (khoảng +16%), p50 18,1 sang 21,6 ms | **Không đạt rõ ràng**: chậm hơn, nguyên nhân chưa chẩn đoán |

Mục tiêu của spec là đề xuất; trượt được ghi lại, không sửa số. Shop nhỏ (1.000 đơn): mọi dòng p95 dưới 20 ms (V1: 5,6 đến 17,6 ms).

#### Tìm kiếm và tổng quan (`measure-order-search.sh`, 1.000.000 đơn)

Điều kiện: bảng `orders` cùng index 382 MB; database `order_query_bench` riêng; container tạm của service giới hạn 384 MB, listener tắt; ba bộ index lần lượt. Lần Task 6: load 1,60 2,28 2,88 khi xong; lần cuối: load 2,15 2,58 4,94, mất khoảng 10 phút. Bảng p95 từng dòng, `idx_scan` và lý do bỏ index ở ADR-009. Tóm tắt p95 ở shop lớn, bộ V1:

| Truy vấn | Task 6 (ms) | Lần cuối (ms) |
|---|---|---|
| không lọc | 29,8 | 40,6 |
| từ hiếm ("hiem7731", 10 đơn) | 157,8 | 152,6 |
| từ phổ biến ("ao", 48.780 đơn) | 94,4 | 68,5 |
| không khớp | 157,9 | 143,8 |
| hai từ | 161,3 | 181,3 |
| tổng quan 30 ngày | 189,8 | 221,2 |
| tổng quan 366 ngày | 1057,7 | 1079,0 |

Chưa phân tích bằng `EXPLAIN` vì sao tổng quan 366 ngày chậm; truy vấn gộp khoảng 80.000 đơn đã trả tiền và nối dòng hàng.

#### Checkout baseline trước và sau giai đoạn 7

Điều kiện: "trước" là `f9a0009` (worktree, project Compose `mp7before`), "sau" là nhánh `phase-7b` tại `afb5e24` (project `mp7after`); **không xen kẽ** (một bên chạy xong hết rồi mới tới bên kia, vì hai stack không cùng vừa RAM); `SHIPPING_DISPATCH_DELAY=2s`, `SHIPPING_DELIVERY_DELAY=2s`; mỗi bên volume trống, một lần làm nóng bỏ đi, rồi ba lần `run-baseline.sh` (20 người mua), lưu lần có p95 ở giữa. Lần `seed-demo.sh` đầu trượt `503` ở cả hai bên vì Inventory chưa sẵn sàng; bên "sau" bốn request đầu (setup trượt) bị bỏ và chạy lại sau 60 s chờ; bên "trước" không chạy lại seed, k6 tự tạo dữ liệu.

| Lần | Bên | p50 (ms) | p95 (ms) | p99 (ms) | Lỗi HTTP | Vòng/s |
|---|---|---|---|---|---|---|
| làm nóng | trước | 69,69 | 204,23 | 270,49 | 0% | 30,7 |
| 1 | trước | 20,64 | 58,14 | 79,07 | 0% | 69,3 |
| 2 | trước | 18,76 | 53,13 | 70,17 | 0% | 74,4 |
| 3 (lưu) | trước | 18,11 | 53,30 | 70,86 | 0,005% (3 request) | 71,1 |
| làm nóng | sau | 70,76 | 214,07 | 291,90 | 0% (7 trong 22.240 kiểm tra trượt) | 30,3 |
| 1 (lưu) | sau | 21,58 | 62,06 | 84,63 | 0% | 69,5 |
| 2 | sau | 20,85 | 58,80 | 79,20 | 0% | 71,6 |
| 3 | sau | 21,94 | 62,14 | 85,63 | 2,26% (113 kiểm tra trượt, một lần đứng 6,19 s, ngưỡng k6 trượt) | 62,4 |

Trung vị p95: 53,30 ms trước, 62,06 ms sau (khoảng +16%); p50 18,1 sang 21,6 ms (khoảng +19%). **Chưa giải thích được.** Có thể là nhiễu (các lần "sau" 58,8 đến 62,1 ms, "trước" 53,1 đến 58,1 ms, cộng một lần "sau" có đợt lỗi), có thể là chi phí của JVM Order Query nay làm thêm việc (dòng thời gian, `search_text`) trên máy 4 CPU; không điều tra, và vì hai bên chạy lần lượt nên không loại được nhiễu theo thời điểm. Đợt lỗi 2,26% của "sau" lần 3 cũng chưa chẩn đoán. Các file lưu: `scripts/k6/results/checkout-baseline-phase-7b-before.json` (lần 3) và `checkout-baseline-phase-7b-after.json` (lần 1). Các lần còn lại không lưu trong repo. Không so với baseline của 7a (53,3 và 62,1 ms ở đây, so với 33,3 và 36,4 ms ở 7a): lần này máy khác tải và đang khởi động (load 14 đến 18).

#### Kiểm tra cuối với code cuối cùng (stack `mp7b`, volume mới, đo trên runner)

`smoke.sh`: `SMOKE OK`. `rebuild-order-query.sh`: `REBUILD OK: 22 messages in 15s (1/s), 5 orders compared, 0 changed meanwhile` (`Replay alone: 22 messages in 0.1s (215/s), consumers=3`; 22 message là mẫu quá nhỏ, không phải throughput). `k6-duplicate-replay.sh`: `Snapshots are identical`, `K6 OK`. `demo-outage-recovery.sh`: `DEMO OK`. K1–K4 không chạy lại: 7b không đụng tới đường ghi. `./mvnw -B verify` (với mặc định consumer 3) trên cùng runner: `BUILD SUCCESS`, order-query-service 50 test, web 121 test, không test nào đỏ.

### Đính chính: đo lại trên máy local (2026-12-22)

Mục "Số liệu" ở trên và mục "Giới hạn đã biết" ở dưới viết khi chưa có số local. Ngày 2026-12-22, sau khi PR 7b đã merge (`main` tại `67c70a5`), bốn phép đo được chạy lại trên **máy local: i5-13400F, 16 CPU, 15,5 GB RAM, WSL2, swap 4 GB**. Kết quả chỉ xác nhận một phần số của runner:

| Đo | Runner (ở trên) | Máy local | Đạt hay trượt |
|---|---|---|---|
| Độ trễ đọc | p95 226 và 230 ms | p95 **86 ms** | **Đạt** |
| Dựng lại, 3 consumer so với 1 | nhanh hơn 1,60 lần | nhanh hơn **2,31 lần** | Ghi nhận; mặc định 3 giữ nguyên |
| Tìm kiếm, shop lớn | p95 68,5 đến 181,3 ms | p95 106,6 đến 270,1 ms | **TRƯỢT** ở 6 trong 12 dòng |
| Tổng quan 30 ngày | 134,7 đến 221,2 ms | 218,9 đến 293,1 ms | **Đạt** |
| Tổng quan 366 ngày | 994,8 đến 1081,2 ms | 1045,3 đến 1237,1 ms | **TRƯỢT**, như trên runner |
| Checkout trước và sau giai đoạn 7 | +16% p95, chưa giải thích | đợt xen kẽ: p95 gần gấp đôi; đợt kiểm tra: ngang nhau | **Chưa kết luận** |

Chưa đo lại trên máy local: K1–K4, các phép đo của giai đoạn 6 và 7a ngoài độ trễ đọc. Phần đó của nợ số đo vẫn còn.

#### Độ trễ đọc

`measure-read-lag.sh` trên stack của `main` (volume mới, sau các lượt baseline bên dưới, lúc không tải), tài khoản `buyer2`, 50 checkout: `READ LAG: n=50 p50=74ms p95=86ms max=149ms`. Một lần `GET` mất trung vị 6 ms (độ phân giải). Thấp hơn runner khoảng 2,7 lần ở p95.

#### Dựng lại

`rebuild-order-query.sh`, `order` đã dừng, topic `order-events` 55.130 message (27.565 đơn, do các lượt baseline sinh ra), xen kẽ 1, 3, 1, 3 consumer:

| Lần | Consumer | `Replay alone` | `REBUILD OK` toàn bộ | load 1/5/15 phút lúc bắt đầu |
|---|---|---|---|---|
| 1 | 1 | 111,60 s (493/s) | 122 s | 1,15 3,80 5,22 |
| 2 | 3 | 57,87 s (952/s) | 76 s | 1,62 3,01 4,70 |
| 3 | 1 | 199,42 s (276/s) | 218 s | 3,63 3,33 4,62 |
| 4 | 3 | 76,50 s (720/s) | 95 s | 2,52 3,12 4,23 |

Trung bình 155,5 s với 1 consumer và 67,2 s với 3: nhanh hơn 2,31 lần (từng cặp 1,93 và 2,61). Mỗi lần so 27.565 đơn, 0 đổi trong lúc chạy. Ồn như trên runner (lần 1 consumer thứ hai chậm gần gấp đôi lần đầu, lúc load cao hơn), nhưng cả hai cặp đều vượt ngưỡng 1,5 lần đã đặt.

#### Tìm kiếm và tổng quan

`measure-order-search.sh 1000000`, cùng dữ liệu sinh như runner (bảng 382 MB, sinh trong 85 s). Lúc đo, stack chỉ còn PostgreSQL, Kafka, Redis, Keycloak và container tạm của script; mọi service ứng dụng đã dừng. Script in `SEARCH MEASURED: 1000000 orders on 16 CPUs, 15899 MB RAM, load 1.57 1.61 2.30`. Một lần đo trước đó bị bỏ: `order` đang chạy và cho hết hạn khoảng 17.000 đơn `RESERVED` của baseline, Order Query ghi vào cùng PostgreSQL trong lúc đo.

p95 (ms) ở shop lớn (100.000 đơn); ba bộ index chạy lần lượt:

| Truy vấn | Mục tiêu | V1 | trigram | `paid` |
|---|---|---|---|---|
| không lọc | < 200 | 24,2 | 21,5 | 20,3 |
| từ hiếm | < 200 | 185,5 | **249,6** | **270,1** |
| từ phổ biến | < 200 | 106,6 | 171,7 | 135,2 |
| không khớp | < 200 | 154,7 | **257,7** | **242,3** |
| hai từ | < 200 | 149,2 | **266,6** | **214,8** |
| tổng quan 30 ngày | < 500 | 242,5 | 293,1 | 218,9 |
| tổng quan 366 ngày | < 500 | **1237,1** | **1058,5** | **1045,3** |
| `idx_scan` của index thêm | | | **0** | 375 |

Shop nhỏ (1.000 đơn): mọi dòng p95 dưới 19 ms.

Index trigram lại có `idx_scan` 0, nên với các dòng tìm theo chữ, ba cột là ba lần đo **cùng một kế hoạch truy vấn**. Chênh nhau giữa các cột (từ hiếm 185,5 đến 270,1 ms) là nhiễu giữa các lượt, không phải tác dụng của index. Vậy p95 tìm kiếm ở shop 100.000 đơn nằm quanh 150 đến 270 ms trên máy này: **trượt mục tiêu 200 ms** ở 6 trong 12 dòng (bốn dòng chữ ở ba lượt), dù máy có nhiều CPU hơn runner. Lượt V1 đạt cả bốn dòng, nhưng dòng cao nhất (từ hiếm, 185,5 ms) chỉ còn lề 14,5 ms. Chưa phân tích vì sao local chậm hơn runner ở truy vấn đơn luồng; chưa kiểm chứng giả thuyết là WSL2 hay cấu hình PostgreSQL. Quyết định bỏ hai index thêm không đổi: trigram vẫn không được dùng, `paid` vẫn chỉ được dùng cho tổng quan 30 ngày.

#### Checkout trước và sau giai đoạn 7

"Trước" là `f9a0009` (worktree, project Compose `mp7before`), "sau" là `main` tại `67c70a5` (project `mp7after`); `scripts/k6/checkout-baseline.js` giống hệt ở hai commit. Mỗi khối: volume mới, chờ mọi service khoẻ và load 1 phút dưới 3, một lượt làm nóng bỏ đi, rồi một lượt đo (20 người mua, 30 s tăng, 120 s đều, 30 s giảm); chạy xong thì xoá stack. Khác runner: **các bên xen kẽ**. Mọi lượt 0 lỗi HTTP, mọi kiểm tra đạt. Lúc bắt đầu mỗi khối RAM còn trống 7 đến 8 GB. Cột "Checkout/s" là số checkout trong 120 s đều chia 120.

| Đợt | Khối | p50 (ms) | p95 (ms) | p99 (ms) | max (ms) | Checkout/s |
|---|---|---|---|---|---|---|
| 1 | trước 1 | 15,01 | 43,81 | 95,81 | 257,79 | 93,0 |
| 1 | sau 1 | 14,99 | 43,26 | 210,72 | 3319,64 | 86,7 |
| 1 | trước 2 | 14,78 | 27,08 | 65,54 | 256,94 | 93,7 |
| 1 | sau 2 | 14,94 | 52,00 | 110,64 | 2947,69 | 88,1 |
| 1 | trước 3 | 14,63 | 25,96 | 57,42 | 287,99 | 93,8 |
| 1 | sau 3 | 14,98 | 59,43 | 126,39 | 316,95 | 91,2 |
| 2 | sau, tắt Order Query 1 | 38,89 | 71,18 | 162,36 | 1472,10 | 81,6 |
| 2 | trước 4 | 34,28 | 73,60 | 411,84 | 1102,12 | 83,2 |
| 2 | sau, tắt Order Query 2 | 38,53 | 68,55 | 89,32 | 238,93 | 84,6 |
| 2 | sau 4 | 25,75 | 66,01 | 114,83 | 370,93 | 89,5 |

- **Đợt 1**: p50 như nhau (khoảng 15 ms). Trung vị p95 27,08 ms trước, 52,00 ms sau; checkout/s thấp hơn khoảng 6%. Hai khối "sau" có một lần đứng khoảng 3 s.
- **Đợt 2** thêm bên "sau, tắt Order Query" (stack của `main`, `docker compose stop order-query`) để xem khoảng chênh có đến từ Order Query không. Cả máy chậm đi: p50 tăng gấp đôi ở mọi bên, kể cả bên "trước" có code không đổi; load 5 và 15 phút lên 7 đến 10 dù load 1 phút lúc bắt đầu vẫn dưới 3. Trong đợt này ba bên ngang nhau (p95 66,0 đến 73,6 ms), nên khoảng chênh của đợt 1 không lặp lại.
- **Kết luận: chưa kết luận.** Không quy được khoảng chênh của đợt 1 cho giai đoạn 7, cũng không loại trừ được. Nguyên nhân máy chậm đi trong đợt 2 chưa tìm ra: sau khi dừng mọi container, load vẫn khoảng 6 đến 10 trong khi `top` trong WSL báo gần như rảnh (có thể do tải ở phía Windows, chưa kiểm chứng).
- **Container chạm `mem_limit` và dùng swap.** Cuối đợt 1, trên stack "sau": gateway 114 MiB swap, cart 98 MiB, inventory 383/384 MiB RAM cộng 37 MiB swap, order-query 382/384 MiB cộng 16 MiB, trong khi máy còn khoảng 7 GB trống. Đây có thể là nguồn của các lần đứng 3 s (chưa kiểm chứng).

Số thô không lưu trong repo.

### Giới hạn đã biết

- **Sau khi người mua huỷ đơn, dòng `Đã huỷ` của dòng thời gian chỉ hiện khi tải lại trang**: huỷ xong thì trang ngừng hỏi trạng thái (phần tự cập nhật dừng ở trạng thái cuối), nên không có lượt hỏi nào nhận event huỷ.
- **Doanh thu tính theo ngày trả tiền, danh sách đơn lọc theo ngày đặt.** Đơn huỷ sau khi đã có `paid_at` (đường dữ liệu bất thường, vì đơn đã trả tiền không bị huỷ) vẫn được tính vào doanh thu theo `paid_at`.
- **Tổng quan 366 ngày chậm** ở shop 100.000 đơn (p95 hơn một giây, trượt mục tiêu); cách sửa có thể là bảng cộng dồn theo ngày, **chưa thử**.
- **Không xếp hạng, không sửa lỗi gõ**; `count(*)` của tìm kiếm lớn dần theo số đơn của shop; chỉ đo tới 100.000 đơn một shop (ADR-009).
- **Dựng lại thì gián đoạn phần đọc** (như 7a). Với 84.962 message, 69 đến 116 s tuỳ số consumer và lần chạy.
- **`ORDER_QUERY_CONSUMERS` mặc định 3** (bằng số partition). Số đo dựng lại ồn (lần 3 consumer thứ hai 73,73 s so với 53,96 s); chưa kiểm chứng trên máy local.
- **Đo trên runner, chưa trên máy local**: nợ số đo của giai đoạn 6 và 7a chưa trả.
- Baseline "sau" chậm hơn "trước" khoảng 16% và chưa biết vì sao; K1–K4 không chạy lại trong 7b.
- **Lần thanh toán lỗi thứ hai liên tiếp với cùng lý do chỉ hiện trên dòng thời gian sau khi tải lại**: lượt hỏi trạng thái chỉ gửi lại dòng thời gian khi trạng thái hoặc lý do lỗi thanh toán đổi.

### Cần người kiểm tra

Chưa ai xem các mục này trên trình duyệt; test MockMvc không thay được.

- **"Mua ngay" không dừng ở trang 404** (tiêu chí 4 của 7a, vẫn mở).
- **Dòng thời gian tự dài thêm** khi đơn đổi trạng thái (trang đơn của người mua, HTMX).
- **Trang tổng quan ở màn hình hẹp**: dòng ngày (flex-wrap, thanh `<progress>` rộng tối thiểu 8rem) và dòng liên kết trạng thái.
- **Tìm không dấu rồi sang trang 2**: bộ lọc giữ nguyên.
- **Bố cục lưới 2x3 của form lọc** ở trang đơn của người bán.
- **Hiển thị `<progress>` và ô chọn ngày** (Pico CSS) ở trang tổng quan.
- Dashboard "Đơn hàng và Saga": panel "Read model: message chưa đọc" (đã có kiểm tra tự động `check-dashboards.sh`, chưa ai xem bằng mắt).

Giai đoạn 7 vì vậy là 🟨, chưa ✅.
