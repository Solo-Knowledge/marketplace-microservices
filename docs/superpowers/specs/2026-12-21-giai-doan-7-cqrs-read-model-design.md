# Thiết kế: Giai đoạn 7 — CQRS và read model

- Ngày: 2026-12-21
- Trạng thái: mốc 7a và 7b đã xây xong (2026-12-21); giai đoạn 🟨 vì tiêu chí 4 của 7a chờ người kiểm tra trên trình duyệt; số đo trên runner, cần đo lại trên máy local (xem [journal](../../journal/phase-7-cqrs-read-model.md), [ADR-009](../../adr/0009-postgresql-for-the-order-read-model.md))
- Liên quan: [thiết kế tổng](2026-12-08-marketplace-microservices-design.md) (6.3.2, 7 "Giai đoạn 7"), [thiết kế giai đoạn 4](2026-12-09-giai-doan-4-event-driven-saga-design.md) (4.6, 6.2), [ADR-002](../../adr/0002-service-boundaries-and-sync-calls.md), [ADR-003](../../adr/0003-transactional-outbox.md)
- Mốc xuất phát: `main` tại `f9a0009`

Mục nào ghi *(quyết định của người viết)* là đề xuất chưa được người làm dự án chọn riêng.

## 1. Mục đích

Hiện order-service vừa giữ máy trạng thái của đơn, vừa trả lời mọi truy vấn đơn. Order chết thì không ai xem được đơn. Người bán chỉ có một danh sách lọc theo trạng thái, không có số tổng hợp và không tìm được đơn.

Giai đoạn 7 tách phần đọc thành **Order Query**, một service dựng dữ liệu của nó chỉ từ `order-events`. Giá trị cho portfolio là một CQRS có lý do, kèm cái giá của nó (dữ liệu đọc đến chậm) được xử lý và đo.

## 2. Mục tiêu, phi mục tiêu, phản mục tiêu

**Mục tiêu**

- Mọi truy vấn đơn của người dùng do Order Query trả lời, không chạm database `orders`.
- Người bán có trang tổng quan của shop: số đơn theo trạng thái, doanh thu theo ngày, sản phẩm bán chạy.
- Người bán tìm được đơn theo tên sản phẩm (gõ không dấu vẫn ra), khoảng ngày và khoảng tiền, kết hợp với trạng thái.
- Người mua thấy dòng thời gian của đơn.
- Xoá sạch read model rồi dựng lại từ Kafka, kết quả y hệt.
- Đo độ trễ đọc, thời gian dựng lại và tốc độ tìm kiếm.
- ADR-009 chọn kho lưu read model, có số đo và điều kiện để chọn lại.

**Phi mục tiêu**

- OpenSearch hay Elasticsearch, xếp hạng theo độ khớp, sửa lỗi gõ.
- Tìm kiếm sản phẩm, tìm kiếm cho người mua.
- Dựng lại mà không gián đoạn phần đọc (hai bản song song).
- Event sourcing: order-service vẫn giữ trạng thái đơn trong bảng của nó.
- Báo cáo tài chính, xuất file, so sánh giữa nhiều shop.

**Phản mục tiêu**

- Order Query gọi ngược về Order khi thiếu dữ liệu: nó phá chính lý do tách.
- Quyết định nghiệp vụ dựa trên read model. Order luôn kiểm tra trạng thái của chính nó khi nhận lệnh.
- Người mua gặp trang 404 cho đơn vừa đặt xong.

## 3. Các hướng đã cân nhắc

| Hướng | Được | Mất |
|---|---|---|
| **Chỉ PostgreSQL (người làm dự án chọn)** | Đơn, dòng thời gian và dấu "đã xử lý" nằm chung một transaction; dùng lại `IdempotentConsumer`; không thêm hạ tầng | Không xếp hạng kết quả tốt |
| Chỉ OpenSearch | Xếp hạng, aggregation; dựng index mới rồi đổi alias | Thêm một container nặng; ghi xong phải chờ refresh; phải viết cách chống trùng riêng |
| PostgreSQL và OpenSearch | Mỗi kho làm đúng thế mạnh | Nhiều việc nhất; hai kho có thể lệch nhau |

Lý do chọn: người bán chỉ tìm trong đơn của một shop, nên dữ liệu đã được lọc nhỏ trước khi so chữ. Giả định này được kiểm tra bằng phép đo ở mục 9.

## 4. Kiến trúc

```
Trình duyệt ─► web ─► gateway ─┬─ POST /api/checkout, /api/orders/*/…, /api/flash-sales/*/orders ─► order-service ── DB orders
                               └─ GET  /api/orders/**, /api/seller/shops/*/orders/**             ─► order-query-service ── DB order_query
                                                                                                          ▲
order-service ── outbox ── order-events (giữ vĩnh viễn) ─────────────────────────────────────────────────┘
```

| Mục | Giá trị *(quyết định của người viết)* |
|---|---|
| Module Maven | `order-query-service`, package `com.marketplace.orderquery` |
| Tên trong Compose | `order-query` |
| Cổng | 8090 |
| Database, user | `order_query`, mật khẩu `ORDER_QUERY_DB_PASSWORD` |
| Consumer group | `order-query-service` |
| `mem_limit` | 384m |

Service không gửi message nghiệp vụ nên không có bảng `outbox`. Nó không gọi service nào, nên không cần client Keycloak. Topic của nó khai báo bằng `Topics.consumed(ORDER_EVENTS)`.

Database mới chỉ được tạo khi volume PostgreSQL còn mới, nên nâng cấp cần `docker compose down -v` một lần, như các giai đoạn trước. README phải ghi rõ lệnh này xoá dữ liệu cục bộ.

> **Đính chính (2026-12-21, khi làm 7a):** nâng cấp **không cần** `down -v`. Trên volume cũ chỉ cần tạo database và user `order_query` bằng tay (`CREATE USER`, `CREATE DATABASE`) rồi `docker compose up -d --build`; read model tự dựng từ `order-events` vì topic được giữ vĩnh viễn, dữ liệu của các service khác giữ nguyên. Đã thử ở Task 6 của plan 7a trên runner GitHub Actions: xoá database `order_query`, đưa offset về đầu, chạy lệnh trong README, 13 đơn của database `orders` đều có lại trong read model. Lệnh nằm ở ghi chú nâng cấp trong README.

## 5. Read model

### 5.1 Bảng

- **`orders`**: khoá `order_id`; mọi field của snapshot mà API cần (`checkout_id`, `flash_sale_id`, `buyer_id`, `shop_id`, `shop_name`, `seller_id`, `status`, `cancel_reason`, `total`, `payment_deadline`, `payment_failure`, `tracking_code`, `created_at`, `updated_at`, `version`), cộng hai cột riêng của phần đọc:
  - `paid_at`: thời điểm đơn được trả tiền, lấy từ `updatedAt` của `OrderPaid`.
  - `search_text`: tên các sản phẩm trong đơn, đã bỏ dấu và viết thường.
- **`order_lines`**: khoá `(order_id, position)`; `product_id`, `product_name`, `unit_price`, `quantity`.
- **`order_timeline`**: khoá `(order_id, version)`; `event_type`, `status`, `cancel_reason`, `payment_failure`, `tracking_code`, `occurred_at` (là `updatedAt` của event).
- **`processed_messages`**: chép từ migration của `shipping-service`.

Migration tạo extension `unaccent` và `pg_trgm`. Đã thử trên `postgres:18-alpine`: user sở hữu database tạo được cả hai mà không cần superuser, và `unaccent` bỏ dấu đúng tiếng Việt, kể cả "Đ". `unaccent()` là hàm `STABLE`, không dùng được trong index theo biểu thức, nên chữ đã bỏ dấu phải được lưu thành cột lúc ghi.

Index: `(buyer_id, created_at DESC, order_id)` và `(seller_id, shop_id, created_at DESC, order_id)`. Index GIN trigram trên `search_text` chỉ được giữ nếu phép đo ở mục 9 cho thấy nó có ích.

### 5.2 Áp dụng một event

Mỗi message được xử lý trong `IdempotentConsumer.process`, trong một transaction:

1. Kiểm tra field bắt buộc (`orderId`, `buyerId`, `shopId`, `sellerId`, `status`, `total`, `lines`, `createdAt`, `updatedAt`, `version`). Thiếu thì ném `InvalidMessageException`. Các field thêm sau (`flashSaleId`, `trackingCode`…) được phép vắng mặt, vì topic còn message cũ.
2. Thêm dòng vào `order_timeline`; đã có `(order_id, version)` thì bỏ qua. Bước này chạy **cả với event cũ hơn trạng thái hiện tại**, nên dòng thời gian đủ dù message tới sai thứ tự.
3. Ghi `orders` bằng một câu `INSERT … ON CONFLICT (order_id) DO UPDATE … WHERE` version mới lớn hơn version đang có. Các dòng hàng chỉ được ghi khi đơn chưa có, vì đơn không đổi hàng sau checkout.
4. Nếu là `OrderPaid`, đặt `paid_at`, kể cả khi bước 3 bị bỏ qua vì đã có bản mới hơn.

Chín loại event ở mục 6.2 của thiết kế giai đoạn 4 đều đi qua cùng các bước này. Loại lạ thì ghi log rồi bỏ qua. `status` được lưu dạng chuỗi: một trạng thái mới của Order không làm hỏng consumer.

Truy cập dữ liệu bằng `JdbcClient`, không dùng JPA *(quyết định của người viết)*: ghi là upsert có điều kiện, đọc là truy vấn tổng hợp, cả hai không cần entity.

## 6. API

Các đường dẫn cũ giữ nguyên hình dạng phản hồi. Phân quyền giữ nguyên: đơn của người khác trả `404`; shop của người khác cho danh sách rỗng và tổng quan toàn số 0.

| Đường dẫn | Ai | Thay đổi |
|---|---|---|
| `GET /api/orders` | người mua | Chuyển sang Order Query |
| `GET /api/orders/{id}` | người mua | Chuyển sang Order Query, thêm field `timeline[{type, status, cancelReason, paymentFailure, trackingCode, at}]` |
| `GET /api/seller/shops/{shopId}/orders` | người bán | Chuyển sang Order Query, thêm tham số tuỳ chọn `q`, `from`, `to`, `minTotal`, `maxTotal` |
| `GET /api/seller/shops/{shopId}/orders/summary?from=&to=` | người bán | Mới |

**Tìm kiếm.** `q` dài tối đa 100 ký tự, được bỏ dấu, viết thường rồi tách thành từ. Đơn khớp khi `search_text` chứa **mọi** từ. Ký tự `%`, `_` và `\` trong `q` được hiểu là chữ thường. `from`, `to` là ngày đặt hàng (`yyyy-MM-dd`), tính cả hai đầu. Kết quả vẫn xếp mới nhất trước.

**Tổng quan.** *(các định nghĩa dưới đây là quyết định của người viết)*

```json
{
  "from": "2026-11-22", "to": "2026-12-21",
  "statusCounts": {"PENDING": 0, "RESERVED": 3, "PAID": 5, "…": 0},
  "revenue": {"total": 1250.00, "paidOrders": 42,
              "byDay": [{"date": "2026-11-22", "total": 0.00, "paidOrders": 0}]},
  "topProducts": [{"productId": "…", "productName": "Áo dài", "quantity": 17, "revenue": 850.00}]
}
```

- `statusCounts` đếm **mọi** đơn của shop ở trạng thái hiện tại, không theo khoảng ngày: người bán cần biết còn bao nhiêu đơn phải chuẩn bị.
- Doanh thu tính theo **ngày trả tiền** (`paid_at`), bằng tổng tiền của đơn. Đơn đã trả tiền không thể bị huỷ, nên con số không bao giờ phải trừ lại.
- `byDay` có đủ mọi ngày, ngày không có đơn mang số 0.
- `topProducts` là 5 sản phẩm bán nhiều nhất theo số lượng trong khoảng ngày; bằng nhau thì xếp theo doanh thu, rồi tên. Tên là tên trên đơn mới nhất.
- Mặc định 30 ngày gần nhất, tối đa 366 ngày.
- Ngày được tính theo `Asia/Ho_Chi_Minh`, cùng múi giờ web đang dùng.

Tham số sai (ngày hỏng, `from` sau `to`, khoảng quá dài, số tiền âm, `minTotal` lớn hơn `maxTotal`, trạng thái lạ) trả `400` dạng ProblemDetail.

## 7. Thay đổi ở các nơi khác

### 7.1 Gateway

Thêm route `order-query` chỉ nhận `GET`, có timeout và circuit breaker riêng, trả `503` khi breaker mở. Service này không gọi ai, nên mọi 5xx đều tính vào breaker, như Catalog. Route `order` chỉ còn nhận `POST`; hai route không chồng nhau nên thứ tự bean không quan trọng. Thêm route tài liệu API.

### 7.2 Order

Bỏ ba endpoint `GET`, các rule bảo mật và truy vấn của chúng. Migration mới bỏ hai index `idx_orders_buyer` và `idx_orders_seller_shop`, vì không còn truy vấn nào dùng. Phản hồi của các lệnh `POST` giữ nguyên: chúng trả trạng thái mới nhất từ Order.

### 7.3 Web: đọc ngay sau khi ghi

Người làm dự án đã đồng ý hiện trạng thái chờ và không gọi ngược về Order.

- Link tới đơn vừa tạo (sau "Mua ngay" và ở trang kết quả checkout) mang tham số `placed`. Có `placed` mà API trả `404` thì trang hiện "Đang ghi nhận đơn…" và tự tải lại mỗi giây, tối đa 10 lần, rồi mới báo không tìm thấy. Không có `placed` thì `404` như cũ.
- Phần tử tự cập nhật trạng thái (3 giây một lần) gặp `404` thì giữ nguyên nội dung và hỏi lại ở lượt sau, không hiện cảnh báo.
- Sau "Thanh toán", lượt hỏi kế tiếp có thể còn thấy `RESERVED` trong chốc lát. Bấm lần nữa vẫn an toàn vì Order chỉ mở một lần thanh toán (`payTwice_startsOneAttempt`), và trang tự đúng lại ở lượt sau.
- Danh sách đơn có thể thiếu đơn vừa đặt trong chốc lát; chấp nhận.

### 7.4 Web: giao diện

Dùng Pico CSS và HTMX sẵn có, không thêm thư viện biểu đồ. Trang chi tiết đơn của người mua:

```
Dòng thời gian
  21/12 10:00  Đã đặt hàng
  21/12 10:00  Đã giữ hàng
  21/12 10:03  Thanh toán không thành công: ví không đủ tiền
  21/12 10:05  Đã thanh toán
```

Trang tổng quan mới của người bán, `/seller/shops/{id}/overview`, có link từ trang shop và trang đơn:

```
Tổng quan · Shop Áo Dài             Từ [22/11/2026] đến [21/12/2026] [Xem]

Đơn hiện tại    Chờ thanh toán 3 · Cần chuẩn bị 5 · Đang giao 2 · …
Doanh thu       1.250,00 từ 42 đơn
  20/12  ████████████  320,00  (9 đơn)
  21/12  █████         130,00  (4 đơn)
Bán chạy
  1. Áo dài        17 cái    850,00
```

Mỗi con số trạng thái là link tới danh sách đơn đã lọc. Danh sách đơn của người bán có thêm ô tìm kiếm, khoảng ngày và khoảng tiền; bộ lọc được giữ khi sang trang.

### 7.5 Script

- `wait_order_routed` đang dò bằng `GET /api/orders`, nên sẽ dò nhầm service. Đổi sang một lệnh `POST` huỷ đơn không tồn tại (Order trả `404`), và thêm hàm chờ cho Order Query.
- Mọi chỗ đọc đơn đúng một lần ngay sau một lệnh `POST` phải chuyển sang chờ trạng thái.
- `k6-duplicate-replay.sh` thêm group `order-query-service`; snapshot gồm bảng của read model.
- `demo-outage-recovery.sh` thêm phần: Order chết mà vẫn xem được đơn.
- `smoke.sh` thêm tổng quan, tìm kiếm không dấu và dòng thời gian.

## 8. Dựng lại read model

`scripts/rebuild-order-query.sh`:

1. Chờ lag về 0, chụp nội dung ba bảng read model.
2. Dừng `order-query`.
3. `TRUNCATE` cả bốn bảng. Phải gồm `processed_messages`, nếu không `IdempotentConsumer` sẽ bỏ qua mọi message cũ và read model ở lại trống rỗng.
4. Đưa offset của group về đầu, khởi động lại, chờ lag về 0.
5. So với bản chụp, và so trạng thái, `version` với database của Order. In số message, thời gian và tốc độ.

Phép so ở bước 5 chỉ đúng khi không có traffic. Script được đọc database `orders`; service thì không bao giờ.

Trong lúc dựng lại, xem đơn bị gián đoạn hoặc thiếu đơn, còn checkout và thanh toán vẫn chạy. Đây là giới hạn chấp nhận và phải được ghi vào journal.

## 9. Quan sát và đo

Service có trace và metrics như các service khác. Dashboard thêm lag của group `order-query-service`; người lập kế hoạch xác minh tên metric mà Boot và Kafka client xuất ra.

Các phép đo, ghi vào journal kèm cấu hình máy:

| Đo | Cách | Mục tiêu *(đề xuất)* |
|---|---|---|
| Độ trễ đọc | Từ lúc checkout trả lời tới lần `GET` đầu tiên thấy đơn, 50 lần lúc không tải | p95 < 1 s |
| Dựng lại | Thời gian và message/giây của mục 8 | Chỉ ghi nhận |
| Tìm kiếm | 1 triệu đơn, trong đó shop lớn nhất có 100.000 đơn; có và không có index trigram; từ hiếm, từ phổ biến, từ không khớp | p95 < 200 ms ở shop lớn nhất |
| Tổng quan | Cùng dữ liệu, khoảng 30 và 366 ngày | p95 < 500 ms ở shop lớn nhất |
| Checkout baseline | Trước và sau giai đoạn này, cùng máy | Không chậm đi rõ rệt |

Trượt mục tiêu là kết quả được ghi lại, không phải lý do để sửa số. ADR-009 nêu ngưỡng khiến OpenSearch trở nên đáng giá, dựa trên các số này.

Giai đoạn 6 còn nợ số đo trên máy local. Baseline "trước" nên được lấy trên máy local trước khi đổi code, và có thể trả luôn phần nợ đó; hai giai đoạn không phụ thuộc nhau về code.

## 10. Kiểm thử

- **Projection** (Kafka và PostgreSQL thật): message trùng cùng id; cùng nội dung khác id; event tới sai thứ tự vẫn cho trạng thái cuối đúng và dòng thời gian đủ; `OrderPaid` tới sau `OrderSellerConfirmed` vẫn đặt `paid_at`; event cũ thiếu field mới; message hỏng vào dead-letter topic; loại lạ bị bỏ qua.
- **Dựng lại:** xoá các bảng, phát lại cùng chuỗi event, nội dung y hệt.
- **API:** phân quyền, đơn của người khác, phân trang ổn định khi trùng `created_at`, tìm không dấu và có "Đ", `%` và `_` là chữ thường, biên ngày theo giờ Việt Nam, ngày không có doanh thu, shop chưa có đơn, tham số sai.
- **Gateway:** `GET` tới Order Query, `POST` tới Order, breaker riêng.
- **Web:** trang chờ khi có `placed`, `404` khi không có, tự cập nhật gặp `404`, tổng quan, bộ lọc giữ khi sang trang.

## 11. Mốc và tiêu chí hoàn thành

**7a — tách phần đọc:** service mới, projection, ba đường dẫn cũ, gateway, xử lý độ trễ ở web, bỏ phần đọc khỏi Order, sửa script, dựng lại.

1. `docker compose stop order` rồi xem danh sách và chi tiết đơn vẫn `200`; order-service không còn endpoint `GET` nào cho đơn.
2. `rebuild-order-query.sh` in `REBUILD OK`.
3. `smoke.sh` và `k6-duplicate-replay.sh` xanh; K1–K4 vẫn đạt như trước giai đoạn này.
4. "Mua ngay" trên web không bao giờ dừng ở trang 404 khi hệ thống khoẻ.

**7b — phần đọc mà Order không làm được:** dòng thời gian, tổng quan, tìm kiếm, phép đo, tài liệu.

5. Tổng quan và tìm kiếm chạy qua gateway và web, có trong `smoke.sh`.
6. Các phép đo ở mục 9 có trong journal giai đoạn 7.
7. ADR-009; cập nhật README, hướng dẫn kiến trúc (bảng dữ liệu, bảng Kafka, bảng "Service chết thì sao") và mục 9 của thiết kế tổng.

Mỗi mốc là một PR, chạy được độc lập.

## 12. Để lại cho người lập kế hoạch

- Thứ tự task, tên class, tên metric, cấu hình breaker và timeout cụ thể.
- Số luồng của consumer (tối đa 3, bằng số partition), chọn theo tốc độ dựng lại đo được.
- Cách sinh dữ liệu cho phép đo tìm kiếm, tách khỏi dữ liệu demo.
- Danh sách đầy đủ các chỗ phải sửa khi thêm service: checklist trong [hướng dẫn phát triển](../../guides/development.md).
