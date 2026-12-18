# Giai đoạn 5 — Đồng thời và tải cao

Giai đoạn 5 chia ba mốc (5a, 5b, 5c), mỗi mốc một phần trong journal này. Thiết kế: [spec giai đoạn 5](../superpowers/specs/2026-12-12-giai-doan-5-dong-thoi-va-tai-cao-design.md). Lý do các quyết định: [ADR-007](../adr/0007-what-counts-as-a-duplicate-checkout.md) (thế nào là checkout trùng) và [ADR-006](../adr/0006-redis-as-the-flash-sale-gate.md) (Redis làm cổng chặn flash sale, bảng so sánh bốn chiến lược).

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

## 5b — Flash sale, rate limit và bảng so sánh

### Đã xây

- **Đợt sale trong Inventory.** Người bán tạo đợt (giá sale, `quota` 1–1.000, giờ bắt đầu và kết thúc); tạo đợt chuyển `quota` từ `available` sang `flash_sales.remaining` (ngăn riêng). Một job mỗi giây mở và đóng đợt; hết đợt, phần còn lại về `available`. Trạng thái đọc ra ngoài tính theo giờ hiện tại, không chờ job.
- **Giành suất, bốn chiến lược** (`FLASH_SALE_CLAIM_STRATEGY`, mặc định `redis`): Lua script trong Redis, hoặc `pg-pessimistic`, `pg-optimistic`, `pg-atomic` trong PostgreSQL. Cùng ngữ nghĩa (`CLAIMED`/`USED`/`RETURNED`, tối đa một lần giành mỗi người mỗi đợt, `ALREADY_USED`), cùng một hợp đồng test. Job mỗi 30 s trả suất `CLAIMED` quá 2 phút (sau đó rút còn mỗi 5 s, quá 30 s, và "Mua ngay" thất bại thì trả suất ngay; xem dưới).
- **"Mua ngay" ở Order** (`POST /api/flash-sales/{id}/orders`): giành suất ở Inventory trước (người thua nhận `409 SOLD_OUT`, không có đơn), người thắng có đơn `PENDING` giá sale rồi đi qua cùng Saga. Hạn thanh toán 5 phút (`ORDER_FLASH_SALE_PAYMENT_DEADLINE`); đơn quá hạn mở lại suất nếu đợt còn chạy.
- **Rate limit ở gateway**, tự viết trên Redis (token bucket bằng Lua), theo `sub` của token, chung một bucket cho `POST /api/checkout`, `POST /api/flash-sales/*/orders` và `POST /api/orders/*/pay`: 5 request mỗi giây, cho dồn 10 (`GATEWAY_RATE_LIMIT_PER_SECOND`, `GATEWAY_RATE_LIMIT_BURST`, `GATEWAY_RATE_LIMIT_ENABLED`). Vượt thì `429` ProblemDetail kèm `Retry-After`.
- **Web:** khung flash sale ở trang sản phẩm (giá sale, đồng hồ đếm ngược, nút "Mua ngay"), form tạo đợt cho người bán, nhãn "Flash sale" ở trang đơn.
- **Redis** có thêm user `inventory` và `gateway` (ACL).
- **Script:** [`k2-flash-sale.sh`](../../scripts/k2-flash-sale.sh) (k6), `smoke.sh` có đoạn flash sale và đoạn rate limit, `k3-duplicate-checkout.js` giãn mỗi vòng tối thiểu 1,2 s để nằm dưới rate limit.

### Quyết định trong lúc làm

- **Redis là cổng chặn, PostgreSQL là nguồn sự thật** ([ADR-006](../adr/0006-redis-as-the-flash-sale-gate.md)): bộ đếm riêng, tách khỏi `remaining`; bộ đếm sai thì nhiều nhất là nhận dư một suất.
- **Giành suất trước khi tạo đơn**, nên người thua không tạo đơn và không tạo message Kafka. Thứ tự này là quyết định của người viết spec.
- **Mỗi lần giành có trạng thái**, thêm sau bước review của spec: `CLAIMED` (suất được giữ nhưng chưa có đơn), `USED`, `RETURNED`. Nhờ vậy job trả suất rơi và `ReleaseStock` không cộng hai lần.
- **Thứ tự khoá dòng** `reservations` → `flash_sales` → `stock_items` ở mọi đường đi, để tránh deadlock.
- **Trả hàng (`ReleaseStock`) quyết định đợt còn chạy hay đã kết thúc theo giờ hiện tại**, không theo cột `status`: nếu `endsAt` đã qua mà job chưa chạy thì suất về `available` ngay. Kế toán vẫn khớp, vì job sau đó chỉ trả `remaining`.
- **Ba chiến lược PostgreSQL dùng bảng đếm riêng** (`flash_sale_counters`, `flash_sale_claims`), không cột trong `flash_sales`, để phiên bản lạc quan của bộ đếm không va với Saga cập nhật `remaining`.
- **Rate limit tự viết**, không thêm thư viện: một Lua script, một key mỗi người, thời gian truyền vào làm tham số. Redis không trả lời thì cho qua.
- **`smoke.sh` bắn 11 checkout cùng lúc** thay vì tuần tự: bucket hồi 5 token mỗi giây nên vòng lặp tuần tự trên runner chậm "kiếm lại" token và request thứ 11 không bị từ chối.
- **K3 giãn mỗi vòng tối thiểu 1,2 s**: 5 checkout mỗi 1,2 s nằm dưới 5 request mỗi giây mỗi người, và loạt 5 nằm trong mức dồn 10.
- **`k2-flash-sale.sh` có một bước khởi động (warm-up)** không có trong mô tả ban đầu: một đợt sale 3 suất trên sản phẩm khác, 3 vòng, mỗi vòng 20 người mua bấm cùng lúc; rồi chờ load trung bình 1 phút xuống dưới 3 (tối đa 3 phút). Lý do ở "Số liệu" bên dưới.

### Số liệu

Mọi con số dưới đây đo trên **một runner GitHub Actions 2 vCPU, 7,9 GB RAM, toàn bộ stack (15 container) và k6 (1.000 VU) trên cùng máy**, runner dùng chung nên nhiễu. Không so được với số đo giai đoạn 4 hay lần đo local của 5a. Lấy từ `scripts/k6/results/` và đầu ra của script.

#### K2: bảng so sánh năm dòng

`bash scripts/k2-flash-sale.sh <chiến lược>`: 1.000 người mua (`k2-buyer-0001` … `k2-buyer-1000`, tạo qua Admin API của Keycloak), đợt 10 suất, giá sale 29,00, mở sau 15 s và kéo dài 90 s, hạn thanh toán 20 s. Người mua theo vai (chỉ số từ 0): `i % 10` bằng 0, 1, 2 thắng thì không thanh toán; bằng 5, thua thì bấm lại mỗi 2 s tới 5 s trước khi hết đợt; còn lại thắng thì thanh toán. Load trung bình 1 phút ngay trước khi k6 chạy: 2,77 đến 2,98 ở cả sáu lần.

| Chiến lược | Bán đúng 10 | `OUT_OF_STOCK` | Huỷ quá hạn | "Mua ngay" trả lời trong 2 s đầu (/s) | Người thắng p50 / p95 / p99 | Người thua p50 / p95 / p99 | `5xx` | Kết quả script |
|---|---|---|---|---|---|---|---|---|
| `redis` | có | 0 | 4 | 9,5 | 2.499 / 2.854 / 2.914 ms | 9,9 ms / 4.665 / 5.003 ms | 0 | `K2 FAILED` (threshold độ trễ) |
| `pg-pessimistic` | có | 0 | 1 | 53,0 | 408 / 656 / 687 ms | 13,2 ms / 2.260 / 2.618 ms | 1.164 | `K2 OK` |
| `pg-optimistic` | có | 0 | 4 | 116,0 | 368 / 932 / 934 ms | 13,2 ms / 3.017 / 3.836 ms | 1.608 | `K2 OK` |
| `pg-atomic` | có | 0 | 3 | 51,5 | 638 / 976 / 984 ms | 10,3 ms / 2.202 / 2.716 ms | 1.096 | `K2 OK` |
| `redis`, virtual threads | **không**: 5 `PAID` | 0 | 2 | 0,5 | 1.644 / 4.435 / 4.435 ms | 17,4 ms / 287 ms / 15.953 ms | 1.086 | `K2 FAILED: 5 orders are PAID, expected 10` |
| `redis`, virtual threads, chạy lại | có | 0 | 4 | 22,5 | 918 / 2.598 / 2.608 ms | 21,8 ms / 11.215 / 12.557 ms | 316 | `K2 FAILED` (threshold độ trễ) |

Dòng cuối là lần chạy lại (`k2-flash-sale-redis-virtual-rerun.json`), thêm vào vì lần virtual threads đầu không bán đủ 10; hai lần được giữ cả hai. Cột "Mua ngay trả lời trong 2 s đầu" là số request "Mua ngay" đã có câu trả lời trong 2 s đầu sau `startsAt`, chia 2. Số lượng request "Mua ngay" mỗi lần (kể cả bấm lại): 4.822, 4.811, 4.391, 4.923, 4.391, 4.299. Không lần nào có `429`.

Điều số liệu **nói được**:

- **Không bán vượt, kho khớp ở cả sáu lần** (database: `available + reserved + đã bán = 100`, `remaining = 0`, mỗi người mua tối đa một đơn của đợt, bộ đếm bằng 0 trước khi đợt kết thúc). Năm trong sáu lần có đúng 10 đơn `PAID`. Không lần nào có đơn `OUT_OF_STOCK`.
- **Hạn 5 phút rút còn 20 s và mở lại suất chạy đúng:** có 1 đến 4 đơn huỷ `PAYMENT_EXPIRED` mỗi lần, suất của chúng được người bấm lại giành và thanh toán (10 `PAID` mà vẫn có đơn huỷ).
- **Lần virtual threads đầu chỉ có 5 đơn `PAID`:** có 7 đơn cho 10 suất (5 `PAID`, 2 huỷ quá hạn). Nghi 3 suất đã giành mà đơn không tạo được (có 1.086 `5xx`), nằm ở `CLAIMED` tới hết đợt (lease 2 phút dài hơn thời gian còn lại), nên bộ đếm bằng 0 và người bấm lại không giành được. Tôi **không** kiểm tra trạng thái các lần giành trong database sau lần chạy đó, nên đây là giải thích hợp lý, chưa kiểm chứng. Đây là "suất bị rơi" của ADR-006 gặp ngoài đời. Lần chạy lại cùng cấu hình bán đủ 10, nên không kết luận được virtual threads làm hỏng việc.
  - **Kiểm chứng sau (13/12):** output của lần đó còn trong log của plan run: bộ đếm bằng 0 ba giây trước khi đợt kết thúc, nhưng database còn `remaining = 5` (95 = 90 hàng thường + 5 đơn vị trả về lúc kết thúc), tức **5** suất kẹt ở `CLAIMED`, không phải 3. Số đơn (7) bằng đúng số câu trả lời `200`, nên không có đơn nào được tạo mà người mua không biết: các suất kẹt là các lần giành mà "Mua ngay" trả `5xx` sau đó. Không phải do virtual threads: lần `redis` chạy thử 5 và 6 (không bật) cũng chỉ có 5 và 6 `PAID`. Tái hiện trên stack local bằng cách tạm dừng monolith rồi bấm "Mua ngay": `503`, bộ đếm giảm một, không có đơn, người sau nhận `SOLD_OUT`; bấm lại thì giành lại được suất của mình. Log của Order lần đó không được giữ, nên không biết bước nào sau khi giành đã hỏng (Inventory trả lời chậm hơn 2 s rồi breaker mở, monolith, hay ghi đơn); cả ba đều kẹt suất như nhau.
  - **Đã sửa:** "Mua ngay" thất bại sau khi giành (hay không biết Inventory đã giành chưa) thì Order trả suất ngay, nếu người mua chưa có đơn của đợt; thời hạn giữ suất rút từ 2 phút còn 30 s, job chạy mỗi 5 s. Chưa chạy lại K2 sau khi sửa. *(Đính chính 2026-12-18: đã chạy lại với `redis` ở 5c, đủ 10 đơn `PAID`; xem [số liệu 5c](#số-liệu-2).)*

Điều số liệu **không nói được**:

- **Không nói được chiến lược nào nhanh hơn.** Độ trễ ở 1.000 người bấm trong 1 s trên 2 vCPU là hàng đợi CPU. Các lần chạy `redis` trước khi sửa script (xem dưới) có người thua p95 từ 0,9 s tới 15,9 s với cùng cấu hình. Mỗi dòng chỉ chạy một lần.
- **Mục tiêu "nhanh" của spec 9.3 (người thua p95 < 50 ms, người thắng p95 < 100 ms) không đạt trên runner này**, ở lần `redis` chính thức (người thua p95 4,7 s, người thắng p95 2,9 s) lẫn hai lần virtual threads. Phần lớn người thua có câu trả lời nhanh (p50 9,9 ms); đuôi dài do hàng đợi.
- **Cột `5xx` của PostgreSQL không phải bằng chứng PostgreSQL kém hơn.** Trong khung 6 phút quanh lần `pg-atomic`, log order-service có 1.419 dòng `CircuitBreaker 'inventory' is OPEN`: lời gọi sang Inventory chậm hơn 2 s (`slow-call-duration-threshold`) trong cơn dồn 1.000 người, breaker mở 10 s, mọi "Mua ngay" trong khoảng đó nhận `503`. Tôi chỉ đếm dòng log này cho `pg-atomic`; các dòng khác là suy luận cùng cơ chế. Lần `redis` chính thức không có `5xx`, nhưng các lần `redis` chạy thử có (xem dưới).

**Bảy lần `redis` chạy thử trước khi có kết quả chính thức** (đầu ra giữ ở log tạm, không commit JSON); không lần nào bán vượt 10:

| Lần chạy | Thay đổi so với lần trước | `5xx` | Người thua p95 | `PAID` |
|---|---|---|---|---|
| 1 | script đầu tiên (chưa warm-up) | 828 | 9,57 s | 10 |
| 2 | chạy lại, vẫn chưa warm-up | 577 | 15,94 s | 10 |
| 3 | thêm warm-up và chờ load < 3 | 0 | 6,37 s | 10 |
| 4 | chạy lại | 978 | 0,94 s | 0 (10 đơn nhận `RESERVED` sau khoảng 11 s, vượt 10 s chờ của k6, nên không ai thanh toán) |
| 5 | chạy lại | 410 | 15,89 s | 5 |
| 6 | chạy lại | 774 | 2,16 s | 6 |
| 7 | người bấm lại không dừng khi nhận `5xx` (sửa lỗi script 2 bên dưới) | 3 | 10,26 s | 10 |

Lần chính thức (lần thứ tám) sau khi sửa lỗi script 1 bên dưới: 0 `5xx`, người thua p95 4,67 s, 10 `PAID`. Ở lần 5 và 6, mỗi lần còn 4 đến 5 suất mở lại mà không ai giành lại, nghi là do người bấm lại dừng khi nhận `5xx` lúc breaker mở (lỗi script 2; suy luận từ việc lần 7 sau khi sửa thì đủ 10); không kiểm tra thêm. Lần 1 đến 7 đều có thêm một request `401` do lỗi script 1.

**Hai lỗi của chính script k6, tìm ra khi chạy và đã sửa:**

1. Chỉ số người mua tính từ `__VU - 1`, nhưng phiên bản đầu của script có thêm một scenario `observer` với một VU, nên có một VU buyer mang số 1001 và dùng `tokens[1000]` (không tồn tại): một request `401` mỗi lần. Sửa: một scenario 1.001 VU, VU cuối là người quan sát.
2. Người mua vai "bấm lại" chỉ bấm lại khi nhận `409`; nhận `5xx` thì dừng. Người thật bấm lại khi gặp lỗi. Sửa: bấm lại cho tới khi thắng.

**Khởi động:** lần chạy 1 và 2 ngay sau khi tạo lại container, trước khi có bước warm-up, có 828 và 577 `5xx`. Bước warm-up và bước chờ load < 3 giảm nhưng không hết `5xx` (lần 3: 0, lần 4: 978). Phát hiện này đáng giữ: **breaker `inventory` của Order (cửa sổ 20 lời gọi, mở khi 50% chậm quá 2 s) mở ngay trong cơn dồn khi máy có ít nhân**; các số 20, 2 s và bulkhead 200 chưa được chỉnh cho tải flash sale.

#### Checkout thường có rate limit (5b)

Chạy ở Task 8, trên runner này, **load trung bình khoảng 6,5 lúc bắt đầu, cao hơn 3 mà brief yêu cầu**, và chỉ một lần:

| | p50 | p95 | p99 | Checkout/giây (120 s ổn định) |
|---|---|---|---|---|
| 5a, lần chạy sạch trên runner | 48,1 ms | 105,0 ms | 136,8 ms | ≈ 61 |
| 5b, runner, load ≈ 6,5 | 195,0 ms | 350,8 ms | 434,3 ms | 24 (2.880 checkout) |

Mọi vòng `200 PENDING`, mọi giỏ rỗng trong 5 s, 0 request lỗi, không `429`. **Chậm hơn 5a gấp bốn lần, nhưng không kết luận được** rate limit hay flash sale làm chậm checkout: load của máy gấp hơn đôi, và không có lần chạy sạch để so (đã ghi: `checkout-baseline-phase-5b.json`).

#### K3 (5b)

`k3-duplicate-checkout.sh` sau khi gateway có rate limit và vòng K3 được giãn 1,2 s: 300 vòng, 300 `checkoutId`, 1.189 lần trả lại kết quả cũ, 11 `422` giỏ rỗng, 0 request `429`; độ trễ checkout (5 request cùng lúc cho mỗi người) p50 1.739,7 ms, p95 3.629,3 ms, p99 4.116,1 ms trên runner đang quá tải (`k3-duplicate-checkout-phase-5b.json`). Không so được với 5a (p50 936,0 ms, p95 2.751,4 ms, p99 4.355,9 ms): hai lần chạy khác điều kiện máy.

### Nợ đã trả

- **K2 của giai đoạn 4** (tạo 1.000 đơn rồi huỷ 990): giờ người thua bị từ chối sau một lời gọi Inventory, không tạo đơn. Trên stack thật, K2 có đúng 10 đơn `PAID` ở năm trong sáu lần chạy, không bán vượt ở cả sáu; sáu lần đều không có đơn `OUT_OF_STOCK`.
- **"Tắt rate limit khi cần":** `GATEWAY_RATE_LIMIT_ENABLED=false`.

### Giới hạn đã biết của 5b

- **Rate limit đọc `sub` từ token mà không kiểm tra chữ ký.** Gateway không xác thực (các service phía sau mới xác thực); nó chỉ giải mã phần payload của JWT để lấy khoá bucket. Một kẻ gửi token giả mang `sub` của người khác lấy token từ bucket của người đó, nên có thể làm người kia nhận `429` (request giả sau đó bị service trả `401`, nhưng token đã bị trừ). Chấp nhận được cho đồ án; production kiểm tra chữ ký trước khi tính giới hạn.
- **Redis chết thì rate limit cho qua** (không có giới hạn nào). Chủ ý: giới hạn bảo vệ service, không được trở thành lý do không ai checkout được. Log của gateway có cảnh báo "Rate limit skipped, Redis did not answer", và đã thấy 3 đến 22 dòng như thế trong các lần K2 khi Redis trả lời chậm.
- **Bulkhead 200 tới Inventory chỉ có K2 làm căn cứ** (bằng số thread mặc định của Tomcat, để bulkhead không từ chối trước thread pool). K2 trên runner 2 vCPU cho thấy breaker mở trước khi bulkhead đầy; chưa có máy lớn hơn để đo con số đúng.
- **Redis chết thì giành suất trả `503`**; không có đường lùi sang PostgreSQL. Chọn `pg-*` là cấu hình, không phải dự phòng.
- **Suất bị rơi, bộ đếm nhận dư một suất, người thắng bị huỷ oan khi đợt kết thúc lúc lần giành còn `CLAIMED`** (ADR-006). Lần virtual threads đầu của K2 đã gặp suất rơi (5 suất); nay "Mua ngay" thất bại thì trả suất ngay và thời hạn giữ suất còn 30 s, nhưng Order chết giữa chừng vẫn giữ suất tới 35 s.
- **Độ trễ K2 chưa đạt mục tiêu "nhanh"** (spec 9.3) và chưa có số trên máy lớn hơn. Cần chạy lại trên máy local nhiều nhân, mỗi dòng nhiều lần.
- **Mỗi dòng của bảng so sánh chỉ chạy một lần** (riêng virtual threads hai lần). Không có khoảng tin cậy.
- **Chưa kiểm chứng:** giao diện web của 5b (khung sale, đồng hồ đếm ngược, form người bán) chưa được xem bằng mắt trên trình duyệt; nhật ký task 5 liệt kê những gì cần kiểm tra.

## 5c — Tách Catalog, monolith biến mất

### Đã xây

- **`catalog-service`** (cổng 8089, database và user `catalog`, `mem_limit` 384 MB) nhận nguyên code Catalog của monolith; hợp đồng HTTP của `/api/**` và `/internal/products…` không đổi.
- **Module `monolith`, container `monolith` và database `marketplace` bị xoá.** Spring Modulith, bảng `event_publication` và `ModularityTests` đi theo.
- **Gateway** liệt kê đúng các đường dẫn Catalog; route `/api/**` mặc định bị xoá. `GATEWAY_DEFAULT_TIMEOUT` thay `GATEWAY_MONOLITH_TIMEOUT`.
- **Cart, Order, Inventory** đổi địa chỉ sang `CATALOG_URL`; client `Monolith` của Order thành `Catalog`.
- **Script**: `demo-outage-recovery.sh` tắt `catalog` và kiểm tra thêm giỏ vẫn mở được khi đó; `smoke.sh` kiểm tra đường dẫn lạ `404` và token người dùng gọi thẳng `/internal/products` nhận `403`.

### Quyết định trong lúc làm

- **Migration viết gọn thành một file `V1__create_catalog.sql`**, không chép V1–V13 của monolith. Giữ nguyên tên ràng buộc `fk_products_shop` vì `ProductService` dựa vào nó để trả `404`.
- **Bỏ `ProductCreated`**: không còn ai nghe (inventory tạo dòng tồn kho khi người bán đặt lần đầu).
- **Đường dẫn `/api/**` lạ trả `404`** thay vì rơi vào Catalog.
- **User quản trị PostgreSQL đổi thành `postgres`** (trước là `marketplace`, cùng tên với database bị xoá). `POSTGRES_PASSWORD` giờ chỉ là mật khẩu quản trị.
- **Test `502` của gateway cần WireMock chỉ nói HTTP/1.1.** Client mặc định nâng cấp lên h2c, ở đó WireMock không cắt được kết nối và tự trả `500`. Tomcat của Catalog nói HTTP/1.1 nên đó là đúng cái production gặp.

### Số liệu

Đo ngày 2026-12-18 trên máy local: WSL2, 16 nhân, 15 GB RAM, mọi container và k6 trên cùng máy, volume trống lúc dựng stack (`docker compose down -v --remove-orphans` rồi `up -d --build`). `smoke.sh`, `seed-demo.sh`, `demo-outage-recovery.sh` và `k6-duplicate-replay.sh` đều xanh trước khi đo. Không so được với số 5b (runner 2 vCPU).

| Số liệu | Giá trị |
|---|---|
| RAM của catalog (`docker stats`, sau các script trên) | 260 MiB / 384 MiB |
| Kafka tắt: đơn sang `RESERVED` sau khi bật lại | 3 s |
| Order bị `kill`: đơn sang `RESERVED` sau khi bật lại | 89 s |
| Catalog tắt: healthy sau khi bật lại | 7 s |
| Order tắt: healthy sau khi bật lại | 9 s |

Lần đo giai đoạn 4 cho 43 s khi Order bị `kill`; lần này 89 s. Chưa phân tích: thay đổi của Order ở 5c chỉ là đổi tên client, và chỉ chạy một lần.

**K3** (`k3-duplicate-checkout-phase-5c.json`):

```
K3 OK: rounds=300 checkouts_created=300 checkouts_replayed=1195 checkouts_empty_cart=5 checkout p50=183.0 ms p95=360.5 ms p99=419.4 ms
```

**K2 với `redis`**, không virtual threads (`k2-flash-sale-redis-phase-5c.json`), một lần chạy, load trung bình 1 phút ngay trước k6 là 2,84:

| Số liệu | Giá trị |
|---|---|
| Đơn của đợt | 12: 10 `PAID`, 2 `PAYMENT_EXPIRED`, 0 `OUT_OF_STOCK` |
| Kho | `available + reserved` = 90, đã bán 10, `remaining` 0, bộ đếm trước khi hết đợt 0 |
| Request "Mua ngay" | 5.007; 0 `5xx`, 0 `429` |
| Người thắng p50 / p95 / p99 | 224 / 278 / 282 ms (mục tiêu p95 < 100 ms: **không đạt**) |
| Người thua p50 / p95 / p99 | 9 ms / 1.418 ms / 1.515 ms (mục tiêu p95 < 50 ms: **không đạt**) |

Script in `K2 FAILED` chỉ vì hai ngưỡng độ trễ; mọi kiểm tra về đơn và kho đều đạt. Máy 16 nhân nhanh hơn runner nhiều (người thắng p95 2,9 s ở 5b) nhưng vẫn chưa tới mục tiêu. Chưa tách được phần nào do k6 và stack chung máy.

### Nợ đã trả

- **Monolith** không còn: mỗi service một module, một database.
- **Gateway chuyển mọi `/api/**` không khớp vào một backend**: giờ đường dẫn lạ trả `404`.

### Giới hạn đã biết của 5c

- **Route Catalog ở gateway chưa có circuit breaker** (route Cart cũng vậy).
- **Chưa kiểm chứng:** giao diện web (trang sản phẩm, shop của người bán, giỏ, khung flash sale) chưa được xem bằng mắt trên trình duyệt.

