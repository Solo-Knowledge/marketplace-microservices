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
