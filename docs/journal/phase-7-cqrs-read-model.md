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
