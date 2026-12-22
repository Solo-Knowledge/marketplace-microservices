# ADR-009: PostgreSQL làm kho của read model đơn hàng

- Ngày: 2026-12-21
- Trạng thái: chấp nhận
- Thiết kế chi tiết: mục 3, 5 và 9 của [spec giai đoạn 7](../superpowers/specs/2026-12-21-giai-doan-7-cqrs-read-model-design.md)
- Liên quan: [ADR-002](0002-service-boundaries-and-sync-calls.md) (mỗi service một database), [ADR-003](0003-transactional-outbox.md), [journal giai đoạn 7](../journal/phase-7-cqrs-read-model.md)

## Context

Order Query dựng read model chỉ từ `order-events` và phải trả lời ba việc mà Order không làm: xem đơn của người mua, tìm đơn của một shop (theo tên sản phẩm gõ không dấu, khoảng ngày, khoảng tiền, trạng thái), và tổng quan shop (số đơn theo trạng thái, doanh thu theo ngày, sản phẩm bán chạy). Phải chọn nơi lưu read model. Có ba hướng (mục 3 của spec):

| Hướng | Được | Mất |
|---|---|---|
| **Chỉ PostgreSQL** | Đơn, dòng thời gian và dấu "đã xử lý" nằm chung một transaction; dùng lại `IdempotentConsumer`; không thêm hạ tầng | Không xếp hạng kết quả tốt |
| Chỉ OpenSearch | Xếp hạng, aggregation; dựng index mới rồi đổi alias | Thêm một container nặng; ghi xong phải chờ refresh; phải viết cách chống trùng riêng |
| PostgreSQL và OpenSearch | Mỗi kho làm đúng thế mạnh | Nhiều việc nhất; hai kho có thể lệch nhau |

Lý do nghiêng về PostgreSQL là một giả định: người bán chỉ tìm trong đơn của **một** shop, nên dữ liệu đã được lọc nhỏ (bằng index `(seller_id, shop_id, created_at DESC, order_id)`) trước khi so chữ. Giả định này phải được đo, không chỉ tin.

## Decision

**Read model nằm trong PostgreSQL, trong database `order_query` của riêng Order Query. Không thêm OpenSearch.** Tìm kiếm là `search_text LIKE '%từ%'` cho từng từ (tên sản phẩm đã bỏ dấu, viết thường, lưu thành cột lúc ghi), chạy trên các dòng của một shop. Tổng quan là truy vấn tổng hợp trên `orders` và `order_lines`.

**Không giữ thêm index nào ngoài index của V1** (không có `V2`). Hai ứng viên đã được đo và bỏ.

### Số đo

Đo bằng `scripts/measure-order-search.sh` trên **runner GitHub Actions, 4 CPU, 15 GB RAM**, ngày 2026-12-21; 1.000.000 đơn trong database `order_query_bench` (riêng, do một container tạm của service phục vụ, bảng cùng index 382 MB), shop lớn có 100.000 đơn (48.780 đơn chứa "ao", đúng 10 đơn chứa "hiem7731", 0 đơn chứa "khongco"), shop nhỏ 1.000 đơn; mỗi dòng 100 lượt sau 5 lượt làm nóng; ba bộ index chạy lần lượt (không xen kẽ). Số của runner, **cần đo lại trên máy local**. Script chạy hai lần: lần của Task 6 (load 1,60 khi xong) và lần cuối với code cuối cùng (load 2,15; lúc này mặc định consumer đã là 3, không liên quan tới truy vấn).

p95 (ms) ở **shop lớn**, bộ V1 (chỉ index sẵn có). Hai cột là hai lần chạy:

| Truy vấn | Mục tiêu | Task 6 | Lần cuối |
|---|---|---|---|
| không lọc | < 200 | 29,8 | 40,6 |
| từ hiếm | < 200 | 157,8 | 152,6 |
| từ phổ biến | < 200 | 94,4 | 68,5 |
| không khớp | < 200 | 157,9 | 143,8 |
| hai từ | < 200 | 161,3 | 181,3 |
| tổng quan 30 ngày | < 500 | 189,8 | 221,2 |
| **tổng quan 366 ngày** | **< 500** | **1057,7: TRƯỢT** | **1079,0: TRƯỢT** |

Ở shop nhỏ (1.000 đơn) mọi dòng p95 dưới 20 ms (V1: 5,6 đến 17,6 ms ở cả hai lần).

Hai bộ index thêm vào, p95 (ms) ở shop lớn, lần Task 6 / lần cuối:

| Truy vấn | trigram (GIN trên `search_text`, 27 MB) | `paid` (`seller_id, shop_id, paid_at` INCLUDE `total`, 54 MB) |
|---|---|---|
| từ hiếm | 141,5 / 152,0 | 118,5 / 159,7 |
| từ phổ biến | 91,3 / 85,3 | 80,5 / 61,3 |
| không khớp | 147,8 / 131,0 | 142,9 / 136,7 |
| hai từ | 148,7 / 159,0 | 148,6 / 151,8 |
| tổng quan 30 ngày | 178,8 / 189,6 | 134,7 / 144,6 |
| tổng quan 366 ngày | 1002,0 / 1081,2 | 994,8 / 1021,2 |
| `idx_scan` sau cả lượt đo | **0 / 0** | 417 / 413 |

### Index nào giữ, index nào bỏ

Quy tắc đặt trước khi đo: giữ một index khi nó biến một dòng trượt thành đạt, hoặc giảm p95 của một dòng ít nhất một nửa.

- **Trigram: bỏ.** PostgreSQL không chọn nó ở lượt nào (`idx_scan` 0 ở cả hai lần, tốn 27 MB và chi phí ghi cho mỗi event). Chênh lệch p95 giữa các bộ là nhiễu (từ hiếm 157,8 sang 141,5 ở lần đầu, nhưng 152,6 sang 152,0 ở lần cuối). Lý do chưa kiểm chứng: sau khi lọc theo shop, 100.000 dòng đã đủ ít và index theo shop đã chọn; không thử đổi cấu hình hay `gin_trgm_ops` khác.
- **`paid`: bỏ.** Nó được dùng (`idx_scan` 413 đến 417) nhưng chỉ cho tổng quan 30 ngày (189,8 xuống 134,7 ms, 144,6 ở lần cuối, giảm khoảng 29% và 35%), vốn đã đạt mục tiêu 500 ms khi chưa có nó. Dòng duy nhất trượt, tổng quan 366 ngày, gần như không đổi (1057,7 sang 994,8; 1079,0 sang 1021,2). Không dòng nào giảm một nửa.
- **Index của V1: giữ.** `idx_orders_seller_shop` (102 MB) có `idx_scan` khoảng 3.000 đến 3.400 ở mọi bộ, là thứ làm cho một shop chỉ còn 100.000 dòng. `idx_orders_buyer` (72 MB) có `idx_scan` 0 trong lượt đo này; script đo chỉ gọi truy vấn của người bán (chưa kiểm chứng đây là toàn bộ lý do). Nó phục vụ `GET /api/orders` của người mua, và được giữ vì lý do đó chứ không phải vì số đo này; chưa đo truy vấn của người mua ở cỡ này.

Kết quả: không có `V2__*.sql`, không đổi schema. Giả định ở mục Context **đạt** cho tìm kiếm: mọi dòng tìm kiếm ở shop 100.000 đơn có p95 từ 68,5 đến 181,3 ms (lần cuối; lần Task 6 từ 94,4 đến 161,3 ms), dưới 200 ms, dù lần cuối "hai từ" chỉ còn lề 19 ms.

### Tổng quan 366 ngày trượt, và đó không phải chuyện tìm kiếm

Tổng quan 366 ngày ở shop lớn có p95 1057,7 ms (lần cuối 1079,0 ms) so với mục tiêu 500 ms: **trượt hơn hai lần**, và ghi nhận là trượt. Truy vấn gộp khoảng 80.000 đơn đã trả tiền (ước lượng từ dữ liệu sinh, không đếm riêng) và nối dòng hàng để lấy sản phẩm bán chạy; cả hai bộ index thêm vào đều không rút ngắn nó. Nguyên nhân chưa được phân tích bằng `EXPLAIN` từng phần. Cách sửa có thể (**chưa thử**): bảng cộng dồn doanh thu theo ngày và theo sản phẩm, cập nhật trong cùng transaction của projection. Đây là nợ của tổng quan, không phải lý do để đưa OpenSearch vào: nó không cần xếp hạng hay phân tích chữ.

## Consequences

Được:

- Không thêm container nào; đơn, dòng thời gian và `processed_messages` đổi trong một transaction nên projection chống trùng bằng `IdempotentConsumer` có sẵn.
- Tìm kiếm không dấu hoạt động bằng một cột, chữ bỏ dấu một lần lúc ghi (`unaccent` không dùng được trong index theo biểu thức vì là hàm `STABLE`).
- Dựng lại là `TRUNCATE` rồi phát lại; không cần đồng bộ hai kho.

Mất:

- **Không xếp hạng** theo độ khớp, **không sửa lỗi gõ**: "ao dai" khớp mọi tên chứa hai từ đó, mới nhất trước, và "ao daj" không khớp gì.
- **`count(*)` lớn dần theo shop.** Tìm kiếm trả tổng số trang bằng một `count(*)` trên các dòng của shop, nên shop càng lớn càng chậm; số đo chỉ có đến 100.000 đơn một shop.
- **Dựng lại thì gián đoạn phần đọc** (không hai bản song song, phi mục tiêu của giai đoạn 7). Với 84.962 message (42.482 đơn) trên topic của lần đo, script `rebuild-order-query.sh` chạy 115 đến 116 s với một consumer và 69 đến 92 s với ba (`REBUILD OK`), trong thời gian đó xem đơn lỗi hoặc thiếu đơn. Cùng điều kiện runner như trên.
- Đổi cách bỏ dấu hay thêm cột vào `search_text` thì phải dựng lại read model (xem [development.md](../guides/development.md)).
- Số đo là một lần chạy mỗi bộ (đã lặp một lần với code cuối), không xen kẽ; sai khác nhỏ giữa các bộ nằm trong nhiễu của máy 4 CPU.

## Điều kiện chọn lại OpenSearch

Xem lại quyết định này khi một trong các điều sau xảy ra:

1. **p95 tìm kiếm ở shop lớn nhất vượt 200 ms** với bộ index đã chọn (V1). Trên số đo hiện có, dòng gần ngưỡng nhất ("hai từ") là 161,3 và 181,3 ms ở shop 100.000 đơn. Nếu chi phí tăng tỉ lệ với số dòng của shop (**ngoại suy, chưa đo**), ngưỡng 200 ms tới ở cỡ 110.000 đến 125.000 đơn một shop. Đo lại ở 250.000 và 500.000 đơn một shop trước khi tin hay bác điều này.
2. Có yêu cầu **xếp hạng** theo độ khớp, **sửa lỗi gõ**, hay **tìm kiếm cho người mua trên toàn sàn** (khi đó không còn bước lọc nhỏ theo shop, giả định ở mục Context hết đúng).

Tổng quan 366 ngày trượt **không** nằm trong các điều kiện này (xem trên).

## Alternatives

| Hướng | Vì sao không chọn |
|---|---|
| OpenSearch thay PostgreSQL | Thêm container nặng và việc chống trùng riêng; số đo cho thấy PostgreSQL đủ cho tìm kiếm ở cỡ đã đo |
| PostgreSQL cộng OpenSearch | Hai kho có thể lệch nhau; không có yêu cầu nào hiện tại cần nó |
| Index GIN trigram trên `search_text` | `idx_scan` 0: PostgreSQL không dùng; tốn 27 MB và chi phí ghi |
| Index `(seller_id, shop_id, paid_at)` INCLUDE `total` | Chỉ giúp tổng quan 30 ngày vốn đã đạt; dòng trượt không đổi |
| Bảng cộng dồn doanh thu theo ngày | Chưa thử; có thể là cách sửa cho tổng quan 366 ngày, thêm một chỗ phải giữ nhất quán trong projection |

## Đính chính (2026-12-22): đo lại trên máy local

Các số ở trên đo trên runner. Ngày 2026-12-22, `measure-order-search.sh 1000000` được chạy lại trên **máy local: i5-13400F, 16 CPU, 15,5 GB RAM, WSL2**, cùng dữ liệu sinh, lúc stack chỉ còn PostgreSQL, Kafka, Redis, Keycloak và container tạm của script (`SEARCH MEASURED: … load 1.57 1.61 2.30`). Bảng đầy đủ và điều kiện trong [journal giai đoạn 7](../journal/phase-7-cqrs-read-model.md), mục "Đính chính: đo lại trên máy local".

p95 (ms) ở shop lớn, ba bộ index lần lượt:

| Truy vấn | Mục tiêu | V1 | trigram | `paid` |
|---|---|---|---|---|
| từ hiếm | < 200 | 185,5 | **249,6** | **270,1** |
| từ phổ biến | < 200 | 106,6 | 171,7 | 135,2 |
| không khớp | < 200 | 154,7 | **257,7** | **242,3** |
| hai từ | < 200 | 149,2 | **266,6** | **214,8** |
| tổng quan 30 ngày | < 500 | 242,5 | 293,1 | 218,9 |
| tổng quan 366 ngày | < 500 | **1237,1** | **1058,5** | **1045,3** |
| `idx_scan` của index thêm | | | 0 | 375 |

Ba điều thay đổi so với phần trên:

- **"Giả định đạt cho tìm kiếm" không còn đúng trên máy này.** Trigram lại có `idx_scan` 0, nên với các dòng tìm theo chữ, ba cột là ba lượt đo cùng một kế hoạch truy vấn của V1. Ở hai trong ba lượt, ba trên bốn dòng chữ vượt 200 ms (cao nhất 270,1 ms); lượt V1 đạt cả bốn với lề 14,5 ms. Mức chênh giữa các lượt (185,5 đến 270,1 ms cho cùng một truy vấn) cho thấy một lượt 100 lần chưa đủ để nói đạt hay trượt ở gần ngưỡng.
- **Điều kiện 1 của mục "Điều kiện chọn lại OpenSearch" đã chạm trên máy local**, ở shop 100.000 đơn chứ không phải 110.000 đến 125.000 như ngoại suy. Quyết định chưa được xem lại; đó là việc còn mở. Trước khi xem lại cần biết vì sao một truy vấn đơn luồng chậm hơn trên máy 16 CPU so với runner 4 CPU (WSL2, cấu hình PostgreSQL, hay nhiễu: **chưa kiểm chứng**), và đo bằng `EXPLAIN (ANALYZE, BUFFERS)` xem thời gian nằm ở quét các dòng của shop hay ở `count(*)`.
- Tổng quan 366 ngày vẫn trượt (1045,3 đến 1237,1 ms), như trên runner. Quyết định bỏ hai index thêm không đổi: trigram vẫn không được dùng, `paid` chỉ giúp tổng quan 30 ngày vốn đạt.
