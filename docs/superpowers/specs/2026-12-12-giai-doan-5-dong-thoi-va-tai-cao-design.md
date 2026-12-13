# Thiết kế: Giai đoạn 5 — Đồng thời và tải cao

- Ngày: 2026-12-12
- Trạng thái: đã duyệt (2026-12-12)
- Liên quan: [thiết kế tổng](2026-12-08-marketplace-microservices-design.md) (mục 2 "K2, K3", 6.2, 6.2.1, 6.3.1 "Flash sale", 7 "Giai đoạn 5", 9), [thiết kế giai đoạn 4](2026-12-09-giai-doan-4-event-driven-saga-design.md), [journal giai đoạn 4](../../journal/phase-4-event-driven-saga.md) (giới hạn đã biết, số liệu). Mốc xuất phát: `main` tại tag `phase-4` (`e15cc30`)

## 1. Mục đích và lý do

Câu chuyện của giai đoạn *(người làm dự án chọn)*: **hệ thống đúng và nhanh dưới tải, có số liệu chứng minh.** Khi rất nhiều người cùng tranh một thứ trong cùng một lúc, không bán vượt, không bán thiếu, không tạo đơn trùng, và người thua được trả lời ngay thay vì chờ.

Giai đoạn 4 đã làm luồng đơn hàng đúng khi có lỗi. Nhưng nó để lại hai chỗ chưa đúng dưới tải:
- **K2 (flash sale) chỉ đạt một phần.** Checkout chỉ ghi nhận đơn, hàng được giữ sau đó qua Kafka (bước "PENDING → RESERVED"). 1.000 người cùng bấm thì tạo 1.000 đơn, 990 đơn bị huỷ "Hết hàng" vài trăm mili giây sau. Đúng, nhưng chậm và tốn tải.
- **K3 (checkout trùng) chỉ đạt một phần.** Giỏ được xoá bất đồng bộ, nên checkout lại trong khoảng trễ của outbox (hay từ tab thứ hai) tạo thêm một bộ đơn. Test `checkoutTwiceAtOnce_createsOrdersOnce` đang tắt.

Giai đoạn 5 giải hai chỗ đó, thêm Redis làm nhóm công nghệ chính, và hoàn tất việc tách monolith (Cart rồi Catalog).

Tài liệu này **không nhắc lại** những gì spec giai đoạn 4 đã chốt (outbox, consumer idempotent, máy trạng thái đơn, xử lý lỗi Kafka) mà chỉ trỏ tới. Các quyết định ghi rõ ai chọn.

## 2. Mục tiêu, phi mục tiêu, phản mục tiêu

**Mục tiêu**
- **Flash sale bản tối thiểu** (4.2): người bán tạo đợt sale; người mua bấm "Mua ngay" lúc mở bán; bán đúng số suất.
- **K2 đạt dưới load test:** 1.000 người mua khác nhau tranh 10 suất. Kết quả đúng 10 đơn được thanh toán, không hơn, kể cả khi một số người thắng cố tình không trả tiền.
- **K3 đạt dưới load test:** gửi lại request hoặc checkout lại cùng một giỏ, kể cả đồng thời, chỉ tạo một bộ đơn.
- **Nhanh:** người thua nhận câu trả lời từ chối ngay (Redis), không đi vào Saga. Có số liệu p50, p95, p99 và throughput, so với giai đoạn 4.
- **Bảng so sánh chiến lược khoá:** 4 cách giành suất, đo bằng cùng kịch bản K2 trên stack thật. Mỗi cách có cột độ đúng và cột throughput.
- **Rate limit** ở gateway cho các thao tác ghi.
- `cart-service` dùng Redis; `catalog-service`; **monolith biến mất**.
- Một lệnh `docker compose up --build` chạy toàn bộ. `smoke.sh` xanh trong CI.

**Phi mục tiêu**
- **Hàng chờ cho người bị từ chối** (phương án B ở 4.3): phạm vi gấp đôi.
- **Màn hình nạp tiền** *(đề xuất của người viết, người làm dự án không phản đối)*: `seed-demo.sh` nạp đủ tiền, `top-up.sh` vẫn dùng được. Không giúp chứng minh "đúng và nhanh".
- Đợt sale nhiều sản phẩm, mã giảm giá, giới hạn mua ngoài đợt sale, trang quản lý đợt sale đầy đủ (sửa, huỷ đợt sale).
- Redis Sentinel, Cluster; Redis chỉ chạy một node như Kafka.
- Tracing, dashboard: giai đoạn 6. HPA scale Inventory khi flash sale: giai đoạn 8.
- Chuyển dữ liệu cũ (giỏ, sản phẩm) sang store mới: như các giai đoạn trước, `docker compose down -v` rồi `seed-demo.sh` lại.

**Phản mục tiêu**
- **Redis thành nguồn sự thật về tồn kho.** Mất dữ liệu Redis không bao giờ được dẫn tới bán vượt.
- **Người thua đi vào Saga rồi mới bị từ chối.** Như vậy là giữ nguyên vấn đề của giai đoạn 4.
- **Số liệu load test không kèm kiểm tra dữ liệu sau khi chạy.** "Đúng" phải được chứng minh bằng cách đếm lại đơn, tồn kho, số dư ví; không chỉ đếm mã trạng thái HTTP.
- **So sánh các chiến lược khoá không cùng ngữ nghĩa** (ví dụ một cách không kiểm tra giới hạn mỗi người 1 suất). Bảng so sánh khi đó vô nghĩa.
- **Rate limit chặn đám đông hợp lệ:** 1.000 người khác nhau, mỗi người bấm vài lần, không ai bị `429`.

## 3. Ràng buộc

- Giữ các ràng buộc của thiết kế tổng (mục 4) và spec giai đoạn 4 (mục 3): một container PostgreSQL, mỗi service một database; Docker Compose; vừa RAM khoảng 15 GB, mỗi container mới đặt `mem_limit`.
- Nhóm công nghệ chính của giai đoạn: **Redis**. Không thêm hạ tầng nào khác.
- Không đổi URL `/api/**` mà `web`, script và file `.http` đang dùng. Chỉ được thêm endpoint và thêm field.
- Phải xác minh khi lập kế hoạch (Context7): image Redis, Spring Data Redis đi kèm Spring Boot 4.1.3, module Redis của Testcontainers, cách làm rate limit với Spring Cloud Gateway Server MVC (có sẵn bộ lọc dựa trên Bucket4j hay phải tự viết), cách chạy Lua script từ Spring Data Redis.
- Mỗi mốc 5a, 5b, 5c kết thúc ở trạng thái **chạy được, có test, có tài liệu**.

## 4. Các quyết định

### 4.1 Thời điểm trừ hàng *(người làm dự án chọn: giữ như giai đoạn 4)*

| Cách | Đánh đổi |
|---|---|
| **1. Giữ hàng từ lúc đặt, tới khi thanh toán xong hoặc hết hạn** *(chọn)* | Không bán vượt, không cần hoàn tiền, báo hết hàng sớm. Điểm yếu: hàng bị giữ mà không ai trả tiền (bán thiếu, bị giữ hàng ác ý). Giai đoạn 5 giảm điểm yếu này bằng giới hạn 1 suất, hạn chót ngắn, mở lại suất, rate limit |
| 2. Giữ hàng lúc bấm Thanh toán | Người mua có thể biết hết hàng 10 phút sau khi đặt. Với flash sale, cao điểm dời sang luồng thanh toán, là luồng chậm nhất (gọi ví bên ngoài) |
| 3. Trừ hàng khi thanh toán thành công | Có thể trừ tiền mà không có hàng, bắt buộc phải hoàn tiền (phi mục tiêu của thiết kế tổng). Phá điều giai đoạn 4 đã chứng minh (K4, M1) |

### 4.2 Flash sale là gì *(người làm dự án chọn: một sự kiện bán hàng, bản tối thiểu)*

Một **đợt sale** gồm: một sản phẩm, giá sale, số suất, giờ bắt đầu, giờ kết thúc. Mỗi người mua được **tối đa 1 suất** trong một đợt. Người bán tạo đợt sale qua API và một form đơn giản. Người mua thấy đồng hồ đếm ngược trên trang sản phẩm, tới giờ thì nút "Mua ngay" hiện ra.

Đã cân nhắc: chỉ đánh dấu một sản phẩm là "nóng", không có đợt sale. Bị loại vì không có khoảnh khắc mở bán, nên không có cao điểm để đo, và khó kể thành câu chuyện nghiệp vụ.

### 4.3 Suất bị bỏ trống *(người làm dự án chọn A)*

| Hướng | Đánh đổi |
|---|---|
| **A. Mở lại suất trong lúc đợt sale còn chạy** *(chọn)* | Đơn sale có hạn chót thanh toán ngắn (mặc định 5 phút). Đơn sale bị huỷ thì suất quay lại, người bấm sau giành được. Đợt sale kết thúc mà còn suất thì phần đó về kho thường. Người bị từ chối phải tự bấm lại |
| B. Hàng chờ | Giống thật hơn, nhưng thêm hàng chờ, thông báo, trạng thái đơn mới |
| C. Chấp nhận bán thiếu | Đơn giản nhất, nhưng phải sửa định nghĩa K2 |

"Không bán thiếu" trong K2 có nghĩa: **trong giờ sale, còn người muốn mua thì suất không bị bỏ trống.**

### 4.4 Suất lấy từ đâu *(người làm dự án chọn: ngăn riêng)*

Tạo đợt sale 10 suất thì 10 đơn vị được **chuyển từ `available` sang ngăn của đợt sale**, trong cùng transaction. Người mua thường không lấy được hàng trong ngăn này. Hết đợt sale, suất chưa bán quay về `available`.

Đã cân nhắc: dùng chung kho, chỉ giới hạn số đơn sale. Bị loại vì khi đó người mua thường lấy hết hàng, Redis báo còn suất mà kho thật đã hết, người thắng ở Redis lại bị huỷ "Hết hàng". Số trong Redis và trong PostgreSQL không còn khớp nhau.

### 4.5 Thế nào là checkout trùng *(người làm dự án chọn B)*

| Hướng | Đánh đổi |
|---|---|
| A. Chỉ chống gửi lại cùng một request (`Idempotency-Key` do client sinh) | Cách chuẩn. Nhưng hai tab, hay một trang mới bấm lại trong khoảng trễ của outbox, mang hai khoá khác nhau nên vẫn tạo hai bộ đơn. Khoản nợ K3 của giai đoạn 4 chỉ giải một phần |
| **B. Chống cả checkout lại cùng một giỏ** *(chọn)* | Giỏ có **số phiên bản**, tăng mỗi lần giỏ thay đổi. Order ghi lại `(người mua, phiên bản giỏ)` cùng transaction với việc tạo đơn. Checkout lại cùng phiên bản giỏ thì nhận lại đúng bộ đơn cũ. Client API vẫn gửi được `Idempotency-Key` như cách A. Đổi lại: "trùng" có hai định nghĩa, phải giải thích trong tài liệu |

### 4.6 Cổng Redis và "Mua ngay" nằm ở đâu *(người làm dự án chọn A)*

| Hướng | Đánh đổi |
|---|---|
| **A. Inventory giữ cả ngăn sale lẫn bộ đếm Redis; Order hỏi Inventory (REST nội bộ) trước khi tạo đơn** *(chọn)* | Mỗi thứ một chủ: Inventory sở hữu đợt sale (giá, số suất, ngăn tồn kho, bộ đếm). Mở lại suất xảy ra ngay trong Inventory khi xử lý `ReleaseStock`. Đổi lại: "Mua ngay" có một lời gọi đồng bộ Order → Inventory; Inventory chết thì "Mua ngay" trả `503` (checkout thường không bị ảnh hưởng) |
| B. Order giữ bộ đếm Redis, Inventory giữ ngăn tồn kho | Nhanh hơn vài mili giây, không gọi ai. Nhưng số suất có hai chủ, cộng lại Redis không cùng transaction với PostgreSQL; lệch thì bán thiếu hoặc huỷ oan, khó giải thích |
| C. Thêm `flash-sale-service` | Thêm service chỉ để dời ranh giới; đi ngược "hạ tầng không phình to" |

### 4.7 Bảng so sánh chiến lược khoá đo ở đâu *(người làm dự án chọn A)*

Sau giai đoạn 4, Inventory gần như không còn tranh chấp: `ReserveStock` có key `orderId`, nằm trên 3 partition, mỗi partition xử lý tuần tự. So sánh khoá trên luồng đó cho kết quả gần như bằng nhau. Chỗ có tranh chấp thật là **thao tác giành suất**: rất nhiều request đồng thời cùng trừ một con số.

| Hướng | Đánh đổi |
|---|---|
| **A. Chiến lược giành suất đổi được bằng cấu hình, đo bằng chính load test K2 qua gateway** *(chọn)* | Số đo trên hệ thống thật; chính bảng này giải thích vì sao chọn Redis. Đổi lại: giữ 4 bản cài đặt trong code chính, ba bản chỉ để đo |
| B. Test JVM nhiều thread gọi thẳng hàm giành suất | Code gọn hơn, nhưng số liệu không qua HTTP, gateway, pool kết nối; không phải "dưới tải" |

### 4.8 Chia mốc *(quyết định của người viết)*

5a (Redis, Cart, chống trùng) → 5b (flash sale, rate limit, bảng so sánh) → 5c (tách Catalog). 5a đi trước vì 4.5 cần phiên bản giỏ. Rate limit ở 5b vì được đo cùng tải flash sale. 5c là mốc cuối, **độc lập**: tiêu chí "đúng và nhanh" không phụ thuộc vào nó; thiếu thời gian thì dời được mà không hỏng câu chuyện chính *(đề xuất của người viết, người làm dự án không phản đối)*.

### 4.9 Những chỗ chi tiết hơn hoặc khác thiết kế tổng

| Thiết kế tổng | Spec này | Lý do |
|---|---|---|
| 6.3.1: "khi reservation bị huỷ/hết hạn, bộ đếm Redis được cộng lại" | Chỉ cộng lại khi đợt sale còn chạy; sau đó suất về kho thường | Hết đợt sale thì không còn ai giành suất (4.3, 4.4) |
| 6.3.1: hạn chót thanh toán mặc định 15 phút | Đơn sale: 5 phút | Suất bị khoá ngắn, mở lại nhanh (4.3) |
| 7 "Giai đoạn 5": idempotency key "để client retry không tạo đơn trùng" | Chống cả checkout lại cùng một giỏ (phiên bản giỏ) | Giải trọn khoản nợ K3 của giai đoạn 4 (4.5) |
| 7 "Giai đoạn 5": "flash sale trong Inventory" | "Mua ngay" do Order nhận, hỏi Inventory giành suất | Order vẫn là bên duy nhất tạo đơn; Inventory sở hữu đợt sale (4.6) |
| 6.2: Cart dùng Redis | Redis là **nơi lưu chính** của giỏ, bật AOF | Giỏ không có bản sao ở đâu khác |

## 5. Kiến trúc sau giai đoạn 5

```
Trình duyệt ──► web :8081 ──► gateway :8080 (rate limit: Redis)
                                ├─ /api/checkout, /api/orders/**, /api/seller/shops/*/orders,
                                │  /api/flash-sales/*/orders                      ──► order-service :8084
                                ├─ /api/inventory/**  (gồm /api/inventory/flash-sales) ► inventory-service :8082 ── Redis (bộ đếm suất)
                                ├─ /api/cart/**                                    ──► cart-service :8088 ── Redis (giỏ)
                                ├─ /api/products/**, /api/shops/**, /api/seller/shops ► catalog-service :8089   (5c; trước đó: monolith)
                                └─ /internal/**                                    ──► (không có route → 404)

REST nội bộ (token service):
  order     ──► cart /internal/carts/{buyerId}               (checkout)
  order     ──► catalog /internal/products?ids=…              (checkout, Mua ngay)
  order     ──► inventory /internal/flash-sales/{id}/claims   (Mua ngay)
  cart      ──► catalog /internal/products?ids=…              (xem giỏ, thêm vào giỏ)
  inventory ──► catalog /internal/products/{id}               (như giai đoạn 4)

Kafka: như giai đoạn 4. Consumer xoá giỏ của order-events chuyển từ monolith sang cart-service.
```

| App | Module Maven | Cổng | Lưu trữ | Mốc | Ghi chú |
|---|---|---|---|---|---|
| **redis** | — | 6379 | — | 5a | một node, AOF |
| **cart-service** | `cart-service` | 8088 | Redis | 5a | thay module cart của monolith |
| monolith | `monolith` | 8090 | `marketplace` | đến 5c | 5a: chỉ còn Catalog; 5c: bị xoá |
| **catalog-service** | `catalog-service` | 8089 | `catalog` | 5c | thay monolith |
| inventory-service | | 8082 | `inventory` + Redis | 5b | đợt sale, giành suất |
| order-service | | 8084 | `orders` | 5a, 5b | chống trùng, Mua ngay |
| gateway | | 8080 | Redis | 5a, 5b, 5c | route Cart (5a), rate limit (5b), route Catalog (5c) |

Cổng mới và tên database `catalog` là quyết định của người viết.

## 6. Thiết kế chung

### 6.1 Redis *(quyết định của người viết)*

- Một container `redis`, bật **AOF** (`appendfsync everysec`): giỏ hàng được lưu chính ở đây.
- Mỗi service dùng Redis có **user ACL và tiền tố khoá riêng** (`cart:`, `inventory:`, `gateway:`), giữ tinh thần mỗi service một kho dữ liệu như PostgreSQL. Người lập kế hoạch chọn ACL hay số database của Redis nếu ACL phức tạp quá mức.
- `mem_limit` khoảng 256 MB, `maxmemory-policy noeviction`: Redis đầy thì báo lỗi, không lặng lẽ xoá giỏ.
- Redis chết là **lỗi tạm thời** theo 4.4 của spec giai đoạn 4: consumer thử lại; request HTTP trả `503`.

### 6.2 Hợp đồng message (chỉ thêm field)

| Loại | Field mới | Ghi chú |
|---|---|---|
| `ReserveStock` | `flashSaleId` (null với đơn thường), `buyerId` | Inventory lấy hàng từ ngăn sale; `buyerId` để đối chiếu suất đã giành (7.3) |
| Event của Order (cả 9 loại) | `flashSaleId`, `cartVersion` (null với đơn sale) | Cart dùng `cartVersion` để chỉ xoá đúng dòng (7.1); bỏ qua đơn sale |

### 6.3 Máy trạng thái đơn

Không đổi so với 6.5 của spec giai đoạn 4. Chỉ khác: đơn có `flashSaleId` thì hạn chót là `now + ORDER_FLASH_SALE_PAYMENT_DEADLINE` (mặc định 5 phút) khi sang `RESERVED`.

## 7. Thiết kế từng phần

### 7.1 cart-service (5a)

**Chuyển từ monolith:** module `cart` (controller, DTO, test), consumer `OrderPlaced`. Monolith xoá module này và bảng `cart_items`.

**Dữ liệu trong Redis** *(cấu trúc khoá để người lập kế hoạch chọn)*: mỗi người mua một giỏ gồm các dòng `{productId, quantity, addedAt, changedAtVersion}` và một **số phiên bản**. Mọi thay đổi (thêm, đổi số lượng, xoá, xoá do đặt đơn) tăng phiên bản và ghi `changedAtVersion` của dòng **nguyên tử** (Lua hoặc transaction của Redis). Thứ tự dòng là thứ tự thêm vào, như hiện nay.

**Endpoint** (giữ URL):
- `GET /api/cart` như hiện nay, thêm field `version`. Tên, giá, shop lấy từ Catalog theo lô. Sản phẩm không còn thì dòng bị đánh dấu không khả dụng (như hiện nay). **Catalog chết thì vẫn trả các dòng, không có tên và giá**, web hiện "Không tải được thông tin sản phẩm" *(quyết định của người viết: xem giỏ không nên phụ thuộc Catalog)*.
- `PUT /api/cart/items/{productId}`: kiểm tra sản phẩm tồn tại qua Catalog; Catalog chết thì `503`.
- `DELETE /api/cart/items/{productId}`: như hiện nay.
- `GET /internal/carts/{buyerId}` (vai trò service): `{version, lines[{productId, quantity}]}`.

**Consumer `order-events`** (group `cart-service`), chỉ xử lý `OrderPlaced` có `flashSaleId` rỗng: xoá các dòng của đơn **có `changedAtVersion ≤ cartVersion` của đơn**. Dòng được thêm lại hay sửa sau lúc checkout có phiên bản mới hơn nên được giữ. Việc này **giải khoản nợ "dòng mới thêm lại bị xoá"** của giai đoạn 4. Thao tác này tự nó idempotent (xoá lần hai không còn gì để xoá), nên cart-service **không cần bảng `processed_messages`**. Người lập kế hoạch xác minh `common` dùng được cho consumer không có database (dead-letter topic, phân loại lỗi), hoặc tách phần đó ra.

### 7.2 order-service

**Checkout chống trùng (5a).**
- Bảng mới `checkouts(checkout_id PK, buyer_id, cart_version, idempotency_key NULL, created_at)` với `UNIQUE(buyer_id, cart_version)` và `UNIQUE(buyer_id, idempotency_key)`.
- Luồng *(thứ tự là quyết định của người viết)*:
  1. Có header `Idempotency-Key` và đã có checkout cho `(buyer, key)`: trả lại bộ đơn đó, **không đọc giỏ**. Cùng khoá luôn nhận lại kết quả cũ, kể cả khi giỏ đã được xoá hay đã đổi: đó chính là trường hợp gửi lại sau khi mất câu trả lời, lý do tồn tại của khoá.
  2. Đọc giỏ từ cart-service, lấy `version`. Đã có checkout cho `(buyer, version)`: trả lại bộ đơn đó.
  3. Giỏ rỗng: `422` như hiện nay. Một checkout trùng không mang khoá ("tab thứ hai") đến sau khi giỏ đã được xoá rơi vào đây; đó là kết quả đúng, vì không có đơn trùng nào được tạo.
  4. Còn lại: tạo các đơn như giai đoạn 4, **cùng transaction** chèn dòng `checkouts` (kèm khoá nếu có). Hai checkout đồng thời đụng `UNIQUE`: bên thua đọc lại và trả kết quả của bên thắng.
- Trả lại kết quả cũ: `200`, cùng `checkoutId`, **trạng thái hiện tại** của các đơn (không phải bản chụp lúc đầu), header `Idempotent-Replayed: true` *(quyết định của người viết)*.
- Không có trường hợp "cùng khoá, khác nội dung → `422`": checkout không có body, nội dung của nó là giỏ, mà giỏ thay đổi đúng vì lần checkout đầu đã thành công *(quyết định của người viết, sau bước review)*.
- Dòng `checkouts` được giữ lại như bản ghi của lần checkout, không dọn *(quyết định của người viết; thay cho đề xuất "giữ 24 giờ" trong lúc thảo luận, vì giữ lại đơn giản hơn và bảng nhỏ)*.
- Web không phải gửi gì: Order tự lấy phiên bản giỏ.
- **Giới hạn còn lại** (ghi vào journal): người mua sửa giỏ trong khoảng trễ của outbox rồi checkout lại thì phiên bản đã khác, các dòng cũ chưa kịp xoá bị đặt lần nữa. Cửa sổ chỉ vài trăm mili giây và cần một thao tác sửa giỏ xen giữa.

**"Mua ngay" (5b): `POST /api/flash-sales/{saleId}/orders`** (buyer):
1. Hỏi Inventory: `POST /internal/flash-sales/{saleId}/claims` với `{buyerId}`.
   - Hết suất: `409`, ProblemDetail `code = SOLD_OUT`.
   - Chưa mở hoặc đã đóng: `409`, `code = SALE_NOT_OPEN`.
   - Người này đang giữ suất (đã giành, chưa bị trả lại): Inventory trả thành công lần nữa (giành suất idempotent theo người mua).
   - Người này đã dùng lượt của đợt (suất của họ đã bị trả lại, do đơn bị huỷ hay do quá thời hạn giữ suất): `409`, `code = ALREADY_USED`.
2. Tra sản phẩm ở Catalog (`/internal/products?ids=`) như checkout: tên, shop, chủ shop.
3. Trong một transaction: tạo đơn `PENDING`, 1 dòng, số lượng 1, **giá sale** (từ câu trả lời giành suất), `flash_sale_id`; ghi `ReserveStock(flashSaleId, buyerId)` và `OrderPlaced`. `UNIQUE(flash_sale_id, buyer_id)` trên `orders`: người mua đã có đơn của đợt này thì trả lại đơn đó (`200`).
4. Trả `200` kèm đơn.

Thứ tự 1 rồi 2 *(quyết định của người viết)*: người thua bị từ chối sau đúng một lời gọi. Lời gọi sang Inventory: read timeout 2 s, thử lại tối đa 2 lần (an toàn vì giành suất idempotent theo người mua), circuit breaker. Inventory hay Catalog chết: `503`, không tạo đơn.

**Hạn chót:** biến `ORDER_FLASH_SALE_PAYMENT_DEADLINE` (mặc định 5m).

### 7.3 inventory-service: đợt sale (5b)

**Dữ liệu** *(tên để người lập kế hoạch chọn)*: `flash_sales(id, product_id, shop_id, price, quota, remaining, starts_at, ends_at, status, version)`. `remaining` là **số đơn vị trong ngăn sale** (nguồn sự thật). `reservations` thêm cột `flash_sale_id`, `buyer_id`.

**Endpoint:**
- `POST /api/inventory/flash-sales` (seller, chủ sản phẩm; kiểm tra quyền qua Catalog như đặt tồn kho): `{productId, price, quota, startsAt, endsAt}`. Trong một transaction: `available -= quota` (không đủ thì `422`), tạo đợt sale `SCHEDULED`. Ràng buộc *(quyết định của người viết)*: mỗi sản phẩm tối đa một đợt `SCHEDULED` hay `OPEN` (trùng thì `409`); `quota` 1–1.000; `startsAt` sau thời điểm tạo; `endsAt` sau `startsAt`.
- `GET /api/inventory/flash-sales?productId=` và `GET /api/inventory/flash-sales/{id}` (công khai): giá, số suất, **số suất còn lại ước lượng** (đọc từ bộ đếm), giờ bắt đầu, kết thúc, trạng thái.
- `POST /internal/flash-sales/{id}/claims` (vai trò service): giành suất, xem 7.4. Trả `{flashSaleId, productId, price}`.

**Vòng đời đợt sale:** một job chạy mỗi giây chuyển `SCHEDULED → OPEN` khi tới `starts_at` (và nạp bộ đếm), `OPEN → ENDED` khi tới `ends_at`: `available += remaining`, `remaining = 0`, xoá bộ đếm. Giành suất kiểm tra giờ trực tiếp, không chờ job.

**Saga với đơn sale:**
- `ReserveStock` có `flashSaleId`: lấy 1 đơn vị từ `remaining` thay vì `available`. `remaining = 0` thì trả `StockReservationFailed(OUT_OF_STOCK)` như đơn thường.
- `CommitStock`: như đơn thường.
- `ReleaseStock` của đơn sale: đợt sale còn `OPEN` thì `remaining += 1` **và cộng lại bộ đếm** (mở lại suất, 4.3); đã `ENDED` thì `available += 1`.

**Bất biến và cách giữ** *(quyết định của người viết)*:
- **Không bao giờ bán vượt:** PostgreSQL (`remaining`, ràng buộc `CHECK ≥ 0`) quyết định. Bộ đếm chỉ để từ chối nhanh.
- **Mỗi lần giành suất có trạng thái** *(quyết định của người viết, sau bước review)*:
  - `CLAIMED`: đã giành, `ReserveStock` chưa tới Inventory;
  - `USED`: `ReserveStock` của người này đã tới, **bất kể** giữ được hàng hay bị `OUT_OF_STOCK`. Từ đây suất đi theo Saga: đơn bị huỷ thì `ReleaseStock` mở lại suất (nếu đã giữ được hàng);
  - `RETURNED`: quá thời hạn giữ suất mà vẫn `CLAIMED`, suất đã được cộng lại vào bộ đếm.
- Bộ đếm = `remaining` − số lần giành đang `CLAIMED`.
- **Suất bị rơi:** giành được suất mà đơn không bao giờ được tạo (Order chết giữa chừng, người mua không thử lại). "Mua ngay" thất bại sau khi giành mà người mua chưa có đơn của đợt thì Order trả suất ngay (`DELETE /internal/flash-sales/{id}/claims/{buyerId}`): lần giành `CLAIMED` bị xoá, bộ đếm cộng lại, người mua giành lại được. Phần còn lại do một job mỗi 5 s: chuyển các lần giành **còn `CLAIMED`** quá `FLASH_SALE_CLAIM_LEASE` (mặc định 30 s) sang `RETURNED` và cộng lại bộ đếm. Chỉ `CLAIMED` mới được trả, nên một suất không bao giờ được cộng lại hai lần (một lần do job, một lần do `ReleaseStock`). Nếu `ReserveStock` của một lần giành đã `RETURNED` vẫn đến sau đó (Kafka chết lâu hơn thời hạn giữ suất), nó vẫn bị PostgreSQL chặn đúng: còn hàng trong ngăn thì giữ được, hết thì `OUT_OF_STOCK`. Không bán vượt; bộ đếm có thể cho nhận dư một suất, và người thắng có thể bị huỷ oan; ghi vào giới hạn đã biết.
- **Mất dữ liệu Redis:** dựng lại bộ đếm từ `remaining` lúc khởi động và khi phát hiện thiếu khoá. Có thể nhận dư vài suất đang trên đường; các đơn đó bị PostgreSQL từ chối `OUT_OF_STOCK`. Không bán vượt.
- Mỗi người mua **tối đa 1 lần giành suất mỗi đợt**, kể cả khi đơn trước bị huỷ hay suất bị trả do quá hạn *(quyết định của người viết: chống giữ suất rồi bỏ lặp đi lặp lại)*. Giành lại khi đang `CLAIMED` hay `USED` thì thành công lần nữa (idempotent); khi đã `RETURNED`, hay đơn đã bị huỷ, thì `ALREADY_USED`. Suất được trả quay lại cho người khác.

### 7.4 Bốn chiến lược giành suất (5b)

Chọn bằng `FLASH_SALE_CLAIM_STRATEGY`, mặc định `redis`. Cả bốn phải có **cùng ngữ nghĩa** (7.3): còn suất, đang trong giờ sale; trạng thái `CLAIMED`/`USED`/`RETURNED` của từng người mua; idempotent theo người mua; `ALREADY_USED`; cộng lại khi mở suất; trả suất bị rơi.

| Giá trị | Cách | Nơi giữ bộ đếm và danh sách người đã giành |
|---|---|---|
| `pg-pessimistic` | `SELECT … FOR UPDATE` dòng đếm của đợt sale | PostgreSQL |
| `pg-optimistic` | đọc, ghi có điều kiện `version`, thử lại khi xung đột | PostgreSQL |
| `pg-atomic` | `UPDATE … SET claimable = claimable − 1 WHERE claimable > 0` | PostgreSQL |
| `redis` | một Lua script: kiểm tra và trừ bộ đếm, thêm người mua vào tập đã giành | Redis |

Ba cách PostgreSQL dùng một bộ đếm riêng (`claimable`) và bảng người đã giành `UNIQUE(flash_sale_id, buyer_id)`, **tách khỏi `remaining`**, để ngữ nghĩa giống hệt `redis`.

Bảng so sánh có thêm một dòng `redis` chạy order-service và inventory-service bằng **virtual threads** (thiết kế tổng liệt kê "virtual threads dưới tải") *(quyết định của người viết)*.

### 7.5 Gateway

- **5a:** route `/api/cart/**` sang cart-service, khai báo trước route monolith.
- **5b:** route Order thêm `/api/flash-sales/*/orders`. **Rate limit** theo `sub` của token cho `POST /api/checkout`, `POST /api/flash-sales/*/orders`, `POST /api/orders/*/pay`. Mặc định *(quyết định của người viết, đo lại khi làm)*: 5 request mỗi giây, cho dồn tối đa 10. Vượt thì `429` dạng ProblemDetail, kèm `Retry-After`. Bộ đếm trong Redis để nhiều instance gateway dùng chung. Biến `GATEWAY_RATE_LIMIT_ENABLED` để tắt khi cần.
- **5c:** route `/api/products/**`, `/api/shops/**`, `/api/seller/shops` sang catalog-service; xoá route `/api/**` mặc định sang monolith (đường dẫn lạ thì `404`).

### 7.6 Web

- **5a:** trang giỏ hiện "Không tải được thông tin sản phẩm" khi dòng không có tên. Không cần gửi khoá chống trùng (Order tự lấy phiên bản giỏ).
- **5b, trang sản phẩm:** có đợt sale `SCHEDULED` hay `OPEN` thì hiện khung sale: giá sale, giá thường gạch ngang, số suất còn lại (ước lượng), đồng hồ đếm ngược tới lúc mở bán hay lúc kết thúc (vài dòng JavaScript, như đồng hồ hạn chót ở giai đoạn 4). Khi `OPEN`, người mua thấy nút **"Mua ngay"**.
  - Thành công: chuyển tới trang đơn.
  - `SOLD_OUT`: "Đã hết suất. Suất có thể mở lại nếu người mua trước không thanh toán."
  - `SALE_NOT_OPEN`: "Đợt sale chưa bắt đầu hoặc đã kết thúc."
  - `ALREADY_USED`: "Bạn đã dùng lượt mua của đợt sale này."
  - `429`: "Bạn thao tác quá nhanh, thử lại sau vài giây."
- **5b, trang sản phẩm của người bán:** form tạo đợt sale (giá, số suất, giờ bắt đầu, giờ kết thúc).
- **5b, trang đơn:** đơn sale có nhãn "Flash sale"; đồng hồ hạn chót dùng hạn 5 phút có sẵn trong `paymentDeadline`.

```
Trà Ô Long hộp 200 g                        Nhà Trà
⚡ Flash sale   29.000 ₫   ~~59.000 ₫~~
Còn khoảng 7/10 suất · kết thúc sau 08:41
[ Mua ngay ]
```

### 7.7 catalog-service (5c)

Sau 5a, monolith chỉ còn Catalog. 5c **chuyển phần còn lại thành `catalog-service`**:
- module Maven mới, database `catalog` mới (migration Flyway viết lại gọn từ V1, không chép lịch sử V1–V12 của monolith);
- bỏ Spring Modulith, bảng `event_publication`, `ModularityTests`;
- xoá module `monolith`, container `monolith`, database `marketplace`;
- các service gọi `/internal/products…` đổi URL sang catalog-service, giữ nguyên đường dẫn;
- các script đang tắt monolith (`demo-outage-recovery.sh` bước "tắt monolith") đổi sang tắt catalog-service.

### 7.8 Bảo mật

- Client Keycloak mới `marketplace-cart`: service account, vai trò `service`, gọi `/internal/products` của Catalog.
- Endpoint `/internal/flash-sales/**` của Inventory nhận vai trò `service`; Order gọi bằng client `marketplace-order` có sẵn.
- `POST /api/inventory/flash-sales`: seller; `GET`: công khai. `POST /api/flash-sales/*/orders`: buyer.

### 7.9 Docker Compose và cấu hình

- Thêm `redis` (5a), `cart` (5a), `catalog` (5c); xoá `monolith` (5c). Script khởi tạo Postgres thêm database `catalog`.
- RAM *(ước tính, đo lại khi làm)*: Redis 256 MB, cart-service 320–384 MB; catalog-service thay monolith (512 MB → 384 MB).

| Biến | Mặc định | Ghi chú |
|---|---|---|
| `ORDER_FLASH_SALE_PAYMENT_DEADLINE` | 5m | script K2 đặt ngắn |
| `FLASH_SALE_CLAIM_STRATEGY` | `redis` | `pg-pessimistic`, `pg-optimistic`, `pg-atomic`, `redis` |
| `FLASH_SALE_CLAIM_LEASE` | 30s | trả suất bị rơi (trước đây 2m) |
| `GATEWAY_RATE_LIMIT_ENABLED` | true | |
| `GATEWAY_RATE_LIMIT_PER_SECOND`, `GATEWAY_RATE_LIMIT_BURST` | 5, 10 | |

## 8. Ba mốc triển khai

Mỗi mốc có plan riêng, viết khi bắt đầu mốc. Khi mốc kết thúc: CI xanh, `smoke.sh` xanh, README và mục 9 của thiết kế tổng được cập nhật, journal giai đoạn 5 có thêm phần của mốc đó.

### 5a — Redis, Cart và chống checkout trùng

**Phạm vi:** Redis trong Compose; `cart-service` (7.1); xoá module cart khỏi monolith; route Cart ở gateway; chống trùng ở checkout (7.2); client `marketplace-cart`; `cartVersion` trong event của Order.

**Hoàn thành khi:**
1. `smoke.sh` xanh, giỏ đi qua cart-service.
2. Test `checkoutTwiceAtOnce_createsOrdersOnce` được bật lại và xanh. Có test cho: cùng `Idempotency-Key`; cùng phiên bản giỏ từ "hai tab"; dòng thêm lại sau checkout không bị xoá.
3. `scripts/k3-duplicate-checkout.sh` chạy được (9.2): chỉ một bộ đơn cho mỗi người mua; số liệu vào journal.
4. `checkout-baseline` chạy lại: độ trễ checkout so với giai đoạn 4 (p95 25 ms).
5. `k6-duplicate-replay.sh` có group `cart-service` thay cho monolith.

### 5b — Flash sale, rate limit và bảng so sánh

**Phạm vi:** đợt sale trong Inventory (7.3); 4 chiến lược giành suất (7.4); "Mua ngay" ở Order; rate limit ở gateway; giao diện web (7.6).

**Hoàn thành khi:**
1. `smoke.sh` có đoạn flash sale: người bán tạo đợt 1 suất mở sau vài giây; người mua 1 bấm "Mua ngay" được đơn, người mua 2 nhận `SOLD_OUT`; người mua 1 thanh toán, đơn `PAID`.
2. `scripts/k2-flash-sale.sh` (9.2) đạt với chiến lược `redis`: đúng 10 đơn `PAID`, không bán vượt, kho khớp, mỗi người tối đa 1 đơn; người thua và người thắng đạt mục tiêu độ trễ (9.3).
3. Có **bảng so sánh** đủ 5 dòng (4 chiến lược, cộng `redis` với virtual threads) trong journal.
4. Test rate limit: một người vượt giới hạn nhận `429`, người khác không bị ảnh hưởng; trong K2 không ai bị `429`.
5. Có ADR-006 (Redis làm cổng chặn, PostgreSQL là nguồn sự thật, kèm bảng so sánh) và ADR-007 (thế nào là checkout trùng).

### 5c — Tách Catalog, monolith biến mất

**Phạm vi:** 7.7.

**Hoàn thành khi:**
1. Compose không còn monolith; `smoke.sh`, `demo-outage-recovery.sh`, `k6-duplicate-replay.sh` xanh.
2. README có sơ đồ kiến trúc mới, cổng mới, ghi chú `down -v`, cách chạy K2, K3.
3. Journal giai đoạn 5 hoàn chỉnh. Mục 9 của thiết kế tổng ghi giai đoạn 5 hoàn thành; bảng K1–K6 ghi K2, K3 **Đạt**.

## 9. Kiểm thử, script và số liệu

### 9.1 Test (JUnit, Testcontainers với Postgres, Kafka, Redis thật)

| Chứng minh | Ở đâu | Mốc |
|---|---|---|
| Mỗi thay đổi tăng phiên bản giỏ; `OrderPlaced` chỉ xoá dòng có `changedAtVersion ≤ cartVersion`; đơn sale bị bỏ qua; message trùng không đổi gì; Redis chết thì thử lại | cart-service | 5a |
| Checkout trùng: cùng phiên bản giỏ (tuần tự và đồng thời); cùng `Idempotency-Key`, kể cả gửi lại sau khi giỏ đã được xoá → kết quả cũ; không khoá, giỏ đã xoá → `422` giỏ rỗng, không tạo đơn | order | 5a |
| Mua ngay: được suất → đơn `PENDING` giá sale, hạn 5 phút sau khi giữ hàng; `SOLD_OUT`, `SALE_NOT_OPEN`, `ALREADY_USED` → không tạo đơn; người đã có đơn → trả đơn cũ; Inventory chết → `503` | order | 5b |
| Tạo đợt sale chuyển hàng từ `available`; thiếu hàng → `422`; trùng đợt → `409`; mở, đóng đúng giờ; hết đợt trả hàng về kho | inventory | 5b |
| **Với từng chiến lược** (test tham số hoá): N người giành đồng thời Q suất → đúng Q người thành công, không ai hai lần; giành lại khi `CLAIMED`/`USED` → idempotent; khi `RETURNED` → `ALREADY_USED`; job chỉ trả lần giành còn `CLAIMED`, không cộng bộ đếm hai lần | inventory | 5b |
| Giữ hàng đơn sale lấy từ ngăn sale; huỷ khi đợt còn chạy → mở lại suất (cả PostgreSQL và bộ đếm); huỷ sau khi hết đợt → về `available` | inventory | 5b |
| Suất bị rơi được trả sau thời hạn; mất bộ đếm Redis → dựng lại, không bán vượt | inventory | 5b |
| Rate limit: vượt → `429` + `Retry-After`; người khác không bị ảnh hưởng; tắt được | gateway | 5b |

### 9.2 Script kịch bản

| Script | Kịch bản | Mốc |
|---|---|---|
| `smoke.sh` | luồng chính, xem 8 | 5a–5c |
| `k3-duplicate-checkout.sh` (k6) | nhiều người mua, mỗi người bắn vài checkout đồng thời cùng một giỏ (một nửa cùng `Idempotency-Key`, một nửa không có header như "nhiều tab"), số request mỗi người nằm trong giới hạn rate limit. Câu trả lời đúng: `200` (lần tạo hoặc trả lại kết quả cũ), hoặc `422` giỏ rỗng cho request không khoá đến sau khi giỏ đã xoá. Sau đó đếm: mỗi người đúng một `checkoutId`, đơn và tồn kho khớp | 5a |
| `k2-flash-sale.sh` (k6) | tạo 1.000 người mua thử qua Admin API của Keycloak và nạp tiền ví (không thêm vào file realm); tạo đợt 10 suất; 1.000 người bấm trong khoảng 1 s sau giờ mở; người thắng thanh toán, trừ vài người được chọn để không thanh toán (hạn chót đặt ngắn); một nhóm người thua bấm lại định kỳ tới hết đợt. Sau đó kiểm tra: đúng 10 đơn `PAID`, `remaining` và bộ đếm bằng 0, `available + reserved` + số đã bán khớp số ban đầu, mỗi người tối đa 1 đơn sale, không ai bị `429`. Tham số chọn chiến lược; mỗi lần chạy ghi một file kết quả | 5b |
| `k6-duplicate-replay.sh` | thêm group `cart-service`; 5c bỏ group monolith | 5a, 5c |
| `demo-outage-recovery.sh` | bước "tắt monolith" thành "tắt catalog-service" | 5c |

### 9.3 Số liệu cho journal

- **Bảng so sánh chiến lược khoá** (K2): mỗi dòng một chiến lược, các cột: bán đúng 10 (có/không), số đơn sale bị huỷ `OUT_OF_STOCK`, throughput "Mua ngay", p50/p95/p99 của người thắng, p50/p95/p99 của người thua, lỗi (`5xx`).
- **Mục tiêu "nhanh"** với `redis` *(đề xuất, đo lại khi làm)*: người thua p95 < 50 ms; người thắng (nhận đơn `PENDING`) p95 < 100 ms.
- **Checkout thường** (baseline giai đoạn 4 chạy lại): p50, p95, p99. Mục tiêu: không chậm hơn giai đoạn 4 quá vài mili giây dù thêm bước chống trùng và thêm một chặng sang cart-service.
- **K3:** số checkout gửi, số `checkoutId` tạo ra, số lần trả lại kết quả cũ.

## 10. Tài liệu

- **ADR-006, Redis làm cổng chặn flash sale:** vì sao Redis chỉ để từ chối nhanh, PostgreSQL là nguồn sự thật; các bất biến ở 7.3; bảng so sánh 4 chiến lược; giới hạn (suất bị rơi, mất Redis).
- **ADR-007, thế nào là checkout trùng:** hai định nghĩa (gửi lại, cùng giỏ); vì sao chọn phiên bản giỏ; giới hạn còn lại (7.2).
- **Journal giai đoạn 5:** mỗi mốc một phần; số liệu 9.3; giới hạn đã biết.
- **README:** sơ đồ kiến trúc mới, cổng, cách chạy K2, K3, cách đổi chiến lược giành suất.
- **Thiết kế tổng mục 9:** tiến độ theo mốc, bảng K1–K6, nợ đã trả và nợ mới. **Mục 6.3.1** (đoạn "Flash sale"): bổ sung hạn 5 phút, mở lại suất trong giờ sale, ngăn riêng.

## 11. Để lại cho người lập kế hoạch

- Phiên bản và image (mục 3), xác minh bằng Context7.
- Cấu trúc khoá Redis của giỏ và của bộ đếm suất; Lua script hay transaction của Redis; ACL hay số database (6.1).
- `common` cho consumer không có database (7.1).
- Cách cài rate limit trên Gateway Server MVC.
- Tên bảng, cột, class, field DTO; mã lỗi ProblemDetail (giữ ý nghĩa ở 7.2, 7.3).
- Cách k6 lấy token cho 1.000 người mua thử mà không làm Keycloak thành nút thắt của bài đo (lấy token trong `setup()` trước khi bắt đầu đo).
- Thứ tự task trong từng mốc. Gợi ý cho 5b: đợt sale và ngăn tồn kho → giành suất `redis` → Mua ngay → web → rate limit → 3 chiến lược PostgreSQL → script K2 và số liệu → tài liệu.
- Gắn tag `phase-4` đã làm (`e15cc30`).
