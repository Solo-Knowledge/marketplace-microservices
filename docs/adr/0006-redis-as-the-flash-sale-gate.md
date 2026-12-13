# ADR-006: Redis làm cổng chặn flash sale, PostgreSQL là nguồn sự thật

- Ngày: 2026-12-13
- Trạng thái: chấp nhận
- Thiết kế chi tiết: mục 4.2–4.4, 7.3 và 7.4 của [spec giai đoạn 5](../superpowers/specs/2026-12-12-giai-doan-5-dong-thoi-va-tai-cao-design.md)

## Context

K2 của giai đoạn 4 chỉ kiểm tra 10 người mua đồng thời trên 3 đơn vị hàng. Với flash sale thật (1.000 người cùng bấm vào 10 suất) cách đó tạo 1.000 đơn `PENDING`, 1.000 lệnh `ReserveStock` đi qua Kafka, rồi huỷ 990 đơn bằng `OUT_OF_STOCK`: 99% công việc của Saga là để nói "không".

Câu hỏi: ai nói "không" cho 990 người đó, ở đâu, và không được phép sai ở chỗ nào?

## Decision

**Redis là cổng từ chối nhanh. PostgreSQL vẫn là nguồn sự thật về hàng. Hai nơi không dùng chung một con số.**

- **Ngăn riêng cho đợt sale.** Tạo đợt sale chuyển `quota` đơn vị từ `available` sang `flash_sales.remaining`. Đơn sale chỉ lấy hàng từ ngăn này (`remaining -= 1`, `reserved += 1`); đơn thường không đụng tới. Hết đợt, phần còn lại về `available`.
- **Giành suất trước khi tạo đơn.** "Mua ngay" gọi `POST /internal/flash-sales/{id}/claims` của Inventory. Người thua nhận `409 SOLD_OUT` sau đúng một lời gọi, không có đơn, không có message Kafka. Người thắng mới được tạo đơn `PENDING` giá sale, rồi đi tiếp qua **cùng Saga** với đơn thường.
- **Bộ đếm là con số "còn bao nhiêu suất để giành"**, không phải số hàng. Bộ đếm = `remaining` − số lần giành đang `CLAIMED`. Bán vượt bị chặn bởi `CHECK (remaining >= 0)` trong PostgreSQL; bộ đếm sai thì nhiều nhất là cho nhận dư một suất (người đó bị `OUT_OF_STOCK`), không bao giờ bán vượt.
- **Mỗi lần giành có trạng thái:**
  - `CLAIMED`: đã giành, `ReserveStock` chưa tới Inventory;
  - `USED`: `ReserveStock` của người này đã tới (giữ được hàng hay bị `OUT_OF_STOCK`); từ đây suất đi theo Saga, và đơn bị huỷ thì `ReleaseStock` mở lại suất;
  - `RETURNED`: quá `FLASH_SALE_CLAIM_LEASE` (mặc định 30 s) mà vẫn `CLAIMED`, hay đơn đã bị huỷ; bộ đếm được cộng lại.
  
  Chỉ `CLAIMED` mới bị job trả, và chỉ `USED` mới được `ReleaseStock` mở lại, nên một suất không bao giờ được cộng hai lần.
- **"Mua ngay" thất bại sau khi giành thì trả suất ngay.** Khi không có đơn nào ra đời từ lần giành (catalog lỗi, sản phẩm không còn, câu trả lời của Inventory bị mất), Order gọi `DELETE /internal/flash-sales/{id}/claims/{buyerId}`, nếu người mua chưa có đơn của đợt này. Lần giành `CLAIMED` bị **xoá** (không thành `RETURNED`) và bộ đếm được cộng lại, nên người mua bấm lại vẫn giành được: lỗi là của hệ thống, không phải người mua bỏ suất. `USED`, `RETURNED` hay không có lần giành thì không đổi; gọi hai lần chỉ cộng một suất.
- **Mỗi người mua tối đa một lần giành mỗi đợt**, kể cả khi đơn bị huỷ (chống giữ suất rồi bỏ lặp đi lặp lại). Giành lại khi đang `CLAIMED` hay `USED` thì thành công lần nữa; khi đã `RETURNED` thì `ALREADY_USED`.
- **Hạn thanh toán của đơn sale là 5 phút** (`ORDER_FLASH_SALE_PAYMENT_DEADLINE`), ngắn hơn đơn thường (15 phút). Đơn quá hạn bị huỷ, suất được mở lại **nếu đợt còn chạy**, để người khác mua.
- **Bốn chiến lược giành suất** với **cùng ngữ nghĩa**, chọn bằng `FLASH_SALE_CLAIM_STRATEGY` (mặc định `redis`):

  | Giá trị | Cách | Nơi giữ bộ đếm và danh sách người đã giành |
  |---|---|---|
  | `redis` | một Lua script: kiểm tra, trừ bộ đếm, ghi người mua | Redis |
  | `pg-pessimistic` | `SELECT … FOR UPDATE` dòng đếm | PostgreSQL |
  | `pg-optimistic` | đọc, ghi có điều kiện `version`, thử lại tối đa 5 lần rồi `503` | PostgreSQL |
  | `pg-atomic` | `UPDATE … SET claimable = claimable − 1 WHERE claimable > 0` | PostgreSQL |

  Ba cách PostgreSQL dùng bảng đếm `flash_sale_counters` và bảng người đã giành `flash_sale_claims` (`PRIMARY KEY (flash_sale_id, buyer_id)`), **tách khỏi `remaining`**. Một hợp đồng test tham số hoá chạy cho cả bốn.

### Số liệu: K2 với từng chiến lược

`scripts/k2-flash-sale.sh`: 1.000 người mua bấm trong khoảng 1 s sau giờ mở, đợt 10 suất, giá sale 29,00 (giá thường 59,00), hạn thanh toán 20 s. Người mua thắng thì 30% không thanh toán (đơn hết hạn, suất mở lại); 10% người mua, nếu thua, bấm lại mỗi 2 s. k6 và toàn bộ stack (15 container) chạy trên **một runner 2 vCPU, 7,9 GB RAM**, load trung bình 1 phút khoảng 2,8 lúc bắt đầu mỗi lần chạy. Số liệu lấy từ `scripts/k6/results/k2-flash-sale-*.json` và đầu ra của script. Với 1.000 người cùng bấm trên 2 vCPU, độ trễ bị chi phối bởi hàng đợi CPU và dao động mạnh giữa các lần chạy (xem journal); đừng đọc các cột độ trễ như đặc tính của từng chiến lược.

| Chiến lược | Bán đúng 10 | `OUT_OF_STOCK` | Huỷ quá hạn | "Mua ngay" trả lời trong 2 s đầu (/s) | Người thắng p50 / p95 / p99 | Người thua p50 / p95 / p99 | `5xx` |
|---|---|---|---|---|---|---|---|
| `redis` | có (10 `PAID`) | 0 | 4 | 9,5 | 2.499 / 2.854 / 2.914 ms | 9,9 ms / 4.665 / 5.003 ms | 0 |
| `pg-pessimistic` | có | 0 | 1 | 53,0 | 408 / 656 / 687 ms | 13,2 ms / 2.260 / 2.618 ms | 1.164 |
| `pg-optimistic` | có | 0 | 4 | 116,0 | 368 / 932 / 934 ms | 13,2 ms / 3.017 / 3.836 ms | 1.608 |
| `pg-atomic` | có | 0 | 3 | 51,5 | 638 / 976 / 984 ms | 10,3 ms / 2.202 / 2.716 ms | 1.096 |
| `redis`, virtual threads | **không** (5 `PAID`) | 0 | 2 | 0,5 | 1.644 / 4.435 / 4.435 ms | 17,4 ms / 287 ms / 15.953 ms | 1.086 |
| `redis`, virtual threads, chạy lại | có | 0 | 4 | 22,5 | 918 / 2.598 / 2.608 ms | 21,8 ms / 11.215 / 12.557 ms | 316 |

Đọc bảng này cho đúng:

- **Độ đúng đạt ở mọi lần chạy: không bán vượt, kho khớp** (`available + reserved + đã bán = 100`, `remaining = 0`). 5 trong 6 lần bán đúng 10. Lần virtual threads đầu chỉ bán 5: chỉ có 7 đơn cho 10 suất, tức 3 suất đã giành mà đơn không được tạo (nguyên nhân chưa kiểm chứng; nghi là `5xx` sau khi giành, xem "suất bị rơi" bên dưới).
- **Mục tiêu độ trễ của `redis` (người thua p95 < 50 ms, người thắng p95 < 100 ms) không đạt trên runner này.** Ở đa số người thua câu trả lời nhanh (p50 9,9 ms) nhưng đuôi dài do hàng đợi (p95 4,7 s). Không có `5xx` và không `429` trong lần chạy `redis`, nhưng ở các lần chạy khác của chính `redis` (trước khi sửa script, xem journal) có tới hàng trăm `5xx`.
- **Cột `5xx` của ba chiến lược PostgreSQL và hai lần virtual threads không nói rằng Redis tốt hơn**: trong khung 6 phút quanh lần chạy `pg-atomic`, log của order-service có 1.419 dòng `CircuitBreaker 'inventory' is OPEN`. Dưới 1.000 lời gọi cùng lúc trên 2 vCPU, lời gọi sang Inventory chậm hơn `slow-call-duration-threshold` (2 s), breaker mở trong 10 s và mọi "Mua ngay" trong khoảng đó nhận `503`. Tôi chỉ đếm dòng log này cho lần chạy `pg-atomic`, không đếm cho các lần khác, nên việc breaker mở là nguyên nhân của `5xx` ở các dòng còn lại là suy luận. Lần `redis` chính thức không có `5xx`, nhưng các lần `redis` chạy thử có (xem trên).
- **Throughput** đo bằng số "Mua ngay" đã có câu trả lời trong 2 s đầu sau `startsAt`, chia 2. Đây là số đo của runner quá tải (nhiều câu trả lời tới sau 2 s), không phải năng lực của chiến lược; sự khác nhau giữa các dòng nằm trong dao động giữa các lần chạy.
- **Không dòng nào có `OUT_OF_STOCK`**: bộ đếm không cho nhận dư suất nào trong các lần chạy này.

Kết luận từ số liệu (chỉ những gì số liệu nói được): cả bốn chiến lược giữ đúng bất biến dưới tải; **chưa có bằng chứng** rằng chiến lược nào nhanh hơn trên máy này. Không có số liệu để nói PostgreSQL "không chịu nổi" hay Redis "nhanh hơn bao nhiêu": cần máy nhiều nhân hơn, và cần chạy nhiều lần mỗi dòng.

## Consequences

Được:

- **Người thua rẻ.** Một lời gọi Inventory (Lua script trên Redis), không có đơn, không có message Kafka. Saga chỉ nhận đúng số suất.
- **Không bán vượt bằng thiết kế**, không bằng may mắn: PostgreSQL có `CHECK (remaining >= 0)` và khoá dòng theo thứ tự cố định `reservations` → `flash_sales` → `stock_items`. Bộ đếm Redis sai không làm sai kho.
- **Có thể so sánh các cách khoá bằng số liệu** vì cả bốn chiến lược có chung ngữ nghĩa và chung test hợp đồng.

Mất, và giới hạn đã biết (spec 7.3):

- **Suất bị rơi.** Người giành được suất mà đơn không bao giờ được tạo giữ suất ở trạng thái `CLAIMED`, và trong khoảng đó người khác thấy `SOLD_OUT`. **Đã gặp trong K2 và đã tái hiện:** lần virtual threads đầu có bộ đếm bằng 0 trong khi `remaining` còn 5 ngay trước khi đợt kết thúc, tức 5 suất kẹt ở `CLAIMED` sau các lần "Mua ngay" trả `5xx` (1.086 lần); chỉ người mua role 5 của k6 bấm lại, nên chỉ 5 đơn `PAID`. Tạm dừng monolith rồi bấm "Mua ngay" trên stack local cho ra đúng cảnh đó: `503`, bộ đếm giảm, không có đơn, người sau nhận `SOLD_OUT`. Nay Order trả suất ngay khi "Mua ngay" thất bại sau khi giành (xem trên). Còn lại là những gì việc trả đó không làm được (Order chết giữa chừng, Inventory không nhận lời trả): job (mỗi 5 s) trả lần giành `CLAIMED` quá `FLASH_SALE_CLAIM_LEASE` (mặc định 30 s, trước đây 2 phút, dài hơn cả đợt 90 s của K2). 30 s vẫn dài hơn khoảng từ lúc giành tới lúc `ReserveStock` đánh dấu `USED` khi tải cao (khoảng 11 s trong K2).
- **Trả suất có thể cho nhận dư một suất.** Nếu cùng người mua bấm hai lần, lần thứ nhất thất bại, kiểm tra thấy chưa có đơn, và đúng lúc đó lần thứ hai tạo được đơn, thì lần giành bị xoá dù đơn vẫn sẽ giữ hàng. PostgreSQL vẫn chặn bán vượt; bộ đếm dư một suất, người giành suất đó có thể bị `OUT_OF_STOCK`.
- **Mất dữ liệu Redis.** Bộ đếm được dựng lại từ `remaining` khi khởi động và khi phát hiện thiếu khoá. Có thể nhận dư vài suất đang trên đường; các đơn đó bị PostgreSQL từ chối bằng `OUT_OF_STOCK`. Không bán vượt. Khi Redis không trả lời, giành suất trả `503` (người mua thử lại), **không** có đường lùi sang PostgreSQL: chọn chiến lược `pg-*` là một quyết định cấu hình, không phải cơ chế dự phòng.
- **Bộ đếm có thể cho nhận dư một suất.** Nếu `ReserveStock` của một lần giành đã `RETURNED` vẫn tới sau đó (Kafka chết lâu hơn thời hạn giữ suất), PostgreSQL vẫn chặn đúng; nhưng bộ đếm đã cộng lại suất đó cho người khác, nên có thể có thêm một người giành được suất rồi bị `OUT_OF_STOCK`.
- **Người thắng có thể bị huỷ oan khi đợt kết thúc lúc lần giành còn `CLAIMED`.** Hết đợt, `remaining` về `available`; `ReserveStock` tới sau đó không còn gì trong ngăn sale để lấy, nên đơn bị huỷ `OUT_OF_STOCK` dù người mua đã được báo thắng.
- **Rate limit ở gateway** (5 request mỗi giây, cho dồn 10, theo `sub` của token, trong Redis) không thuộc quyết định này nhưng đi kèm: xem journal để biết giới hạn (`sub` đọc không kiểm tra chữ ký; Redis chết thì cho qua).
- Cần thêm Redis cho Inventory (ACL user riêng `inventory`, chỉ chạm khoá `inventory:*`).

## Alternatives

| Hướng | Vì sao không chọn |
|---|---|
| Không có cổng, mọi người đi qua Saga (K2 của giai đoạn 4) | 990 đơn tạo ra để bị huỷ; Kafka, outbox và PostgreSQL của Order chịu cả tải của người thua |
| Redis là nguồn sự thật về tồn kho | Redis mất tới khoảng một giây ghi khi chết (AOF `everysec`): mất dữ liệu nghĩa là có thể bán vượt |
| Chỉ PostgreSQL (`pg-atomic`) | Đúng, và là một trong bốn chiến lược; nhưng mọi người thua vẫn chạm vào một dòng đếm trong database. Số liệu trên một runner 2 vCPU chưa đủ để nói nó chậm hơn bao nhiêu |
| Bộ đếm Redis và `remaining` là một con số | Bộ đếm phải trừ trước khi biết đơn có được giữ hàng không; nếu đó là cùng một con số thì mất Redis hay đơn bị bỏ làm hỏng kho |
