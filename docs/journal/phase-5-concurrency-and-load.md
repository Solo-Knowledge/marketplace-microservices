# Giai đoạn 5 — Đồng thời và tải cao

Giai đoạn 5 chia ba mốc (5a, 5b, 5c), mỗi mốc một phần trong journal này. Thiết kế: [spec giai đoạn 5](../superpowers/specs/2026-12-12-giai-doan-5-dong-thoi-va-tai-cao-design.md). Lý do các quyết định: [ADR-007](../adr/0007-what-counts-as-a-duplicate-checkout.md) (thế nào là checkout trùng). Mốc 5b và 5c chưa làm.

## 5a — Redis, Cart và chống checkout trùng

### Đã xây

- **Redis** (`redis:8.12.2-alpine`, cổng 6379, volume `redisdata`): AOF `everysec`, `maxmemory 200mb` với `noeviction`, ACL trong `redis/users.acl` (user `default` tắt, `healthcheck` chỉ `PING`, `cart` chỉ chạm khoá `cart:*` và không có lệnh nguy hiểm).
- **`cart-service`** (cổng 8088): giỏ nằm trong Redis; mọi thay đổi là một Lua script nên nguyên tử, tăng **phiên bản giỏ** và ghi phiên bản đó lên dòng vừa đổi (`changedAtVersion`). `GET /api/cart` còn trả được các dòng khi Catalog chết (`detailsUnavailable`); thêm sản phẩm khi Catalog chết thì `503`. `GET /internal/carts/{buyerId}` cho Order. Consumer `OrderPlaced` chỉ xoá những dòng không đổi kể từ lúc checkout.
- **Monolith** mất module cart và Kafka; chỉ còn Catalog. Gateway chuyển `/api/cart/**` sang cart-service. Client Keycloak mới `marketplace-cart`.
- **Order**: checkout đọc giỏ từ cart-service, ghi `(người mua, phiên bản giỏ)` và `Idempotency-Key` vào bảng `checkouts` cùng transaction với việc tạo đơn; checkout trùng nhận lại đúng bộ đơn cũ (`200`, `Idempotent-Replayed: true`). Mọi event của Order có thêm `cartVersion`.
- **Script**: [`k3-duplicate-checkout.sh`](../../scripts/k3-duplicate-checkout.sh) (k6), `smoke.sh` kiểm tra một checkout được gửi lại, `k6-duplicate-replay.sh` có group `cart-service` thay cho monolith, `run-baseline.sh` nhận biến `RESULT`.

### Quyết định trong lúc làm

Quyết định của người lập kế hoạch (ghi trong plan và spec) và những chỗ phát sinh khi làm:

- **ADR-007 viết ở 5a**, sớm hơn mục 8 của spec (xếp nó vào 5b), vì nó ghi lại đúng những gì 5a xây.
- **Phiên bản giỏ không bao giờ lùi.** Khi khoá phiên bản mất (Redis mất phần AOF chưa ghi), script đặt nó bằng giờ hiện tại (mili giây) trước khi `INCR`. Nếu không, một giỏ mới có thể trùng `(người mua, phiên bản)` với một checkout cũ và nhận nhầm bộ đơn cũ.
- **Thứ tự tra cứu**: khoá trước, giỏ sau (mục 7.2). Gửi lại cùng khoá sau khi giỏ đã xoá nhận lại bộ đơn cũ chứ không phải `422`.
- **Không có "cùng khoá khác nội dung thì 422"**: checkout không có body, giỏ đổi vì lần đầu đã thành công.
- **Trả lại trạng thái hiện tại** của các đơn, không phải bản chụp lúc đầu.
- **Dòng `checkouts` giữ mãi**, không dọn.
- **Giỏ chính nằm ở Redis** (spec 4.9), không phải PostgreSQL; chấp nhận mất tới khoảng một giây ghi khi Redis chết.
- **Bulkhead của order-service tới cart-service và monolith nâng từ 20 lên 100** (tìm ra khi chạy K3, xem dưới). Mặc định 20 là đủ cho baseline 20 người mua (mỗi người một request một lúc), nhưng K3 giữ 75 checkout trong cùng một lúc.

### Số liệu

Chạy trên một máy 2 vCPU (runner GitHub Actions) với toàn bộ stack (15 container) trên cùng máy, k6 cũng chạy trên máy đó. Giai đoạn 4 đo trên máy khác, nên so sánh tuyệt đối chỉ để tham khảo.

**K3** (`scripts/k3-duplicate-checkout.sh`): 15 người mua, 20 vòng mỗi người (300 vòng); mỗi vòng 5 checkout cùng lúc (2 cùng `Idempotency-Key`, 3 không có header).

```
K3 OK: rounds=300 checkouts_created=300 checkouts_replayed=1192 checkouts_empty_cart=8 checkout p50=936.0 ms p95=2751.4 ms p99=4355.9 ms
```

| Số liệu | Giá trị |
|---|---|
| Vòng | 300 |
| Request checkout gửi | 1.500 |
| `checkoutId` tạo ra | 300 (đúng một mỗi vòng) |
| Trả lại kết quả cũ (`Idempotent-Replayed`) | 1.192 |
| `422` giỏ rỗng (không khoá, đến sau khi giỏ đã xoá) | 8 |
| Database `orders` | 300 đơn, 300 `checkout_id` khác nhau, 300 dòng `checkouts` |
| Độ trễ checkout (5 request cùng lúc cho mỗi người) | p50 936,0 ms, p95 2.751,4 ms, p99 4.355,9 ms |

Độ trễ này không phải độ trễ của một checkout riêng lẻ: mỗi người bắn 5 request cùng lúc nên 75 request cùng chạy trên 2 vCPU. Con số cho biết hệ thống chịu được, không dùng để so với baseline.

**Hai lần chạy K3 đầu thất bại**, và đó là kết quả đúng của bài đo:

1. Lần 1 (bulkhead 20): 25 request không trả `200` hay `422` (`503` do bulkhead), `one_checkout_per_round` 91,67% (275/300 vòng), `checkouts_created` 299. Log của Order: `Bulkhead 'cart' is full`.
2. Sau khi nâng bulkhead `cart` lên 100, lần 2: `one_checkout_per_round` 93,67%. Log: `Bulkhead 'monolith' is full` (Order tra sản phẩm ở Catalog cho mỗi checkout không phải trả lại kết quả cũ). Nâng cả hai lên 100, lần 3 đạt.

K3 không bao giờ tạo hai bộ đơn trong một vòng; mọi lần thất bại là `503` (không tạo gì), không phải đơn trùng.

**Baseline checkout** (`scripts/k6/run-baseline.sh`, 20 người mua, 3 phút), so với giai đoạn 4:

| | p50 | p95 | p99 | Checkout/giây (120 s ổn định) |
|---|---|---|---|---|
| Giai đoạn 4 | 13,3 ms | 25,0 ms | 51,1 ms | ≈ 85 |
| 5a, lần chạy 2 (sạch) | 48,1 ms | 105,0 ms | 136,8 ms | ≈ 61 (7.365 checkout) |
| 5a, lần chạy 1 (bị nhiễu) | 117,2 ms | 233,2 ms | 318,8 ms | ≈ 36 (4.348 checkout) |

- **Lần chạy 2** không vi phạm threshold nào: 9.933 vòng, mọi checkout `200` và `PENDING`, mọi giỏ rỗng trong 5 s.
- **Lần chạy 1** chạy ngay sau K3 và **vi phạm** hai threshold: 1 checkout trả lỗi (`RestClientException: Request cancelled` khi đọc giỏ từ cart-service; lúc đó Order không bắt loại lỗi này nên trả `500` thay vì `503`; đã sửa sau đánh giá cuối, xem dưới) và 12 giỏ chưa rỗng sau 5 s. Load trung bình của máy lúc đó lên tới 19 trên 2 vCPU; tôi cho rằng nguyên nhân là phần dồn lại của K3, nhưng chưa kiểm chứng. Lần chạy 2 bắt đầu sau khi load về khoảng 4.
- **Trên runner CI, mục tiêu "không chậm hơn giai đoạn 4 quá vài mili giây" (spec 9.3) không đạt**: p95 chậm hơn khoảng 80 ms. Nhưng giai đoạn 4 không đo trên runner, nên hai con số không so được với nhau. Lần đo lại trên máy local (xem dưới) cho thấy mục tiêu đạt.

#### Đo lại trên máy local (2026-12-13)

Máy giống lần đo giai đoạn 4 (WSL2, khoảng 15 GB RAM, 16 nhân, mọi container trên một máy), chạy trên `main` tại `e99becd`, có cả fix wave `RestClientException`. Quy trình: `docker compose up -d --build` trên volume trống, `seed-demo.sh`, `smoke.sh`, `k6-duplicate-replay.sh`, `demo-outage-recovery.sh` (cả bốn đều xanh), rồi mới chạy load test.

| | p50 | p95 | p99 | Checkout/giây (120 s ổn định) |
|---|---|---|---|---|
| Giai đoạn 4 | 13,3 ms | 25,0 ms | 51,1 ms | ≈ 85 |
| 5a local, máy rảnh (load < 3) | 14,5 ms | 24,7 ms | 46,9 ms | ≈ 62 (11.294 checkout) |
| 5a local, ngay sau K3 đầu tiên | 16,4 ms | 41,3 ms | 80,6 ms | ≈ 60 (11.208 checkout) |

- **Mục tiêu độ trễ checkout (spec 9.3) đạt trên máy này**: p95 24,7 ms so với 25,0 ms. Thêm bước chống trùng và một chặng sang cart-service không làm checkout chậm đi đáng kể. Throughput thấp hơn giai đoạn 4 (62 so với 85 vòng mỗi giây), chưa phân tích. Ở cả hai giai đoạn, mỗi vòng đều chờ giỏ rỗng, nên nghi vấn là thời gian giỏ được xoá (đi qua outbox, Kafka rồi cart-service) dài hơn.
- **K3** chạy ba lần, lần nào cũng `K3 OK`: 300 vòng, 300 `checkoutId`, 1.200 lần trả lại kết quả cũ, 0 request lỗi. Lần đầu (stack vừa khởi động) p95 526,2 ms, p99 1.522,9 ms; các lần sau p95 64–120 ms.
- **Baseline chạy ngay sau K3 đầu tiên lại vi phạm `carts_emptied_within_5s`** (13.652/13.656). Lần chạy 1 trên CI cũng có triệu chứng này. Bốn request `GET /api/cart` treo tới read timeout 10 s của gateway, nên bốn giỏ không kịp rỗng trong 5 s. Không còn checkout nào trả `500`: fix wave đã có tác dụng dưới tải. Xem "Giới hạn đã biết" để biết vì sao các request treo.
- Chạy lại cùng chuỗi đó (K3 rồi baseline ngay sau) lần thứ hai thì **không tái hiện được**: 14.182/14.182 giỏ rỗng, 0 request lỗi.
- **Giỏ khi Catalog chết**, kiểm tra qua API (tắt monolith): `GET /api/cart` trả `200` với `detailsUnavailable: true`; `PUT /api/cart/items/{id}` và checkout trả `503`.

### Nợ đã trả

- **"Dòng mới thêm lại bị xoá"** (nợ của 4a): người mua thêm lại đúng sản phẩm vào giỏ trước khi `OrderPlaced` tới thì dòng mới giờ được giữ, nhờ `changedAtVersion ≤ cartVersion` (`orderPlaced_lineChangedAfterCheckout_isKept`; trên stack thật trong `k6-duplicate-replay.sh`).
- **K3, checkout trùng** (nợ của 4a): đơn trùng khi checkout lại trong khoảng trễ của outbox. Test `checkoutTwiceAtOnce_createsOrdersOnce`, `checkout_sameCartVersionAgain_replaysTheSameOrders`, `checkout_differentKeysSameCartAtOnce_createsOrdersOnce`, `checkout_sameKeyAfterCartCleared_replaysWithoutReadingTheCart`, và `k3-duplicate-checkout.sh` trên stack thật.

- **Lỗi đọc phản hồi `RestClientException`** (ví dụ `Request cancelled` khi hết read timeout lúc đang đọc body): `Carts` và `Monolith` giờ đổi thành `503`, retry cũng thử lại loại lỗi này (trừ `HttpClientErrorException` 4xx, vẫn đi thẳng ra như trước); `Catalog` của cart-service đổi thành `CatalogUnavailableException`, giỏ trả `detailsUnavailable=true`. Test dùng WireMock `MALFORMED_RESPONSE_CHUNK`. Đã chạy lại load test trên local (2026-12-13): K3 và baseline không còn `500`.

### Giới hạn đã biết của 5a

- **Sửa giỏ trong khoảng trễ của outbox rồi checkout lại thì dòng cũ bị đặt lần nữa** (ADR-007). Cửa sổ vài trăm mili giây và cần một thao tác sửa giỏ xen giữa.
- **Request thua cuộc đua phiên bản giỏ với một `Idempotency-Key` mới thì không ghi khoá đó**; gửi lại với khoá đó sau khi giỏ đã xoá nhận `422` (ADR-007).
- **Bulkhead 100** chỉ vừa cho K3 (75 request cùng lúc); chưa có cơ sở nào khác cho con số này.
- **Redis mất tới khoảng một giây ghi khi chết** (AOF `everysec`): giỏ có thể mất vài thay đổi cuối. Phiên bản giỏ thì không lùi.
- **Độ trễ checkout cao hơn giai đoạn 4 chỉ thấy trên runner CI.** Trên cùng loại máy với lần đo giai đoạn 4 thì ngang nhau (bảng đo lại trên local). Throughput thấp hơn, chưa phân tích.
- **Thỉnh thoảng `GET /api/cart` treo tới timeout 10 s của gateway**, khi stack vừa khởi động mà đã chịu tải nặng (ngay sau K3 đầu tiên). Thấy trong lần chạy đầu trên local và chưa tái hiện được theo ý muốn. Lần chạy 1 trên CI có cùng triệu chứng (giỏ chưa rỗng sau 5 s, cộng một lần `Request cancelled` khi đọc giỏ), nhưng không ghi lại thời gian của các request đó. Không service nào ghi log về các request này. Timeout đã cấu hình của cart-service (Redis 1 s, Catalog 2 s) không giải thích được việc chờ 10 s. Nghi vấn, chưa kiểm chứng: lời gọi lấy token client-credentials hoặc tải JWKS tới Keycloak không có timeout riêng. Tìm nguyên nhân cần metrics và tracing (giai đoạn 6).
- **CI:** `test`, `plan-runner` và `compose-smoke` xanh trên PR của 5a (2026-12-12).
- **Chưa kiểm chứng**: giao diện web (trang giỏ không có chi tiết sản phẩm khi Catalog chết) chưa được xem bằng mắt trên trình duyệt. API bên dưới đã được kiểm tra trên stack thật (đo lại trên local).
