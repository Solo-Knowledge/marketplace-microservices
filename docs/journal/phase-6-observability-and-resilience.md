# Giai đoạn 6 — Quan sát và chịu lỗi

## Chi phí telemetry và K1–K6 có quan sát (Task 7)

Mọi số liệu trong mục này **đo trên runner** GitHub Actions: `nproc` = 4, RAM 15 GiB (`free -g`: total 15, swap 2), toàn bộ stack và k6 chạy trên cùng máy, ngày 2026-12-19. Không so với số liệu 5c hay baseline `checkout-baseline-phase-6-before` (đo trên máy khác); chỉ so các lần chạy trên runner này trong cùng phiên.

### Chi phí telemetry (checkout baseline)

**Điều kiện** (đo trên runner, `nproc` 4, RAM 15 GiB): volume trống (`docker compose down -v`), `seed-demo.sh`, một lần làm nóng không tính, rồi xen kẽ tắt và bật, ba lần mỗi bên, mỗi lần chờ load trung bình 1 phút dưới 3 trước khi chạy. `lgtm` chạy ở cả hai phía (`--profile observability`); chỉ đổi `TELEMETRY_ENABLED`, `TRACING_SAMPLING` để mặc định `1.0`. Script `scripts/k6/run-baseline.sh` (20 người mua, 30 s tăng, 120 s giữ, 30 s giảm). RAM đọc bằng `docker stats --no-stream` ở giây thứ 150 của mỗi lần chạy.

**Telemetry tắt vẫn tạo span**: `TELEMETRY_ENABLED=false` chỉ tắt việc export OTLP (traces và metrics), span và context vẫn được tạo và truyền (`trace_context` vẫn ghi vào đơn). Nên phần chênh lệch dưới đây là chi phí **export** (và việc `lgtm` nhận, lưu dữ liệu trên cùng máy), không phải toàn bộ chi phí tracing.

Trong lúc chạy, load trung bình 1 phút lên khoảng 16 (thấy bằng `uptime` lúc 04:35 UTC, lần off-2): máy 4 lõi quá tải, nên các con số dưới đây là của một máy bão hoà.

| Lần (đo trên runner, 4 lõi, 15 GiB) | p50 (ms) | p95 (ms) | p99 (ms) | max (ms) | checkout/s (120 s giữ) | lỗi HTTP | giỏ rỗng trong 5 s |
|---|---|---|---|---|---|---|---|
| làm nóng (tắt, không tính) | 81.0 | 222.3 | 328.9 | 2411.9 | 42.0 | 0 | 99,71% (20 trượt) |
| tắt 1 | 35.0 | 105.6 | 197.9 | 351.2 | 83.6 | 0 | 100% |
| bật 1 | 95.8 | 245.0 | 338.4 | 4726.7 | 38.4 | 0 | 100% |
| tắt 2 | 73.1 | 236.1 | 446.3 | 4775.1 | 51.9 | 0 | 100% |
| bật 2 | 72.4 | 213.6 | 290.0 | 6023.7 | 46.1 | 0 | 99,93% (5 trượt) |
| tắt 3 | 58.6 | 220.8 | 370.8 | 6789.8 | 51.6 | 0 | 99,87% (11 trượt) |
| bật 3 | 91.6 | 238.0 | 345.3 | 5160.5 | 39.4 | 0 | 100% |
| **trung vị tắt** | **58.6** | **220.8** | **370.8** | | **51.6** | | |
| **trung vị bật** | **91.6** | **238.0** | **338.4** | | **39.4** | | |
| chênh lệch | +56% | +8% | −9% | | −24% | | |

- **p95 tăng 8%**, dưới ngưỡng 20% của plan, nên không thử `TRACING_SAMPLING=0.1`. Không đổi mặc định nào dựa trên số đo trên runner.
- **Throughput giảm 24%** (trung vị 51,6 xuống 39,4 checkout/s) và p50 tăng 56%. Trên máy đã bão hoà CPU, việc export và `lgtm` (cùng máy) lấy CPU của app; chưa tách được phần nào do app export và phần nào do `lgtm` xử lý. Lần tắt 1 nhanh hơn hẳn mọi lần khác (p95 105,6 ms, 83,6 checkout/s), không rõ vì sao; độ phân tán giữa các lần cùng phía lớn, nên ba lần mỗi bên là ít.
- **Ngưỡng `carts_emptied_within_5s` trượt ở 3/7 lần** (làm nóng, bật 2, tắt 3), ở cả hai phía; k6 thoát mã 99. Không có request nào lỗi và `orders_pending` luôn 100%. Đây là ngưỡng thời gian (giỏ phải rỗng trong 5 s) trên máy quá tải; **không coi là đạt**, cần chạy lại trên máy local.
- **RAM** (MiB, giây 150, trung vị ba lần tắt / ba lần bật): các app Java nằm sát `mem_limit` ở cả hai phía (gateway ~319/320, order ~383/384, inventory ~383/384, cart ~319/320), nên `docker stats` không cho thấy khác biệt do telemetry ở app; payment 284 / 309, shipping 284 / 312, notification 307 / 312. `lgtm` tăng dần qua các lần bất kể phía nào (498, 871, 638, 1023, 748, 1053 MiB theo thứ tự chạy) vì nó không có volume và giữ mọi dữ liệu từ đầu phiên; trong lần bật nó nhận thêm dữ liệu nên tăng nhanh hơn. Kafka 482–560, keycloak 569–602, postgres 313–325.

File kết quả: `scripts/k6/results/checkout-baseline-phase-6-{warmup,off-1,off-2,off-3,on-1,on-2,on-3}.json`.

### K1–K6 khi telemetry bật

Đo trên runner (`nproc` 4, RAM 15 GiB), `export TELEMETRY_ENABLED=true`, `TRACING_SAMPLING` mặc định `1.0`. Giờ là UTC, ngày 2026-12-19, dùng để mở đúng khoảng thời gian trên dashboard.

#### K1 trượt lần đầu, vì đơn còn sót của phần đo chi phí

Lần chạy đầu (04:58:42–05:00:11) **trượt**, ngay sau bảy lần baseline, không làm mới volume:

```
K1 FAILED: order ff5b22e6-c667-4950-8700-5f0ae6a42872 did not reach CANCELLED within 60s, last status: RESERVED
```

Điều tra (database `orders` lúc 05:01): đơn có `payment_deadline` 04:59:38, đúng 30 s sau lúc giữ hàng, nên `ORDER_PAYMENT_DEADLINE=30s` đã có tác dụng. Nhưng bảy lần baseline để lại khoảng 56.000 đơn chưa thanh toán (hạn 15 phút): 26.200 đã bị huỷ, 29.973 còn `RESERVED`, trong đó 15.231 đã quá hạn. `PaymentDeadlineJob` lấy đơn quá hạn theo thứ tự hạn chót, 100 đơn một lượt, mỗi đơn một transaction; log của order cho thấy khoảng 100 đơn mỗi 6 s (khoảng 16 đơn/s, đo trên runner). Đơn của K1 phải xếp sau hàng chục nghìn đơn cũ hơn. Không phải lỗi về độ đúng của luồng huỷ đơn: hạn chót được ghi đúng, đơn cuối cùng cũng sẽ bị huỷ theo thứ tự.

Kiểm chứng: làm mới volume (`docker compose --profile observability --profile chaos down -v`, rồi bật lại với telemetry, `seed-demo.sh`) và chạy lại cả chuỗi K1–K6. **K1 lần hai: 05:03:44–05:04:39, `K1 OK`** (`expired: RESERVED to CANCELLED in 30 s, stock back to 5`). Lần K2 đầu (bắt đầu 05:00:11) bị dừng giữa chừng khi đang tạo người mua, không có kết quả.

#### Kết quả từng kịch bản (lần chạy sau khi làm mới volume)

| Kịch bản | Bắt đầu–kết thúc (UTC) | Kết quả (đo trên runner, 4 lõi, 15 GiB) |
|---|---|---|
| K1 | 05:03:44–05:04:39 | `K1 OK` |
| K2 (`redis`) | 05:04:39–05:09:54 | **trượt**: `K2 FAILED: k6 exited with 99 (a threshold or a check failed); the counts above are right` |
| K3 | 05:09:54–05:10:45 | **trượt**: `K3 FAILED: k6 exited with 99 (a threshold or a check failed)` |
| K4 | 05:10:45–05:12:26 | `K4 OK` (payment chết: hồi lại 12 s sau khi payment chạy lại; ví mất kết nối: 3 lần thử, hồi lại 4 s sau khi ví trở lại) |
| K5 (mức 3, 50 req/s) | 05:12:26–05:15:56 (k6 chạy khoảng 05:12:55–05:15:55; pha chậm 05:13:55–05:14:55) | script không in `OK` (không có điều kiện đạt/trượt); thoát mã 0; checkout `PENDING` 100% ở cả ba pha |
| K6 | 05:15:56–05:19:01 | `K6 OK` (`Snapshots are identical`) |

**K2** (độ đúng giữ được, độ trễ và một kiểm tra trượt). Dòng đếm của script: `Stock: available+reserved 90, sold 10, remaining 0, counter before the end 0`, 10 người thắng đã trả tiền (`winners_paid` 10), không đơn trùng. k6 báo:

```
✗ 'p(95)<50' p(95)=4.09s        (buy_now_loser)
✗ 'p(95)<100' p(95)=1.64s       (buy_now_winner)
✗ pay accepted   71% — ✓ 10 / ✗ 4
pay was not accepted: 503 {"detail":"The order service is not responding","instance":"/fallback/order",...}
```

4 lần trả tiền đầu tiên của người thắng bị gateway trả `503` vì breaker `gateway / order` đang mở (Prometheus: `open` lúc 05:08:40), sau khi order trả `503` cho khoảng 490 lần "Mua ngay" trong cơn dồn; k6 thử lại và cả 10 người thắng đều trả được tiền. Đây là quá tải trên máy 4 lõi, không phải lỗi về độ đúng, nhưng **không coi là đạt**. Plan cho phép K2 chỉ trượt ngưỡng độ trễ; ở đây còn trượt thêm kiểm tra `pay accepted`.

**K3** (không có checkout trùng, nhưng nhiều request hết thời gian). k6 báo:

```
✗ every checkout answered 200 or 422   84% — ✓ 252 / ✗ 48
✗ cart empty within 5 s                89% — ✓ 267 / ✗ 33
checkouts_created 252, checkouts_replayed 1008, checkouts_empty_cart 240, one_checkout_per_round 84.00% 252 out of 300
{ name:checkout } avg=784.62ms med=193.59ms p(95)=2.27s p(99)=10.02s max=10.1s
```

k6 thất bại nên script dừng trước bước đếm trong database. Đếm tay (database `orders`, đơn của shop `K3` tạo trong 05:09:54–05:10:46): **267 đơn, 267 `checkout_id` khác nhau, 267 dòng `checkouts`**, tức mỗi lần checkout đúng một bộ đơn, không có đơn trùng. 300 vòng: 267 vòng tạo được checkout (15 trong số đó client không nhận được `200`), 33 vòng không tạo được gì. p99 = 10,02 s và max 10,1 s trùng với read timeout 10 s của gateway: những request không được trả lời là request treo tới timeout. Không service nào ghi log `WARN`/`ERROR` trong khoảng đó. K3 chạy ngay sau K2 (1.000 người mua) trên máy 4 lõi. Nguyên nhân request treo **chưa xác định**; kết luận "chỉ do quá tải" chưa kiểm chứng. Kết quả `k3-duplicate-checkout-phase-6.json` là của lần trượt này.

Chạy lại K3 một mình (05:21:11–05:21:44, sau K6, chờ load 1 phút xuống 2,77): **`K3 OK: rounds=300 checkouts_created=300 checkouts_replayed=1200 checkouts_empty_cart=0 checkout p50=655.6 ms p95=2319.9 ms p99=3833.9 ms`** (`k3-duplicate-checkout-phase-6-rerun.json`). Lần này không request nào chạm 10 s. Lần chạy lại này cho thấy lần trượt có liên quan tới việc K3 chạy ngay sau K2, nhưng một lần đạt không chứng minh nguyên nhân.

### Đọc dashboard như người trực (K4, K5)

Ở khoảng thời gian vài phút, Grafana vẽ mỗi phút một điểm (các panel trong ảnh có điểm ở 05:11, 05:12, 05:13...), dù app gửi số liệu dày hơn (truy vấn Prometheus bước 10 s có giá trị khác nhau từng 10 s).

**Lần đọc đầu không trả lời được, nên đã sửa dashboard.** Ba panel vẽ một gauge tại đúng từng điểm phút, nên trạng thái ngắn hơn một phút rơi vào giữa hai điểm và biến mất:

- K5, "Trạng thái circuit breaker": theo mẫu của k6, breaker `gateway / inventory` `OPEN` từ giây 65 tới giây 130 (05:14:00–05:15:05, xen kẽ `HALF_OPEN`), `CLOSED` từ giây 135. Panel chỉ hiện "1+" (nửa mở) từ khoảng 05:14:50 tới 05:15:30, không lần nào hiện "mở".
- K4, "Lần thử thanh toán đang mở": lần thử `PENDING` lúc ví mất kết nối (vài giây) không hiện; "Đơn đang chờ service khác" vẽ đơn `PAYING` thành một tam giác.

Sửa: ba truy vấn đó dùng `max_over_time(…[$__interval])`, nên mỗi điểm là giá trị lớn nhất trong khoảng ngay trước nó (`observability/dashboards/services.json`, `orders.json`; mô tả panel ghi thêm điều này). `check-dashboards.sh` thay cả `$__interval` bằng `1m`. Thử `$__rate_interval` trước: cửa sổ quá rộng (vài phút; breaker `gateway / order` của K2, mở lần cuối 05:10:20, vẫn hiện đỏ tới 05:15), nên bỏ. Cái giá của cách mới: trạng thái hiện trễ tới một bước vẽ (ở đây một phút), vì điểm lúc t tóm tắt khoảng trước t mà Grafana tô nó từ t về sau.

`check-dashboards.sh` sau khi sửa, ngay sau một checkout của `trace-order.sh` (05:23): `DASHBOARDS OK: 31 queries`. Chạy lần đầu lúc 05:20, khi không có checkout nào trong phút trước, nó trượt ở `orders.json / Checkout mỗi giây: no series` (đúng thiết kế của script: cần có traffic).

**K4, chỉ bằng dashboard "Đơn hàng và Saga"** (ảnh `docs/images/phase-6-k4.png`, 05:10:00–05:13:30):

- Cái gì hỏng: đường thanh toán. "Đơn đang chờ service khác" có 1 đơn `PAYING` (mô tả panel: chờ payment trả kết quả). Trong phút đầu không có lần thử thanh toán nào đang mở, tức đơn chờ mà payment chưa nhận việc (payment chết); phút sau có 1 lần thử `PENDING` (chờ ví trả lời), tức payment đã nhận nhưng ví không trả lời.
- Từ lúc nào, tới lúc nào: đơn `PAYING` trong điểm 05:12 và 05:13, tức khoảng 05:11–05:13; lần thử mở ở điểm 05:13 (khoảng 05:12–05:13). Độ phân giải một phút. Không có thanh toán cần người xem (0).
- Đối chiếu với script: K4 chạy 05:10:45–05:12:26. Dashboard đúng về cái gì hỏng, khớp thời gian trong khoảng một phút.
- Đỉnh `PENDING` 15 đơn ở điểm 05:11 là đuôi của K3, không thuộc K4.

**K5, chỉ bằng dashboard "Service"** (ảnh `docs/images/phase-6-k5.png`, 05:12:30–05:16:30):

- Cái gì hỏng: inventory, nhìn từ gateway. "Trạng thái circuit breaker" có `gateway / inventory` mở; "Lời gọi bị breaker từ chối" của `gateway / inventory` tăng từ 0 lúc 05:14 lên khoảng 300; "Tỉ lệ lỗi 5xx" của gateway khoảng 4% từ 05:14 tới 05:16. Breaker của order tới inventory vẫn đóng: checkout không gọi inventory đồng bộ.
- Từ lúc nào, tới lúc nào: breaker mở từ điểm 05:15 (tóm tắt 05:14–05:15) tới hết khoảng nhìn; số lời gọi bị từ chối tăng từ 05:14. Theo mẫu của k6: mở 05:14:00, đóng 05:15:10. Dashboard đúng, trễ tới một phút.
- Dashboard **không** cho thấy inventory chậm: "Độ trễ p95" của inventory-service không tăng, vì độ trễ nằm ở Toxiproxy giữa gateway và inventory, còn gateway không có số liệu độ trễ theo route. Người trực chỉ thấy "gateway từ chối và trả 5xx khi gọi inventory", không thấy "inventory chậm 5 s". Chưa sửa.
- Các đường `order-service / inventory` và `gateway / order` ở đầu panel "Lời gọi bị breaker từ chối" là số đếm còn lại từ K2.

### Ảnh

Chụp bằng Chromium headless trong Docker (`mcr.microsoft.com/playwright/python:v1.49.0-noble`, gói `playwright==1.49.0`), khổ 1600×1000, khoảng thời gian nằm trong URL (`from`/`to` cho dashboard, `range` cho Explore), đã mở ra xem từng ảnh: có dữ liệu, chữ đọc được.

- `docs/images/phase-6-k4.png`: "Đơn hàng và Saga", 05:10:00–05:13:30, cuộn xuống để thấy "Đơn đang chờ service khác" và "Lần thử thanh toán đang mở" (ba ô SLO ở đầu trang nằm ngoài ảnh).
- `docs/images/phase-6-k5.png`: "Service", 05:12:30–05:16:30. Phần dưới của các panel HikariCP và Thread Tomcat bị cắt ở mép ảnh.
- `docs/images/phase-6-trace.png`: trace `54ba6b2f1c4a8e3794de72c6e9916ee7` của `trace-order.sh` (đơn `61020ec4-…`, 05:22–05:26): Grafana ghi 9 service, 60 span, dài 1 phút 33 giây (gồm thời gian chờ giao hàng mặc định). Script, đọc Tempo sớm hơn, đếm 55 span và chờ outbox lâu nhất 300 ms; `TRACE OK`.

### Giới hạn đã biết

- **`PaymentDeadlineJob` huỷ khoảng 16 đơn/s** (đo trên runner, từ log của order), mỗi đơn một transaction, theo thứ tự hạn chót. Sau một lần đo tải để lại hàng chục nghìn đơn chưa thanh toán, đơn mới phải đợi phía sau, hàng chục phút; K1 trượt vì thế. Chạy K1–K6 trên volume sạch, hoặc chờ hàng đợi rút hết. Chưa đo trên máy khác.
- **Dashboard có độ phân giải một phút ở khoảng nhìn vài phút**, và ba panel trạng thái (breaker, đơn chờ, lần thử thanh toán) hiện trạng thái trễ tới một bước vẽ sau khi sửa (xem trên).
- **Dashboard không cho thấy độ trễ của gateway khi gọi inventory**: inventory chậm vì mạng (Toxiproxy) chỉ hiện ra dưới dạng breaker mở và 5xx của gateway.
- **Chi phí telemetry trên runner có độ phân tán lớn** giữa các lần cùng phía (p95 tắt: 105,6 tới 236,1 ms); ba lần mỗi bên chưa đủ để nói chắc về p50 và throughput.
- **K3 trượt một lần với request treo tới 10 s**, ngay sau K2; nguyên nhân chưa xác định (xem K3 ở trên).
- **Telemetry tắt không phải "không tracing"**: span vẫn được tạo, chỉ không export. Chi phí tạo span chưa được đo riêng.

### Cần đo lại trên máy local

Trên máy local (16 lõi), với volume sạch, chạy lần lượt và ghi `nproc`, RAM:

```bash
docker compose --profile observability --profile chaos down -v --remove-orphans
TELEMETRY_ENABLED=false docker compose --profile observability up -d --build
bash scripts/seed-demo.sh
RESULT=checkout-baseline-phase-6-warmup bash scripts/k6/run-baseline.sh
# xen kẽ, ba lần mỗi bên, chờ load 1 phút < 3 trước mỗi lần:
TELEMETRY_ENABLED=false docker compose --profile observability up -d
RESULT=checkout-baseline-phase-6-off-1 bash scripts/k6/run-baseline.sh
TELEMETRY_ENABLED=true docker compose --profile observability up -d
RESULT=checkout-baseline-phase-6-on-1 bash scripts/k6/run-baseline.sh
# ... off-2, on-2, off-3, on-3

# K1–K6 trên volume sạch (đơn còn sót của baseline làm K1 trượt):
docker compose --profile observability --profile chaos down -v --remove-orphans
TELEMETRY_ENABLED=true docker compose --profile observability up -d
bash scripts/seed-demo.sh
export TELEMETRY_ENABLED=true
bash scripts/k1-payment-retry.sh
RESULT=k2-flash-sale-redis-phase-6 bash scripts/k2-flash-sale.sh redis
RESULT=k3-duplicate-checkout-phase-6 bash scripts/k3-duplicate-checkout.sh
bash scripts/k4-payment-outage.sh
RESULT=k5-level-3-phase-6 bash scripts/k5-slow-inventory.sh 3
bash scripts/k6-duplicate-replay.sh
docker compose up -d --force-recreate gateway payment order inventory shipping
```

Cụ thể: chi phí telemetry (p50, p95, p99, checkout/s, RAM); K2 (ngưỡng độ trễ và `pay accepted`); K3 (có còn request treo 10 s khi chạy ngay sau K2 không); `carts_emptied_within_5s` của baseline. Số liệu runner ở trên không dùng để đổi mặc định nào.

### Cần người kiểm tra

- Ba ảnh trong `docs/images/phase-6-*.png` đã được xem bằng công cụ đọc ảnh, chưa được người xem: màu của "Trạng thái circuit breaker" (xanh / vàng / đỏ cho đóng / nửa mở / mở) và chú thích "<1, 1+, 2+" có dễ hiểu với người trực không.
- Dashboard đã sửa (`max_over_time(…[$__interval])`) chỉ được xem ở khoảng nhìn vài phút; ở khoảng một giờ hay một ngày, bước vẽ lớn hơn và trạng thái sẽ trễ nhiều hơn. Chưa xem.

## Bốn số liệu bỏ ngỏ (Task 8)

Mọi số liệu trong mục này **đo trên runner** GitHub Actions: `nproc` = 4, RAM 15 GiB, swap 2 GiB (`free -g`), toàn bộ stack và k6 trên cùng máy, ngày 2026-12-19, giờ UTC. Stack dựng lại từ volume trống lúc 05:28 (`docker compose --profile observability --profile chaos down -v`, rồi `TELEMETRY_ENABLED=true docker compose --profile observability up -d --build`, `seed-demo.sh` 05:31:53–05:31:56), `TRACING_SAMPLING` mặc định `1.0`. Chỉ so các lần chạy trong phiên này với nhau; không so với 5c hay với Task 7. Không đổi mặc định nào. Trace đọc qua API của Tempo (`localhost:3200/api/search`, `/api/traces/<id>`), metrics qua API của Prometheus (`localhost:9090`); app gửi metrics mỗi 10 s nên gauge có độ phân giải 10 s.

Chuỗi chạy: K3 (05:32:00–05:32:42) rồi baseline ngay sau (05:32:42–05:35:45), năm lần phần 2 của demo sự cố (05:37:50–05:41:47), rồi K2 (05:42:06 trở đi, xem D2).

| Lần chạy (đo trên runner, 4 lõi, 15 GiB) | Kết quả |
|---|---|
| K3, 2 phút sau khi stack sẵn sàng (`k3-duplicate-checkout-phase-6-d1.json`) | `K3 OK: rounds=300 checkouts_created=300 checkouts_replayed=1197 checkouts_empty_cart=3 checkout p50=969.4 ms p95=2939.5 ms p99=4180.4 ms` |
| baseline ngay sau K3 (`checkout-baseline-phase-6-d1-d3-before.json`) | **trượt** (k6 thoát mã 99): checkout p50 86,97 ms, p95 218,64 ms, p99 342,81 ms, max 11,52 s; `checkout answered 200` 6.899 / 6.903 (4 trượt); `cart empty within 5 s` 6.895 / 6.903; ngưỡng `orders_pending` và `carts_emptied_within_5s` vượt |

### Phát hiện chung: JVM dừng gần 10 s vì Full GC (container đã dùng swap)

Phát hiện này giải thích lần baseline trượt ở trên và là bằng chứng chính cho D2, nên ghi trước.

**Hiện tượng.** Baseline ngay sau K3: lúc 05:33:13–05:33:20 có hơn 25 checkout dài 10,5–11,8 s (Tempo, `{resource.service.name="gateway" && duration > 5s}`); 4 checkout không được trả `200`, k6 thấy max 11,52 s.

**Bằng chứng.**

- Trace `72e241a15270f57fb596ae44fcc56cef`: span client của gateway gọi `http://order:8084/api/checkout` bắt đầu ở 3 ms, span server của order bắt đầu ở **9.749 ms** và chỉ dài 205 ms. Chín giây rưỡi nằm trong khoảng hở trước span server của order.
- Ở mọi trace bị treo, span server của order bắt đầu cùng một lúc, **05:33:24,28** (bốn trace bắt đầu ở gateway lúc 05:33:14,5, 05:33:15,3, 05:33:19,5 và lời gọi `/fallback/order`). Trace `eff812e2…` được order trả lời trước lúc treo (180 ms) nhưng span outbox `OrderPlaced` của nó chờ **10.086 ms**: outbox của order cũng đứng. Trong 05:33:15–05:33:24 Tempo chỉ có 9 trace có order tham gia, còn gateway, cart, catalog vẫn chạy (đọc giỏ, thêm vào giỏ).
- Prometheus: `jvm_gc_pause_max_seconds{service_name="order-service", gc="MarkSweepCompact"}` = **9,864 s**, xuất hiện ở mẫu 05:33:30 (lần Full GC đầu tiên của order trong phiên). Các service khác trong cùng khoảng: Full GC lâu nhất 0,26 s (cart). `tomcat_threads_busy` của order chỉ 8 (tối đa 200), `hikaricp_connections_pending` của order 0: không thiếu thread hay kết nối.
- JVM của order dùng **Serial GC** (`-XX:+PrintFlagsFinal`: `UseSerialGC = true {ergonomic}`, JVM tự chọn khi bộ nhớ của container nhỏ), heap tối đa 288 MiB (`MaxRAMPercentage=75` của `mem_limit` 384 MiB).
- cgroup của container ngay sau baseline (05:37): order `memory.current` 371 MiB / `memory.max` 384 MiB, **`memory.swap.current` 194 MiB**; cart 312/320 MiB, swap 123 MiB; gateway 303/320 MiB, swap 120 MiB; inventory 380/384 MiB, swap 23 MiB. `memory.swap.max` bằng đúng `mem_limit` (Docker mặc định cho phép swap bằng `mem_limit` khi không đặt `memswap_limit`).
- Lần dừng rơi đúng vào lần Full GC đầu tiên của order. Full GC duyệt toàn bộ old gen, nên nếu một phần heap đã bị đẩy ra swap thì phải đọc lại. Số swap ở trên đọc lúc 05:37, khoảng 4 phút sau lần dừng, không phải đúng lúc dừng.

**Kết luận.** Trên runner, request treo khoảng 10 s là do **order dừng 9,86 s trong một lần Full GC (Serial GC)**: khoảng hở trước span server, outbox đứng 10 s và `jvm_gc_pause_max_seconds` trùng nhau. Thời gian chờ hiện ra là khoảng hở trước span server, đúng như cảnh báo của plan; nhưng ở đây không phải chờ thread Tomcat (chỉ 8 thread bận) mà là cả JVM đứng. **Vì sao một lần Full GC trên heap khoảng 100 MiB lại dài 9,86 s thì chưa tách được**: swap (heap phải đọc lại từ swap) là khả năng cao, nhưng chưa loại trừ được việc thiếu CPU (load trên 10 trên 4 lõi) hay cgroup bị chặn khi thu hồi bộ nhớ ở sát `mem_limit`; thí nghiệm tắt swap ở D2 kết thúc bằng OOM kill nên không xác nhận được. Việc container có dùng swap hay không phụ thuộc máy (runner có 2 GiB swap); máy local chưa đo. Lần K3 treo tới 10 s của Task 7 có cùng triệu chứng (không log `WARN`, dừng ở timeout của gateway), nên có thể cùng cơ chế; dữ liệu của lần đó đã mất cùng container `lgtm`, nên đây **chỉ là giả thuyết, chưa kiểm chứng**.

**Việc đã làm.** Không sửa code, không đổi `mem_limit` hay `JAVA_TOOL_OPTIONS`: cách sửa (tắt swap cho container, đổi heap, đổi GC hay đổi `mem_limit`) là đổi cấu hình mặc định dựa trên số đo của runner; ghi thành đề xuất ở cuối mục. Một thí nghiệm tắt swap tạm thời cho K2 ở D2.

### D3: p99 `PENDING` → `RESERVED`

**Hiện tượng.** Journal 5a: p99 `PENDING` → `RESERVED` dao động 526–1.930 ms giữa các lần baseline. Nghi vấn: outbox gửi tối đa 100 dòng mỗi 200 ms rồi nghỉ, kể cả khi còn việc.

**Bằng chứng** (baseline 05:32:42–05:35:45, đo trên runner, 4 lõi, 15 GiB):

- `marketplace_outbox_unsent` (mẫu 10 s): lớn nhất **49** ở order (05:35:05), **13** ở inventory, 0 ở các service khác. Không lần nào vượt 100.
- `scripts/pending-to-reserved.sh --shop 'Load test' 20`: n = 6.903, p50 415,4 ms, p95 754,5 ms, **p99 1.149,1 ms**, max 10.501,9 ms.
- p99 theo từng 10 s (SQL trên `outbox` của order, theo `createdAt`): phần lớn 560–940 ms; ba khoảng cao hơn là 05:33:10 (10.465 ms), 05:34:00 (1.439 ms), 05:34:20 (1.330 ms). Lúc đó `unsent` của order là 11–21, 23–24 và 13–15. Khoảng 05:33:10 trùng lần Full GC 9,86 s của order (xem trên). Khoảng `unsent` cao nhất (47–49, 05:34:35 và 05:35:05) có p99 767–812 ms và 712 ms.

**Kết luận.** Trên runner, nghi vấn **không được ủng hộ**: hàng đợi outbox không bao giờ quá 49 dòng (nửa lô), nên publisher không bao giờ "còn việc mà vẫn nghỉ", và các lần p99 tăng không trùng lúc `unsent` cao. Lần p99 vọt lên 10 s là do order dừng trong Full GC. Hai lần p99 1,3–1,4 s chưa giải thích được. Trên máy nhanh hơn, checkout/s cao hơn có thể sinh hàng đợi dài hơn; **chưa kết luận cho máy local, cần đo trên máy local**. Gauge 10 s có thể bỏ sót đỉnh ngắn hơn 10 s.

**Việc đã làm.** Không sửa `OutboxPublisher` và không viết `publishBatch_moreThanOneBatch_sendsThemAllInOrder`: plan chỉ cho sửa khi `unsent` vượt 100 cùng lúc p99 tăng, và điều đó không xảy ra.

### D1: `GET /api/cart` treo

**Hiện tượng.** Journal 5a: thỉnh thoảng `GET /api/cart` treo tới timeout 10 s của gateway khi stack vừa khởi động mà đã chịu tải nặng (ngay sau K3 đầu tiên); không log nào. Nghi vấn: lời gọi lấy token client-credentials tới Keycloak không có timeout.

**Bằng chứng.**

- Task 2 (test, không phụ thuộc máy): với client token mặc định của Spring Security, endpoint token bị treo 8 s làm lời gọi Catalog của cart chờ cả 8 s (test `cartStillOpensWithoutDetails` dài 10,2 s, `addingAProductAnswers503` 8,5 s, cả hai đỏ), vượt read timeout 2 s của chính lời gọi đó. Với client có timeout (code hiện tại) cả hai test xanh. Nghi vấn về lời gọi lấy token là đúng, và đã sửa.
- Lần chạy này làm đúng điều kiện của triệu chứng gốc: K3 2 phút sau khi stack sẵn sàng, rồi baseline ngay sau. Tempo, 05:31:50–05:36:30: `{name =~ ".*/api/cart.*" && duration > 2s}` → **0 trace**; `> 1s` → 1 trace (1.008 ms); không điều kiện thời gian → tìm thấy 1.000 trace (giới hạn của lần tìm), dài nhất 228 ms.
- Baseline có 8 giỏ không rỗng trong 5 s. Đó là các đơn rơi vào lần order dừng 9,86 s (outbox của order đứng nên `OrderReserved` tới cart trễ), không phải `GET /api/cart` treo.
- Cart cũng chạm `mem_limit` và đã dùng 123 MiB swap (05:37), nhưng Full GC lâu nhất của cart trong phiên là 0,26 s.

**Kết luận.** Lỗi ở lời gọi lấy token đã được tái hiện bằng test (Task 2) và đã sửa; **triệu chứng gốc không xuất hiện trong lần chạy này** (0 request `/api/cart` dài hơn 2 s). Không ghi "đã giải quyết": chưa thấy triệu chứng xảy ra rồi biến mất trên cùng máy. Có một cơ chế thứ hai cũng cho đúng triệu chứng đó (JVM của cart dừng trong Full GC khi đã dùng swap, như order ở trên), chưa thấy xảy ra ở cart; **chưa kết luận, cần đo trên máy local**.

**Việc đã làm.** Không sửa thêm. Ghi lệnh đo lại ở "Cần đo lại trên máy local".

### D4: Order bị `kill`

**Hiện tượng.** Order bị `kill` ngay sau checkout: đơn sang `RESERVED` sau 43 s ở giai đoạn 4, 89 s ở 5c (mỗi lần một lần chạy). Nghi vấn: group Kafka chờ hết session timeout (45 s) của consumer đã chết.

**Bằng chứng.** Phần 2 của `demo-outage-recovery.sh` chạy năm lần liên tiếp bằng một bản sao tách thời gian (cùng các bước: tạo sản phẩm, checkout, `docker compose kill order`, chờ container dừng, `docker compose start order`, chờ `actuator/health`, chờ `RESERVED` qua gateway), đo trên runner (4 lõi, 15 GiB), không tải khác. Consumer của order (log lúc khởi động): `group.protocol = classic`, `session.timeout.ms = 45000`, `heartbeat.interval.ms = 3000`, `group.instance.id = null`.

| Lần (đo trên runner) | `kill` | start → healthy | start → group coordinator nhận member mới ("Preparing to rebalance") | → "Stabilized group" | `kill` → "Stabilized" | start → `RESERVED` |
|---|---|---|---|---|---|---|
| 1 | 05:37:51,9 | 13,0 s | 11,2 s | +31,6 s | 42,9 s | **43,2 s** |
| 2 | 05:38:40,9 | 13,7 s | 12,2 s | +29,6 s | 42,0 s | **42,2 s** |
| 3 | 05:39:28,8 | 13,1 s | 11,4 s | +30,5 s | 42,0 s | **42,2 s** |
| 4 | 05:40:16,8 | 13,2 s | 11,3 s | +30,7 s | 42,0 s | **42,3 s** |
| 5 | 05:41:05,0 | 13,1 s | 11,3 s | +30,5 s | 41,9 s | **42,3 s** |

Log của Kafka ở lần 1: 05:38:03,18 ba consumer mới vào group, "Preparing to rebalance group order-service"; 05:38:33,41, 05:38:33,41 và 05:38:34,81 "Member consumer-order-service-{1,3,2}-… has failed, removing it from the group" (ba consumer của process đã chết); ngay sau đó 05:38:34,81 "Stabilized group order-service generation 2 with 3 members". Log của order: "Started OrderApplication in 9.862 seconds" lúc 05:38:03,19; "Successfully joined group" 05:38:34,81; "partitions assigned" (gồm `inventory-events`) 05:38:34,85; đơn `RESERVED` 05:38:35,23.

**Kết luận.** Nghi vấn **đúng** trên runner, cả năm lần: đơn đi tiếp khi group rebalance xong, và group chỉ rebalance xong khi Kafka loại ba consumer cũ, tức hết `session.timeout.ms` 45 s kể từ heartbeat cuối (heartbeat mỗi 3 s, nên 42–43 s sau `kill`). Trong 42–43 s từ lúc start: khoảng 11–12 s là order khởi động (tới lúc consumer mới vào group; healthy sau 13 s), khoảng 30–31 s (tính từ lúc consumer mới đã vào group) là chờ session timeout của consumer cũ, dưới 0,5 s là xử lý. Phần chờ session timeout không phụ thuộc máy; phần khởi động thì có. Lần chạy này không ra số nào lớn hơn 43,2 s; các con số lớn hơn ở phần hiện tượng **chưa kết luận, cần đo trên máy local**.

**Việc đã làm.** Không đổi cấu hình. Đề xuất (chưa làm, ở cuối mục): static membership hoặc session timeout ngắn hơn cho order.

### D2: độ trễ K2

**Hiện tượng.** K2 (`redis`): người thua p95 vượt xa 50 ms, người thắng vượt 100 ms (5c: 1.418 ms và 278 ms trên máy local). Nghi vấn: chờ thread Tomcat hoặc kết nối HikariCP.

**Bằng chứng.** Bốn lần K2 `redis` liên tiếp, đo trên runner (4 lõi, 15 GiB), telemetry bật, sau D4 và không làm mới volume. Metrics là giá trị lớn nhất của mẫu 10 s trong khoảng k6 chạy; "span gateway" là thời lượng trace có gốc `http post /api/flash-sales/*/orders` ở gateway (Tempo).

| Lần (đo trên runner) | Cấu hình | Người thua p50 / p95 / p99 / max | Người thắng p50 / p95 | `buy_now_5xx` | Full GC lâu nhất (Serial) | Thread Tomcat bận lớn nhất (tối đa 200) | HikariCP chờ | Kết quả script |
|---|---|---|---|---|---|---|---|---|
| 1 (05:42:06–05:47:06, `k2-flash-sale-redis-phase-6-d2.json`) | mặc định | 12 ms / 4.760 ms / 23.770 ms / 24.165 ms | 527 / 1.333 ms | 1.751 | gateway **15,76 s**, inventory **9,27 s** | gateway 200, inventory 56, order 2 | 0 / 0 | `K2 FAILED: k6 exited with 99 …; the counts above are right`; thêm `order RESERVED within 10 s` 10/11 |
| 2 (05:49:14–05:53:30, `…-d2-before-2.json`) | mặc định | 16 ms / 3.633 ms / 4.062 ms / 4.601 ms | 242 / 260 ms | 0 | không có | gateway **200**, order **194**, inventory 7 | 0 / 0 | `K2 FAILED: the sale or its orders did not settle in 60 s` (8 `PAID`, 2 `RESERVED` không ai trả) |
| 3 (05:53:31–05:55:58, `…-d2-after-1.json`) | tắt swap cho gateway, order, inventory | — | — | — | — | — | — | `K2 FAILED: no flash sale for product …`: order và inventory bị **OOM kill** |
| 4 (05:57:43–06:01:41, `…-d2-before-3.json`) | mặc định | 17 ms / 3.888 ms / 4.909 ms / 5.096 ms | 592 / 986 ms | 1.513 | order **13,08 s** (mẫu 06:01:40, sau đợt dồn) | gateway **200**, order 189, inventory 0 | 0 / 0 | `K2 FAILED: k6 exited with 99 …; the counts above are right` |

Ở lần 1, 2 và 4, độ đúng giữ được: `Stock: available+reserved 90, sold 10, remaining 0, counter before the end 0` ở lần 1 và 4; lần 2 không in dòng đếm vì script dừng ở bước chờ đợt bán kết thúc. Hai đơn `RESERVED` của lần 2 vẫn chưa hết hạn khi kiểm tra ngay sau lần chạy: lúc đó còn **888 đơn `RESERVED` quá hạn** do baseline 05:32 để lại (hạn 15 phút), xếp hàng trước chúng ở `PaymentDeadlineJob`. Đây là giới hạn đã biết của Task 7, không phải lỗi mới.

Ba trace chậm nhất của người thua, lần 1 (`c60ccc44…` 21,2 s, `1c0255d3…` 18,8 s, `a3f1aa49…` 18,8 s, cùng bắt đầu 05:45:36): order trả `503` trong 1–36 ms (breaker `inventory` của order đang mở: 951 dòng `The inventory service could not be reached: … CallNotPermittedException` từ 05:45:35), nhưng span client của gateway dài thêm khoảng 17 s sau đó: gateway đang dừng trong lần Full GC 15,76 s. Gốc trả `500`.

Ba trace chậm nhất của người thua, lần 4 (`6d8e4453…` 4,6 s, `b699a5b8…` 4,3 s, `909219b5…` 4,2 s, 06:00:07–08): khoảng hở giữa span client của gateway và span server của order 0,6–1,2 s; trong order, lời gọi `inventory` chờ 1,2–1,6 s trước khi span server của inventory bắt đầu, inventory xử lý 11–14 ms, nhưng lời gọi của order đã hết read timeout 2 s (`status=CLIENT_ERROR`, 2.005–2.011 ms), nên breaker `inventory` của order mở (1.220 dòng `could not be reached`), ra 1.513 lần `5xx`.

Lần 2 (không có Full GC): span gateway của "Mua ngay" p50 15 ms, p95 1.248 ms, p99 1.585 ms (n = 4.865); k6 đo cùng các request đó p50 16,9 ms, **p95 3.633 ms**, `http_req_waiting` p95 3.521 ms, `http_req_connecting` p95 0,6 ms. Ở p95, khoảng 2,4 s nằm ngoài span server của gateway, tức trước khi một thread Tomcat của gateway nhận request (gateway bận 200/200 thread). Đây là so sánh hai phân bố, không ghép được từng request của k6 với trace của nó.

Thay đổi cấu hình duy nhất đã thử: tắt swap cho gateway, order, inventory (file Compose tạm `memswap_limit` = `mem_limit`, không commit), nhắm vào lần Full GC kéo dài khi heap đã nằm trong swap. Kết quả: order bị OOM kill lúc 05:54:26 (50 s sau khi khởi động), inventory lúc 05:54:43 (`docker inspect`: `OOMKilled=true`, exit 137; `dmesg`: `Memory cgroup out of memory: Killed process … (java) … anon-rss:389272kB`). Không chạy được lần nào ở phía "sau"; lần 4 bật lại cấu hình mặc định.

**Kết luận.** **Chưa kết luận, cần đo trên máy local.** Những gì runner cho thấy:

- **HikariCP không phải chỗ nghẽn**: `hikaricp_connections_pending` của order và inventory là 0 ở cả bốn lần (độ phân giải 10 s).
- **Thread Tomcat của gateway hết** (200/200) ở cả ba lần chạy được, order gần hết (189–194). Thời gian chờ trước span server (khoảng hở gateway → order 0,4–1,2 s, order → inventory 0,3–1,6 s, và ~2,4 s ở p95 trước span của gateway) khớp với chờ thread, nhưng trên máy 4 lõi load trên 10 cũng có thể chỉ là chờ CPU; chưa tách được.
- **Đuôi dài nhất (18–24 s) và phần lớn `5xx` là do Full GC dừng JVM**: gateway 15,76 s và inventory 9,27 s ở lần 1; ở lần 4 lời gọi order → inventory hết timeout 2 s rồi breaker mở. Cả ba service đều đã dùng swap (đọc sau từng lần chạy: order 197–273 MiB, gateway 164–212 MiB, inventory 59–202 MiB).
- **Order và inventory cần nhiều bộ nhớ hơn `mem_limit`**: khi không có swap, order và inventory bị OOM kill trong vòng một phút (anon-rss khoảng 380 MiB, chạm `mem_limit` 384 MiB). Trên runner, swap đã che chuyện này. Điều này độc lập với tốc độ CPU nhưng phụ thuộc số lõi (số thread của JVM), nên trên máy 16 lõi có thể còn tệ hơn; chưa đo.

**Việc đã làm.** Không đổi cấu hình mặc định nào (thí nghiệm tắt swap không commit). Chỉ thử một thay đổi; nó làm service chết nên không có số "sau" để so. Đề xuất ở dưới.

### Đề xuất (chưa làm)

- **Bộ nhớ của container Java** (từ D2 và phát hiện chung). Đo `memory.current` và `memory.swap.current` của từng container trên máy local dưới K2 và baseline. Nếu ở đó cũng dùng swap: hoặc tăng `mem_limit` của gateway, order, inventory, cart, hoặc giảm `MaxRAMPercentage` (hiện 75) để phần ngoài heap (order có 320 thread lúc 05:32:50, `jvm_threads_live` trong Prometheus; metaspace, code cache) có chỗ, rồi đặt `memswap_limit` = `mem_limit` để thiếu bộ nhớ hiện ra thành OOM kill có log thay vì JVM đứng 10–16 s không log. Đây là đổi cấu hình mặc định và đổi giả định về RAM của cả stack (README ghi mức RAM cần), nên cần đo trên máy local trước.
- **Order bị `kill` chờ 30 s** (D4). Hai cách: static membership (`group.instance.id` cố định cho mỗi consumer của order; consumer khởi động lại với cùng id thay ngay chỗ của consumer cũ, không chờ session timeout, nhưng hai bản order cùng chạy sẽ tranh id), hoặc giảm `session.timeout.ms` (ví dụ 10 s; giá phải trả: một lần dừng GC hay mạng chậm dài hơn mức đó làm consumer bị đuổi và group rebalance, mà runner vừa cho thấy dừng GC 10–16 s là có thật). Chỉ là đề xuất; với lần dừng GC ở trên, giảm session timeout là rủi ro.

### Giới hạn đã biết (Task 8)

- **JVM của service Java có thể dừng 9–16 s trong Full GC** (thấy ở order, gateway, inventory trên runner, đều khi container sát `mem_limit` và đã dùng swap). Swap là nguyên nhân khả năng cao của độ dài lần dừng, chưa tách được khỏi việc thiếu CPU. Không log nào ghi lại; chỉ thấy qua `jvm_gc_pause_max_seconds{gc="MarkSweepCompact"}` và khoảng hở trong trace. Dashboard "Service" chưa có panel GC.
- **Tắt swap thì order và inventory bị OOM kill dưới K2** trên runner: `mem_limit` 384 MiB không đủ cho cấu hình hiện tại dưới tải.
- **Order bị `kill` thì đơn đứng khoảng 30 s chờ session timeout** của consumer cũ, ngoài thời gian khởi động (D4).
- **Baseline để lại hàng nghìn đơn chưa thanh toán**, nên K2 chạy trong vòng 15–25 phút sau baseline có thể trượt ở bước chờ đợt bán kết thúc (lần 2 của D2), cùng nguyên nhân với K1 của Task 7.
- Các số của D2 và D3 dùng gauge 10 s; đỉnh ngắn hơn có thể bị bỏ sót.

### Cần đo lại trên máy local (Task 8)

Trên máy local (16 lõi), ghi `nproc`, `free -g` và `memory.swap.current` của container:

```bash
docker compose --profile observability --profile chaos down -v --remove-orphans
TELEMETRY_ENABLED=true docker compose --profile observability up -d --build
bash scripts/seed-demo.sh
export TELEMETRY_ENABLED=true
# D1 và D3: K3 rồi baseline ngay sau khi dựng stack
RESULT=k3-duplicate-checkout-phase-6-d1 bash scripts/k3-duplicate-checkout.sh
RESULT=checkout-baseline-phase-6-d1-d3-before bash scripts/k6/run-baseline.sh
bash scripts/pending-to-reserved.sh --shop 'Load test' 20
# Tempo: request /api/cart dài hơn 2 s, và mọi request dài hơn 5 s
curl -sG localhost:3200/api/search --data-urlencode 'q={name =~ ".*/api/cart.*" && duration > 2s}' \
  --data-urlencode start=$(date -d '-10 min' +%s) --data-urlencode end=$(date +%s) --data-urlencode limit=1000
curl -sG localhost:3200/api/search --data-urlencode 'q={resource.service.name="gateway" && duration > 5s}' \
  --data-urlencode start=$(date -d '-10 min' +%s) --data-urlencode end=$(date +%s) --data-urlencode limit=1000
# Prometheus: hàng đợi outbox, Full GC, thread, kết nối (đỉnh trong 10 phút)
for q in 'max by (service_name)(max_over_time(marketplace_outbox_unsent[10m]))' \
         'max by (service_name)(max_over_time(jvm_gc_pause_max_seconds{gc="MarkSweepCompact"}[10m]))' \
         'max by (service_name)(max_over_time(tomcat_threads_busy[10m]))' \
         'max by (service_name)(max_over_time(hikaricp_connections_pending[10m]))'; do
  curl -sG localhost:9090/api/v1/query --data-urlencode "query=$q" | jq -c '.data.result[] | [.metric.service_name, .value[1]]'
done
for c in gateway order inventory cart; do
  id=$(docker ps -qf name=marketplace-microservices-$c-1 --no-trunc)
  echo "$c $(cat /sys/fs/cgroup/system.slice/docker-$id.scope/memory.current) $(cat /sys/fs/cgroup/system.slice/docker-$id.scope/memory.swap.current)"
done
# D4: phần 2 của demo năm lần (hoặc cả demo năm lần), kèm log của group coordinator
for i in 1 2 3 4 5; do bash scripts/demo-outage-recovery.sh; done
docker compose logs kafka | grep 'group order-service' | grep -E 'Preparing to rebalance|has failed|Stabilized'
# D2: K2 trên volume sạch hoặc sau khi hàng đợi hết hạn đã rút, ba lần, rồi đọc lại các truy vấn ở trên
for i in 1 2 3; do RESULT=k2-flash-sale-redis-phase-6-d2-local-$i bash scripts/k2-flash-sale.sh redis; done
```

Cụ thể: D3 (`marketplace_outbox_unsent` có vượt 100 khi p99 tăng không), D1 (có request `/api/cart` dài hơn 2 s không, và Full GC của cart), D4 (có lần nào ra 89 s không), D2 (Full GC và swap trên máy local; nếu không có, khoảng hở trước span server có còn khi CPU không bão hoà không). Số liệu runner ở trên không dùng để đổi mặc định nào.

## Đính chính và trạng thái (Task 9, 2026-12-19)

- **Đính chính "máy local (16 lõi)"** ở hai mục "Cần đo lại trên máy local" trên: số lõi của máy local là giả định lấy từ journal 5c, chưa kiểm chứng cho lần đo này. Khi đo, ghi `nproc`, `free -g` của máy thật và dùng số đó; không coi máy local là 16 lõi.
- **Giai đoạn 6 đã xây xong, chờ đo trên máy local.** Mọi số đo trong journal này là của runner GitHub Actions (4 lõi, 15 GiB). Việc còn phải đo gom ở hai mục "Cần đo lại trên máy local" (Task 7: chi phí telemetry, K1–K6; Task 8: D1–D4, bộ nhớ và swap của container). README giữ trạng thái 5/8 cho tới khi có số đo đó.
- Lần kiểm tra cuối của Task 9, cũng trên runner đó (4 lõi, 15 GiB): `docker compose --profile observability down -v`, `./mvnw -B verify` (BUILD SUCCESS, 562 test, 11 phút 25 giây), rồi `TELEMETRY_ENABLED=true SHIPPING_DISPATCH_DELAY=2s SHIPPING_DELIVERY_DELAY=2s docker compose --profile observability up -d --build --wait`. Lần đầu `seed-demo.sh` trượt ngay sau khi stack báo healthy: `SEED FAILED: PUT /api/inventory/…: expected 200, got 503` (`/fallback/inventory`; breaker `inventory` của gateway ghi 1 lời gọi lỗi, vẫn đóng). Nguyên nhân chưa xác định; Tempo không có trace nào dài hơn 1 s trong khoảng đó, có thể vì `lgtm` chưa sẵn sàng nhận. Chạy lại cả chuỗi khoảng hai phút sau, không làm gì khác: `SEED OK`, `SMOKE OK`, `TRACE OK` (49 span, đủ tám service, chờ outbox lâu nhất 197 ms), `DASHBOARDS OK: 31 queries`.

## Đính chính (2026-12-19)

- **K5, "trễ tới một phút"** ở phần đọc dashboard "Service" là nói quá. Ảnh `docs/images/phase-6-k5.png` cho thấy thanh breaker `gateway / inventory` vẫn đỏ tới hết khoảng nhìn, dù breaker đóng lúc khoảng 05:15:10 (khoảng 80 giây trước đó). Dashboard hiện chưa cho thấy lúc sự cố kết thúc; đây là số đo trên runner, chưa đo trên máy local.
- **Dạng lưu của ngữ cảnh trace** (ADR-008): chưa kiểm chứng rằng Debezium Outbox Event Router đọc đúng dạng JSON `{"traceparent":"00-…"}`; xem đính chính trong ADR.
