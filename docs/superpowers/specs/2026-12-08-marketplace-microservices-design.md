# Thiết kế: Sàn TMĐT nhiều người bán — dự án portfolio microservice & hệ phân tán bằng Java

- Ngày: 2026-12-08
- Cập nhật: 2026-12-09 — chốt nghiệp vụ thanh toán, outbox và việc tách Order cho giai đoạn 4 (mục 2, 3, 6.2, 6.2.1, 6.3–6.3.4, 6.8, 7, 9 và mục mới 10)
- Cập nhật: 2026-12-22 — giai đoạn 8 thêm monitor realtime và benchmark sức chịu tải, tách thành 8a/8b/8c (mục 6.6, 7, 9); chi tiết ở [thiết kế monitor và benchmark](2026-12-22-giai-doan-8-monitor-va-benchmark-design.md)
- Trạng thái: đã duyệt (2026-12-09)

## 1. Mục đích và lý do

Dự án phục vụ một mục đích, **portfolio**: có một repo công khai thể hiện năng lực thiết kế hệ phân tán, đọc là hiểu, chạy được, có số liệu chứng minh.

Thời gian: khoảng 4–5 giờ/ngày (~30 giờ/tuần). Lộ trình đầy đủ 8 giai đoạn, ước tính 5–6 tháng.

Điểm khác biệt khi đưa vào portfolio không phải là "có nhiều service" mà là **câu chuyện tiến hoá có lý do**: bắt đầu từ monolith, tách service khi cần, gặp vấn đề phân tán thật, giải quyết, ghi lại quyết định (ADR) và đo được kết quả.

## 2. Bài toán nghiệp vụ

Một sàn thương mại điện tử **nhiều người bán**:

- **Người mua** xem sản phẩm, cho vào giỏ hàng (có thể chứa sản phẩm của nhiều shop), checkout, rồi **thanh toán từng đơn bằng ví điện tử** (giả lập) trước hạn chót.
- **Hệ thống** tạo **một đơn độc lập cho mỗi shop**; với từng đơn: giữ hàng trong kho, chờ người mua thanh toán, tạo vận đơn sau khi người bán xác nhận (chi tiết ở 6.3.1).
- **Người bán** quản lý sản phẩm, tồn kho và xác nhận đã chuẩn bị hàng cho đơn của shop mình.

### Các kịch bản lỗi phải xử lý (có chủ đích, đây là "phần trình diễn")

| # | Kịch bản | Kỳ vọng |
|---|----------|---------|
| K1 | Thanh toán thất bại sau khi đã giữ hàng | Người mua được thử lại đến hạn chót; quá hạn mà chưa thanh toán được thì hàng được trả lại kho, đơn chuyển trạng thái huỷ |
| K2 | Flash sale: 1.000 người cùng mua 10 sản phẩm | Bán đúng 10, không bán vượt, không bán thiếu |
| K3 | Người dùng bấm "Thanh toán" hai lần / client retry | Chỉ trừ tiền một lần |
| K4 | Payment service hoặc nhà cung cấp ví chết | Order service vẫn nhận đơn; đơn đang thanh toán được xử lý tiếp khi chúng sống lại; không có đơn nào bị trừ tiền mà không có hàng |
| K5 | Một service chậm bất thường | Không gây lỗi dây chuyền toàn hệ thống |
| K6 | Message bị gửi trùng hoặc đến sai thứ tự | Kết quả cuối vẫn đúng |

## 3. Mục tiêu, phi mục tiêu, phản mục tiêu

**Mục tiêu**
- Thể hiện bằng code chạy được các pattern: Saga, Transactional Outbox, idempotent consumer, circuit breaker, CQRS, database-per-service, API Gateway, distributed tracing.
- Mỗi giai đoạn kết thúc ở trạng thái **chạy được, có test, có tài liệu** — dừng ở đâu cũng có giá trị portfolio.
- Có số liệu đo (load test, trace, dashboard) cho các kịch bản K1–K6.

**Phi mục tiêu** (không làm, có thể thêm sau)
- Đánh giá/bình luận, khuyến mãi phức tạp, tìm kiếm nâng cao, chat, gợi ý sản phẩm.
- Tích hợp cổng thanh toán hay đơn vị vận chuyển thật (dùng giả lập).
- Thanh toán khi nhận hàng (COD) *(người làm dự án quyết định, 2026-12-09)*.
- Ví và đối soát chi trả cho người bán: đây là một miền riêng (sổ cái, phí sàn) và không phục vụ kịch bản nào trong K1–K6 *(đề xuất của người viết, 2026-12-09)*.
- Frontend đầy đủ (xem mục 6.8).
- Triển khai production trên cloud trả phí.

**Phản mục tiêu** (nếu xảy ra thì dự án thất bại dù code vẫn chạy)
- Dùng pattern mà không giải thích được vì sao cần — "microservice vì là microservice".
- Repo chỉ chạy được trên máy tác giả (phải `docker compose up` / một lệnh là chạy).
- Sao chép template/tutorial nguyên khối, không có quyết định thiết kế của riêng dự án.
- Hạ tầng phình to đến mức mất phần lớn thời gian vận hành thay vì xây các kịch bản K1–K6.

## 4. Ràng buộc

- Mỗi giai đoạn chỉ đưa vào **một nhóm công nghệ chính** để phạm vi đủ nhỏ, luôn kết thúc ở trạng thái chạy được.
- Chạy trên máy cá nhân (WSL2, ~15 GB RAM, 16 nhân) → toàn bộ hạ tầng chạy bằng Docker Compose, giai đoạn 8 dùng Kubernetes cục bộ (k3d). *(Quyết định của người viết)* Để vừa RAM:
  - **Một container PostgreSQL**, mỗi service một **database + user riêng**, không service nào được đọc database của service khác. Vẫn giữ đúng nguyên tắc database-per-service về mặt logic; ghi thành ADR.
  - Dùng **Compose profiles** (`core`, `observability`, `chaos`) để không phải bật mọi thứ cùng lúc; `docker compose --profile all up` vẫn chạy được toàn bộ.
  - Giới hạn heap JVM cho từng service (ví dụ `-XX:MaxRAMPercentage`).
- Không có chi phí cloud.
- Repo công khai trên GitHub → không commit secret.

## 5. Các hướng tiếp cận đã cân nhắc

| Hướng | Mô tả | Đánh đổi |
|-------|-------|----------|
| **1. Modular monolith → tách dần** *(đã chọn)* | Một app Spring Boot chia module rõ ràng, sau đó tách từng module thành service | Bắt đầu trong môi trường đơn giản; mỗi vấn đề phân tán xuất hiện có lý do; câu chuyện portfolio mạnh. Đổi lại: đến giai đoạn 3 mới có microservice, phải viết lại một phần khi tách |
| 2. Microservice ngay từ đầu | Dựng toàn bộ Spring Cloud, Kafka, 6–7 service từ tuần 1 | Nhanh có kiến trúc "trông đầy đủ" nhưng đưa vào quá nhiều thứ cùng lúc, khó debug, dùng pattern trước khi có lý do |
| 3. Bắt đầu 2 service rồi mở rộng | Order + Inventory gọi REST, mỗi giai đoạn thêm một service | Gặp vấn đề phân tán sớm hơn, nhưng gánh chi phí vận hành từ sớm và không có điểm so sánh với monolith |

**Lựa chọn: Hướng 1**, do người làm dự án chọn. Lý do: tạo câu chuyện tiến hoá có số liệu cho portfolio.

## 6. Kiến trúc và công nghệ

> Các lựa chọn trong mục này là **đề xuất của người viết thiết kế**, không phải do người làm dự án quyết định, trừ chỗ ghi rõ *(người làm dự án chọn)*; có thể thay đổi.

### 6.1 Ngôn ngữ và framework
- **Java 25 (LTS)** — dùng record, sealed interface, pattern matching. Virtual threads chưa bật mặc định: giai đoạn 3 đo K5 với thread thường trước (có thêm một phép đo với virtual threads), giai đoạn 5 mới bật làm mặc định và đo dưới tải.
- **Spring Boot 4.1.x**, **Spring Cloud 2025.1.x (≥ 2025.1.2)** — theo bảng tương thích của Spring Cloud, 2025.1.x hỗ trợ Boot 4.1 từ bản 2025.1.2. Phải xác minh lại trên start.spring.io khi khởi tạo; nếu không khớp thì lùi về Boot 4.0.x.
- **Maven**, repo dạng **monorepo multi-module** (một repo chứa tất cả service + module dùng chung tối thiểu). Lý do: Maven phổ biến trong hệ sinh thái Spring; monorepo dễ đọc cho người xem portfolio.
- **Spring Modulith** cho giai đoạn monolith — kiểm tra ranh giới module bằng test, và có cơ chế event nội bộ giống với event phân tán sau này.

### 6.2 Các bounded context / service đích

| Service | Trách nhiệm chính | Dữ liệu |
|---------|-------------------|---------|
| Catalog | Sản phẩm, shop, giá | PostgreSQL |
| Cart | Giỏ hàng | Redis |
| Order | Đơn theo từng shop (gom bằng `checkoutId`), điều phối Saga, hạn chót thanh toán | PostgreSQL |
| Inventory | Tồn kho, giữ hàng (reservation) | PostgreSQL (+ Redis cho flash sale) |
| Payment | Thanh toán của sàn: các lần thử thanh toán, gọi nhà cung cấp ví, idempotent theo lần thử (6.3.3) | PostgreSQL |
| Shipping | Vận đơn giả lập theo từng đơn, tự chuyển trạng thái như một đơn vị vận chuyển | PostgreSQL |
| Notification | Gửi email giả lập cho người mua và người bán, xem trong Mailpit | không/ít |
| Order Query | Read model lịch sử đơn (CQRS) | PostgreSQL hoặc Elasticsearch/OpenSearch — chốt ở giai đoạn 7 |

Hạ tầng chung: **API Gateway** (Spring Cloud Gateway), **Keycloak** (OAuth2/OIDC), **Kafka** (chế độ KRaft), **PostgreSQL**, **Redis**, **Mailpit** (máy chủ email giả, xem hộp thư trên web; từ giai đoạn 4).

**Ngoài sàn:** `wallet-provider` giả lập **nhà cung cấp ví điện tử bên ngoài** và giữ số dư của người mua (6.3.3). Nó không phải bounded context của sàn nên không nằm trong bảng trên *(người làm dự án đề xuất, 2026-12-09)*.

Không dùng Eureka/Config Server: trong Docker Compose dùng DNS của Compose, trên Kubernetes dùng Service DNS và ConfigMap. Ghi lý do thành ADR.

### 6.2.1 Tách Order ở giai đoạn 4 *(người làm dự án chọn, 2026-12-09)*

Spec đặt đích là mỗi bounded context thành một service: hướng 1 ở mục 5 là tách từng module, và mỗi lần tách làm lộ ra một vấn đề phân tán thật. Khi bắt đầu giai đoạn 4, việc tách Order được xem lại và giữ nguyên, vì có lý do giải thích được (theo phản mục tiêu ở mục 3):

1. **Ghi hai nơi.** Đặt đơn (database của Order) và xoá giỏ (database của monolith) không còn chung một transaction. Giải bằng outbox cộng một consumer ở phía giỏ hàng. Đây là ví dụ outbox thứ hai, nằm ngoài Saga, và là choreography thật giữa hai service.
2. **Sở hữu dữ liệu.** Order không đọc dữ liệu của Catalog, nên lúc đặt đơn nó chụp lại tên, giá sản phẩm và chủ shop (`sellerId`). Xác nhận đơn và danh sách đơn của shop kiểm tra quyền bằng `sellerId` đã chụp, không hỏi Catalog.
3. **Phụ thuộc đồng bộ chỉ còn lúc checkout:** Order gọi monolith để đọc giỏ và tra cứu sản phẩm theo lô, có timeout và circuit breaker như giai đoạn 3.
4. **Cô lập lỗi, trình diễn được.** Tắt monolith: các đơn đã tạo vẫn đi hết Saga (thanh toán, giao hàng). Tắt Order: người mua vẫn xem sản phẩm và thêm vào giỏ.

Nếu không tách lúc này, giai đoạn 5 phải gánh thêm việc tách Order bên cạnh flash sale, Redis và hai lần tách khác, và Saga đã viết trong monolith phải chuyển ra một lần nữa.

**Phạm vi:** chỉ tách **Order**; Catalog và Cart ở lại monolith đến giai đoạn 5 như lộ trình.
- Monolith mở endpoint `/internal/**` cho Order: đọc giỏ của người mua, tra cứu sản phẩm theo lô (tên, giá, shop, chủ shop). Gateway chuyển `/api/checkout`, `/api/orders/**` và `/api/seller/shops/*/orders` sang Order.
- Monolith có một consumer Kafka để xoá dòng khỏi giỏ khi nhận event đặt đơn. Ở giai đoạn 5, Cart service nhận lại consumer này.
- Mặt trái: giữa lúc tạo đơn và lúc giỏ được xoá có một khoảng trễ, bằng độ trễ của outbox. Người mua checkout lại trong khoảng đó thì tạo đơn trùng. Đây là một dạng của K3, giải bằng idempotency key ở giai đoạn 5.
- Đã cân nhắc cách khác: tách Order cùng Cart thành một service "giao dịch", như ByteDance và Taobao xếp giỏ hàng vào miền giao dịch. Cách này bỏ được việc ghi hai nơi, nhưng phải sửa lộ trình giai đoạn 5.

**Đối chiếu production** (tìm hiểu ngày 2026-12-09): các sàn lớn chia hệ thống theo **miền nghiệp vụ**, và đơn hàng/giao dịch luôn là một miền riêng. Taobao tách thành các "trung tâm" (người dùng, giao dịch, sản phẩm, shop) năm 2008–2009. Meituan tách hệ thống đơn hàng độc lập năm 2014. Shopee có đội Order riêng, và Douyin e-commerce chạy trên hàng nghìn microservice. Shopify là ngoại lệ: giữ lõi là modular monolith, chỉ tách vài phần có lý do riêng, vì họ ưu tiên tránh chi phí của hệ phân tán. Ở các sàn trên, mỗi lần tách đều có lý do cụ thể, và tách quá nhỏ có cái giá đo được: năm 2023 Douyin Live phải giảm bớt số service. Nguồn: [Shopee Insider](https://shopee.sg/blog/shopee-insider-backend-engineering-how-we-built-a-robust-server-to-support-hundreds-of-billions-of-requests-in-a-day/), [ByteDance đa vùng (InfoQ 2024)](https://www.infoq.cn/article/ItqowHjhW23S5yhYYg5v), [Douyin Live (QCon 2023)](https://qcon.infoq.cn/202309/beijing/presentation/5426), [Taobao (QCon 2015, PDF)](https://docs.huihoo.com/infoq/qconshanghai/2015/%E5%88%86%E5%B8%83%E5%BC%8F%E7%B3%BB%E7%BB%9F%E8%AE%BE%E8%AE%A1/QCon%E4%B8%8A%E6%B5%B72015-%E6%B7%98%E5%AE%9D%E6%8A%80%E6%9C%AF%E5%8F%91%E5%B1%95%E5%8E%86%E7%A8%8B%E5%92%8C%E6%9E%B6%E6%9E%84%E7%BB%8F%E9%AA%8C%E5%88%86%E4%BA%AB-%E7%8E%8B%E6%99%B6%E6%98%B1%EF%BC%88%E6%B2%88%E8%AF%A2%EF%BC%89.pdf), [Meituan](https://tech.meituan.com/2016/09/09/mt-waimai-order-evolution.html), [Shopify](https://shopify.engineering/deconstructing-monolith-designing-software-maximizes-developer-productivity).

### 6.3 Luồng checkout và thanh toán (đích ở giai đoạn 4)
Saga **dạng điều phối (orchestration)** đặt trong Order service, chạy **riêng cho từng đơn (mỗi shop một đơn)**. Checkout chỉ tạo đơn rồi trả lời ngay. Giữ hàng và thanh toán chạy bất đồng bộ, người mua theo dõi trạng thái trên trang đơn.

```
Order: tạo đơn (PENDING) ──► Inventory: giữ hàng
  ├─ hết hàng ──► Order: CANCELLED (OUT_OF_STOCK)
  └─ giữ được ──► Order: RESERVED ("Chờ thanh toán", đếm ngược tới hạn chót)
        ├─ người mua bấm "Thanh toán" ──► Order: PAYING ──► Payment ──► wallet-provider: trừ tiền
        │     ├─ ví không đủ tiền ──► Order: RESERVED (còn hạn thì thử lại được)
        │     └─ trừ được ──► Order: PAID ──► Inventory: chốt hàng
        │           └─ người bán xác nhận ──► SELLER_CONFIRMED
        │                 └─ (event) Shipping ──► SHIPPING ──► DELIVERED
        ├─ quá hạn chót ──► Inventory: trả hàng ──► Order: CANCELLED (PAYMENT_EXPIRED)
        └─ người mua huỷ ──► Inventory: trả hàng ──► Order: CANCELLED (BUYER_CANCELLED)
```

Order, Inventory và Payment trao đổi lệnh và kết quả qua Kafka, phát message bằng **Transactional Outbox** (6.3.4), consumer **idempotent**. Shipping, Notification và việc xoá dòng khỏi giỏ hàng nghe event theo kiểu **choreography**, để repo minh hoạ cả hai kiểu và có ADR so sánh. Riêng Payment gọi wallet-provider bằng REST đồng bộ, vì đó là API của một bên ngoài sàn (6.3.3).

*(Quyết định của người viết)* Shipping là đơn vị vận chuyển giả lập: sau khi người bán xác nhận, nó tạo vận đơn, rồi tự chuyển sang "đang giao" và "đã giao" sau một khoảng thời gian cấu hình được. Notification gửi email cho người mua khi đơn chờ thanh toán, thanh toán thất bại, đã thanh toán, bị huỷ, đang giao và đã giao; gửi cho người bán khi shop có đơn mới đã thanh toán.

### 6.3.1 Quy tắc nghiệp vụ của checkout và thanh toán

**Đơn nhiều shop — mỗi shop là một đơn độc lập** *(người làm dự án chọn, lý do: giữ nghiệp vụ đơn giản khi mới bắt đầu)*:
- Một lần checkout giỏ hàng nhiều shop tạo ra **N đơn độc lập, mỗi shop một đơn**. Các đơn chỉ chung một `checkoutId` để người mua xem gộp; ngoài ra không ràng buộc nhau.
- **Mỗi đơn chạy Saga riêng và thanh toán riêng.** Shop A hết hàng thì chỉ đơn của shop A bị huỷ; đơn của shop B vẫn đi tiếp.
- Phản hồi checkout trả về danh sách đơn vừa tạo. Người mua theo dõi trạng thái từng đơn, vì giữ hàng và thanh toán chạy bất đồng bộ.

**Thanh toán trả trước bằng ví điện tử** *(người làm dự án chọn, 2026-12-09)*:
- Người mua thanh toán **từng đơn** bằng ví điện tử giả lập (6.3.3). Không có thanh toán khi nhận hàng (COD). Đơn giữ được hàng thì chuyển sang "Chờ thanh toán", kèm **hạn chót thanh toán** tính từ lúc giữ hàng thành công (mặc định 15 phút, cấu hình được).
- Thanh toán thất bại (ví không đủ tiền) thì đơn quay về "Chờ thanh toán", và người mua **được thử lại đến hạn chót**. Quá hạn mà chưa thanh toán được thì đơn bị huỷ, hàng được trả về kho.
- **Order là bên duy nhất quyết định khi nào đơn hết hạn.** Inventory chỉ có **TTL lưới an toàn 24 giờ**, để dọn hàng kẹt khi Order mất dấu đơn (kiểu M4). Giới hạn đã biết: nếu nhà cung cấp ví chết lâu hơn 24 giờ trong lúc đơn đang thanh toán, hàng có thể đã về kho trước khi tiền bị trừ. Trường hợp này phải đối soát thủ công.

**Chi tiết luồng thanh toán** *(quyết định của người viết)*:
- Mỗi lần bấm "Thanh toán" là một **lần thử**. Trong lúc chờ kết quả, đơn ở trạng thái `PAYING`, và bấm thêm không tạo lần thử mới.
- **Hạn chót chỉ chặn việc bắt đầu một lần thử.** Lần thử đã bắt đầu thì kết quả về lúc nào cũng được tính, và Order không bao giờ huỷ đơn đang `PAYING`. Nhờ vậy không có chuyện tiền đã bị trừ mà đơn bị huỷ (M1), và dự án **không cần hoàn tiền**. Lần thử thất bại khi đã quá hạn thì đơn bị huỷ ngay.
- Người mua tự huỷ được đơn khi đơn còn "Chờ thanh toán" (`RESERVED`). Từ `PAYING` trở đi thì không.
- Các dòng đã đặt được xoá khỏi giỏ ngay khi tạo đơn, và không quay lại giỏ nếu đơn bị huỷ. Mỗi đơn có nút "Thanh toán" riêng, không có nút thanh toán tất cả.
- Người bán thấy cả đơn "Chờ thanh toán" của shop mình (lọc được theo trạng thái), nhưng chỉ xác nhận được đơn đã thanh toán.

**Xác nhận của người bán** *(quyết định của người viết, để giữ đơn giản)*: chỉ xảy ra **sau khi đã thanh toán** và chỉ có nghĩa "đã chuẩn bị hàng" → kích hoạt Shipping. Người bán **không từ chối đơn** trong phạm vi dự án, nên không cần luồng hoàn tiền. Hoàn tiền/từ chối đơn là ứng viên mở rộng sau giai đoạn 8 (mục 10).

Vòng đời một đơn: `PENDING → RESERVED ⇄ PAYING → PAID → SELLER_CONFIRMED → SHIPPING → DELIVERED`, hoặc `CANCELLED` khi hết hàng (`OUT_OF_STOCK`), quá hạn thanh toán (`PAYMENT_EXPIRED`) hay người mua huỷ (`BUYER_CANCELLED`).

**Hạn chót thanh toán thay cho TTL giữ hàng** *(cập nhật 2026-12-09)*: bản trước của spec cho mỗi lần giữ hàng một TTL do Inventory tự giải phóng. Nay thời hạn giữ hàng chính là hạn chót thanh toán do Order giữ (ở trên). Với K4: Order vẫn nhận đơn và nhận lệnh thanh toán khi Payment hoặc nhà cung cấp ví chết. Đơn đang thanh toán giữ hàng cho đến khi có kết quả; đơn không được thanh toán thì hết hạn và trả hàng về kho. Nhờ vậy K2 (không bán thiếu) và K4 (không mất tiền mà không có hàng) không mâu thuẫn.

**Flash sale** *(quyết định của người viết)*: đi qua **cùng luồng Saga** với checkout thường, không làm đường tắt riêng. Redis đóng vai trò **cổng chặn** (giảm bộ đếm nguyên tử trước khi tạo đơn) để cắt bớt tải; **PostgreSQL vẫn là nguồn sự thật** về tồn kho. Khi reservation bị huỷ/hết hạn, bộ đếm Redis được cộng lại. *(Cập nhật 2026-12-13, giai đoạn 5b:)* một đợt sale có **ngăn hàng riêng** (`quota` chuyển từ `available` sang đợt sale, hết đợt thì về lại); người mua **giành suất trước khi tạo đơn**, người thua bị từ chối ngay mà không có đơn; **hạn thanh toán của đơn sale là 5 phút** (đơn thường 15 phút); đơn quá hạn hay bị huỷ **mở lại suất trong giờ sale** (bộ đếm được cộng lại), sau giờ sale thì hàng về `available`. Chi tiết và giới hạn ở [ADR-006](../../adr/0006-redis-as-the-flash-sale-gate.md). Tiêu chí K2: **đúng 10 đơn được thanh toán thành công, không hơn**; lượng còn lại bị từ chối rõ ràng.

### 6.3.2 Thiết kế event để dựng lại read model *(quyết định của người viết)*
Ngay từ giai đoạn 4, event nghiệp vụ của Order mang **đầy đủ trạng thái cần cho phía đọc** (event-carried state transfer), không chỉ ID. Topic dùng cho read model đặt retention vô hạn (hoặc compaction theo khoá đơn hàng) để giai đoạn 7 có thể replay từ Kafka.

### 6.3.3 Ví điện tử giả lập (wallet-provider) và Payment *(chốt 2026-12-09)*

**Vì sao ví là service riêng, nằm ngoài sàn** *(người làm dự án đề xuất)*: sàn quản lý đơn, không quản lý số dư của người mua. `wallet-provider` đóng vai nhà cung cấp ví/cổng thanh toán bên ngoài: nó là bên trả lời người mua đã bị trừ tiền hay chưa. Payment là phần của sàn làm việc với nhà cung cấp đó. Người làm dự án chọn kiểu **trừ tiền thẳng từ ví đã liên kết, server gọi server** (không có trang chuyển hướng, không có webhook) và mức giả lập **đơn giản**.

**wallet-provider** *(chi tiết là quyết định của người viết)*:
- `POST /wallets/{buyerId}/debits` với `{merchantTxnId, amount}`, trả `SUCCEEDED` hoặc `INSUFFICIENT_FUNDS`. Idempotent theo `merchantTxnId`: gửi lại cùng mã thì nhận lại kết quả lần đầu, không trừ thêm; cùng mã mà khác số tiền thì trả `409`.
- `POST /wallets/{buyerId}/top-ups` với `{amount}`, chỉ dùng cho script và dữ liệu demo. Ví được tạo ở lần nạp đầu tiên.
- Database `wallet`: `wallets(buyer_id, balance)` và `debits(merchant_txn_id UNIQUE, buyer_id, amount, status, created_at)`. Trừ tiền trong một transaction bằng `UPDATE … WHERE balance >= ?`, nên số dư không bao giờ âm.
- Xác thực bằng API key tĩnh, giống khoá merchant mà nhà cung cấp thật cấp cho sàn. Không dùng Keycloak, vì nhà cung cấp không dựa vào hệ thống đăng nhập của sàn. Không có Kafka, không có outbox. Trong profile `chaos`, Payment gọi wallet-provider qua Toxiproxy để tái hiện K4 và trường hợp trả lời chậm.
- **Không làm:** hoàn tiền, giao diện, hiển thị số dư trên web, hạn mức, phí, nhiều loại tiền, webhook, API tra cứu giao dịch.

**Payment** *(quyết định của người viết)*:
- Mỗi lần thử có một `merchantTxnId` cố định. Payment **ghi lần thử vào database trước**, rồi mới gọi wallet-provider.
- Hết thời gian chờ mà chưa có câu trả lời thì **gửi lại đúng `merchantTxnId` đó**, giãn cách tăng dần (tối đa khoảng 30 giây, không giới hạn số lần), cho tới khi có câu trả lời dứt khoát. Một job định kỳ quét các lần thử chưa rõ kết quả, nên Payment chết giữa chừng thì khởi động lại vẫn làm tiếp. Lệnh trùng từ Kafka bị bỏ qua.
- Cùng với quy tắc "không huỷ đơn đang `PAYING`" (6.3.1), trả lời chậm hay mất trả lời (M1) không thể khiến người mua bị trừ tiền hai lần, hay bị trừ tiền mà đơn bị huỷ.
- Bỏ quy tắc giả "đơn trên 10.000 thì bị từ chối" của `FakePaymentGateway`. Thanh toán thất bại giờ chỉ có một lý do thật: ví không đủ tiền.

### 6.3.4 Transactional Outbox: tự viết *(người làm dự án chọn, 2026-12-09)*

Chọn sau khi so sánh với Debezium (CDC qua Kafka Connect). Mỗi service phát message (Order, Inventory, Payment, Shipping) có bảng `outbox`, ghi **cùng transaction** với dữ liệu nghiệp vụ. Một job trong chính service quét bảng định kỳ (polling publisher), gửi lên Kafka, đợi Kafka xác nhận rồi mới đánh dấu đã gửi. Dòng đã gửi được dọn định kỳ. Phần dùng chung đặt trong module `common`.

- **Lý do:** mỗi giai đoạn chỉ thêm một nhóm công nghệ chính (mục 4), và ở giai đoạn 4 nhóm đó là Kafka. Kafka Connect thêm một JVM (ước khoảng 0,7–1 GB, chưa đo) và một hệ thống phải theo dõi (replication slot, WAL), tức đụng phản mục tiêu "hạ tầng phình to". Tự viết thì người đọc repo thấy rõ cơ chế at-least-once, thứ tự theo khoá và chỗ có thể gửi trùng. Độ trễ vài trăm mili giây của job quét không ảnh hưởng K1, K4, K6.
- **Chuẩn bị sẵn** *(quyết định của người viết)*, để các giai đoạn sau không phải làm lại:
  - Tên cột theo mặc định của Outbox Event Router (Debezium): `id`, `aggregatetype` (chọn topic), `aggregateid` (key của message, giữ thứ tự theo đơn), `payload`. Cột `type` (loại event) được job gửi đặt vào header Kafka; Debezium làm được việc tương tự bằng `table.fields.additional.placement`.
  - Cột `tracingspancontext` lưu ngữ cảnh trace (JSON, có `traceparent`) để giai đoạn 6 nối trace từ request HTTP qua Kafka. Đây cũng là tên cột mặc định Debezium dùng để đọc ngữ cảnh trace.
  - Job gửi lấy advisory lock của PostgreSQL (`pg_try_advisory_lock`) trước mỗi lượt quét. Khi chạy nhiều instance (HPA ở giai đoạn 8), chỉ một instance gửi, nên không gửi trùng hay sai thứ tự.
- Gửi theo kiểu at-least-once, nên mọi consumer phải **idempotent**. Message không xử lý được sau vài lần thử thì sang **dead-letter topic**.
- ADR về outbox có mục **"khi nào chuyển sang Debezium"**: khi cần độ trễ thấp, khi việc quét bảng thành gánh nặng cho database, hoặc khi nhiều service cần một nền tảng CDC chung. Thử CDC thật nằm ở mục 10.

### 6.4 Kiểm thử
- JUnit 5, AssertJ, **Testcontainers** (Postgres, Kafka, Redis thật trong test).
- Spring Modulith test cho ranh giới module.
- Contract test giữa service (Spring Cloud Contract hoặc Pact — chốt ở giai đoạn 8).
- Load test bằng **k6** cho K2, K3.
- Chaos đơn giản: tắt container, **Toxiproxy** để gây chậm mạng cho K4, K5.

### 6.5 Observability
Micrometer + **OpenTelemetry** → stack Grafana (Prometheus/Tempo/Loki, có thể dùng image `grafana/otel-lgtm` cho gọn). Correlation ID xuyên suốt request và message.

### 6.6 Triển khai
- Giai đoạn 1–7: Docker Compose, một lệnh để chạy toàn bộ.
- Giai đoạn 8: Kubernetes cục bộ (k3d), Helm chart, readiness/liveness probe, HPA; monitor realtime và benchmark sức chịu tải chạy trên k3d (thêm 2026-12-22).
- CI: GitHub Actions (build, test, build image) từ giai đoạn 1.

### 6.7 Tài liệu trong repo
- `README.md`: giới thiệu, sơ đồ kiến trúc, cách chạy, link demo.
- `docs/adr/`: mỗi quyết định kiến trúc quan trọng một ADR.
- `docs/journal/` hoặc mục "Tiến hoá" trong README: mỗi giai đoạn một bài ngắn — vấn đề gặp phải, cách giải, số liệu trước/sau.
- Sơ đồ C4 (context, container) cập nhật theo từng giai đoạn.

### 6.8 Giao diện demo
Không làm frontend đầy đủ. "Bộ demo" gồm: Swagger/OpenAPI qua Gateway, collection HTTP (Bruno hoặc file `.http`), script kịch bản K1–K6, dashboard Grafana, hộp thư Mailpit (email do Notification gửi, từ giai đoạn 4).

**Đã làm (trước giai đoạn 3):** giao diện web cho **người mua và người bán** — app Spring Boot riêng `web` (Thymeleaf + HTMX, cổng 8081), đăng nhập Keycloak phía server và gọi API bằng token của người dùng. Xem [thiết kế web UI](2026-12-08-web-ui-buyer-seller-design.md). Giao diện admin/monitor hệ thống vẫn để sau, cùng giai đoạn 5–6.

**Giai đoạn 4 thêm vào web** *(quyết định của người viết)*: nút "Thanh toán" cho từng đơn và đồng hồ đếm ngược tới hạn chót; người bán lọc được đơn "Chờ thanh toán". Web không hiển thị số dư ví, vì ví thuộc nhà cung cấp bên ngoài; người chạy demo nạp tiền bằng script.

## 7. Lộ trình 8 giai đoạn

Thời lượng ước tính với ~30 giờ/tuần. Mỗi giai đoạn có: **công nghệ**, **xây gì**, **tiêu chí hoàn thành**.

### Giai đoạn 1 — Nền tảng dự án & module Catalog (2–3 tuần)
- **Công nghệ:** Maven, Spring Boot, Spring Web, Spring Data JPA, Flyway, Bean Validation, xử lý lỗi (ProblemDetail), test với JUnit + Testcontainers.
- **Xây:** module **Catalog** (shop, sản phẩm) — CRUD, phân trang, validation; Docker Compose với PostgreSQL; GitHub Actions chạy test.
- **Hoàn thành khi:** `docker compose up` chạy app + DB; API Catalog có test tích hợp với Postgres thật; CI xanh.

### Giai đoạn 2 — Modular monolith hoàn chỉnh (3 tuần)
- **Công nghệ:** Spring Modulith, domain event nội bộ, transaction trong JPA, optimistic locking, Spring Security + OAuth2 Resource Server với Keycloak.
- **Xây:** thêm module Cart, Order (checkout tạo một đơn cho mỗi shop), Inventory (giữ hàng), Payment (giả lập); luồng checkout end-to-end trong **một DB** (mỗi đơn một transaction); phân quyền người mua/người bán.
- **Hoàn thành khi:** checkout chạy end-to-end; test Modulith xác nhận ranh giới module; đo baseline (độ trễ checkout, throughput) bằng k6 làm mốc so sánh; ADR-001 "Vì sao bắt đầu bằng modular monolith".

### Giai đoạn 3 — Tách service đầu tiên & giao tiếp đồng bộ (3 tuần)
- **Công nghệ:** database-per-service, REST client (RestClient / HTTP interface), Spring Cloud Gateway, Resilience4j (timeout, retry, circuit breaker, bulkhead), health check.
- **Xây:** tách **Inventory** và **Payment** thành service riêng với DB riêng; Gateway làm cửa vào duy nhất; checkout gọi REST đồng bộ.
- **Hoàn thành khi:** chạy được kịch bản **K5** (Toxiproxy làm chậm Inventory → circuit breaker mở, hệ thống không sập); quan sát và ghi lại vấn đề **mất nhất quán** khi Payment lỗi giữa chừng — đây là "nỗi đau" dẫn tới giai đoạn 4; ADR về ranh giới service.

### Giai đoạn 4 — Event-driven & Saga (3–4 tuần) ⭐ mốc "đủ để đưa vào portfolio"
- **Công nghệ:** Kafka (topic, partition, consumer group, offset), Spring for Apache Kafka, Transactional Outbox (tự viết, 6.3.4), idempotent consumer, Saga orchestration vs choreography, dead-letter topic.
- **Xây:** checkout chuyển sang Saga bất đồng bộ qua Kafka, có bước người mua bấm "Thanh toán" và hạn chót thanh toán (6.3, 6.3.1); outbox trong Order/Inventory/Payment/Shipping; tách **Order** thành service (6.2.1), Catalog và Cart ở lại monolith đến giai đoạn 5; thêm **wallet-provider** giả lập nhà cung cấp ví (6.3.3); thêm **Shipping** và **Notification** nghe event, email xem trong Mailpit.
- **Hoàn thành khi:** chạy được **K1**, **K4**, **K6** bằng script; M1–M4 có test chứng minh không còn xảy ra; README có sơ đồ Saga + mô tả các kịch bản lỗi; ADR về outbox (có mục "khi nào chuyển sang Debezium"), về orchestration vs choreography, và về việc tách Order.
- **Lưu ý:** phạm vi đã lớn hơn lúc ước tính 3–4 tuần (thêm wallet-provider và bước người mua thanh toán); kế hoạch giai đoạn 4 sẽ ước lượng lại.

### Giai đoạn 5 — Đồng thời & tải cao (3 tuần)
- **Công nghệ:** race condition, pessimistic vs optimistic locking, Redis (atomic operation, Lua script), idempotency key, rate limiting, virtual threads dưới tải.
- **Xây:** chức năng **flash sale** trong Inventory; idempotency key cho API checkout, để client retry không tạo đơn trùng (thanh toán đã idempotent theo lần thử từ giai đoạn 4); rate limit ở Gateway; **Cart** chuyển sang service riêng dùng Redis, nhận lại consumer xoá giỏ (6.2.1); tách **Catalog** — phần cuối cùng còn lại của monolith — thành service riêng. Từ đây hệ thống hoàn toàn là microservice (quyết định của người viết).
- **Hoàn thành khi:** **K2** và **K3** pass dưới load test k6, có bảng so sánh các chiến lược khoá (độ đúng + throughput); bài journal có số liệu.

### Giai đoạn 6 — Observability & chịu lỗi (2–3 tuần)
- **Công nghệ:** OpenTelemetry, distributed tracing qua HTTP và Kafka, metrics (RED/USE), structured logging, SLO cơ bản.
- **Xây:** stack Grafana; dashboard cho checkout và Saga; trace xuyên suốt từ Gateway qua Kafka tới Shipping; bộ script chaos chạy lại K1–K6 kèm quan sát.
- **Hoàn thành khi:** mở một trace là thấy toàn bộ hành trình một đơn hàng; dashboard thể hiện được K4/K5 khi xảy ra; ảnh chụp đưa vào README.

### Giai đoạn 7 — CQRS & read model (3 tuần)
- **Công nghệ:** CQRS, projection từ event, eventual consistency phía đọc, rebuild read model.
- **Xây:** **Order Query** service — lịch sử đơn cho người mua, dashboard đơn cho người bán, dựng từ event Kafka; khả năng replay để dựng lại read model.
- **Hoàn thành khi:** truy vấn đơn không chạm vào DB của Order service; xoá read model và dựng lại được từ event; ADR chọn kho lưu read model.

### Giai đoạn 8 — Kubernetes, monitor, benchmark & hoàn thiện portfolio (7 tuần)
*Cập nhật 2026-12-22: thêm monitor realtime và benchmark sức chịu tải, tách thành ba mốc. Thiết kế: [monitor và benchmark](2026-12-22-giai-doan-8-monitor-va-benchmark-design.md).*
- **Công nghệ:** Kubernetes (Deployment, Service, ConfigMap, Secret, probe, HPA), Helm, `kube-state-metrics`, k6 ghi số liệu vào Prometheus, contract testing, build image (Buildpacks hoặc Jib).
- **8a — Kubernetes, Helm và monitor (3 tuần):** Helm chart cho toàn hệ thống trên k3d, mỗi pod có `requests`/`limits`; Grafana LGTM trên k3d cùng số liệu của Kubernetes (pod, CPU/RAM so với limit, restart, OOM, HPA); dashboard "Hệ thống" làm mới mỗi 5–10 s.
- **8b — Benchmark và report (2 tuần):** kịch bản S1 (hành trình trộn của người mua, tăng tải theo bậc tới khi vỡ SLO) và S2 (flash sale phóng to tới khi HPA scale Inventory); đo hai lớp (1 replica cố định, rồi HPA bật), mỗi lớp 3 lần; report Markdown tự sinh từ số liệu monitor trong lúc chạy.
- **8c — Contract test, CI và hoàn thiện (2 tuần):** contract test giữa các service; CI build và đẩy image; hoàn thiện README, sơ đồ C4, video/GIF demo, kết quả benchmark.
- **Hoàn thành khi:** một lệnh dựng toàn bộ hệ thống trên k3d; dashboard "Hệ thống" cho thấy hiện trạng realtime của mọi service; report trả lời được hệ thống chịu bao nhiêu user đồng thời và mỗi service xử lý được bao nhiêu, kèm điều kiện đo; HPA scale Inventory khi chạy flash sale; README đủ để người lạ hiểu và chạy trong 10 phút.

**Tổng:** khoảng 26–29 tuần (6–7 tháng), tính cả 4 tuần thêm cho giai đoạn 8 (2026-12-22).

## 8. Để lại cho người triển khai / lập kế hoạch
- Chốt phiên bản cụ thể (Spring Boot 4.1.x patch, Testcontainers, Kafka image) khi khởi tạo.
- Tên package, cấu trúc thư mục chi tiết, quy ước đặt tên topic Kafka.
- Mô hình dữ liệu chi tiết của từng service.
- Kế hoạch chi tiết (task-level) chỉ viết cho **giai đoạn đang làm**; các giai đoạn sau giữ ở mức roadmap và điều chỉnh dựa trên kết quả thực tế.

## 9. Tiến độ triển khai

Cập nhật ngày 2026-12-22 (giai đoạn 8: mốc 8a và 8b-1 đã xây xong; 8b-2 chưa làm). **Đã xong 5/8 giai đoạn**; giai đoạn 4 gồm 4a, 4b, 4c và giai đoạn 5 gồm 5a, 5b, 5c đều xong. Giai đoạn 6 đã xây xong, chờ đo trên máy local: mọi số đo của nó mới có trên runner GitHub Actions (4 lõi, 15 GiB). Giai đoạn 7: mốc 7a (tách phần đọc đơn) và 7b (dòng thời gian, tổng quan, tìm kiếm) đã xây xong; tiêu chí 4 của 7a và giao diện 7b chờ người kiểm tra trên trình duyệt, nên giai đoạn là 🟨 chứ chưa ✅. Số đo của 7b chỉ có trên runner GitHub Actions (4 lõi, 15 GiB).

| Giai đoạn | Trạng thái | Ghi chú |
|---|---|---|
| 1. Nền tảng & Catalog | ✅ Hoàn thành | |
| 2. Modular monolith hoàn chỉnh | ✅ Hoàn thành | CI xanh trên `main` |
| Giao diện web buyer/seller | ✅ Hoàn thành | Module `web`, [thiết kế](2026-12-08-web-ui-buyer-seller-design.md); admin/monitor để sau |
| 3. Tách service đầu tiên & giao tiếp đồng bộ | ✅ Hoàn thành | [Thiết kế](2026-12-08-giai-doan-3-tach-service-design.md), [ADR-002](../../adr/0002-service-boundaries-and-sync-calls.md), [journal](../../journal/phase-3-service-split.md) |
| 4. Event-driven & Saga ⭐ | ✅ Hoàn thành | Mốc "đủ để đưa vào portfolio". [Thiết kế](2026-12-09-giai-doan-4-event-driven-saga-design.md), [ADR-003](../../adr/0003-transactional-outbox.md), [ADR-004](../../adr/0004-split-order-in-phase-4.md), [ADR-005](../../adr/0005-orchestration-and-choreography.md), [journal](../../journal/phase-4-event-driven-saga.md). 4a: Kafka, outbox, consumer idempotent, tách Order, Saga với Inventory và Payment (ví giả trong process); M2–M4 đã giải. 4b: wallet-provider, Payment gửi lại cùng `merchantTxnId`, M1 đã giải, K1 và K4 đạt. 4c: shipping-service (giao hàng giả lập, `SHIPPING`, `DELIVERED`), notification-service (email qua Mailpit), `smoke.sh` tới `DELIVERED`, K6 thêm shipping và notification. CI xanh (gồm `compose-smoke`); kiểm tra trên trình duyệt chờ người kiểm tra |
| 5. Đồng thời & tải cao | ✅ Hoàn thành | [Thiết kế](2026-12-12-giai-doan-5-dong-thoi-va-tai-cao-design.md), [ADR-006](../../adr/0006-redis-as-the-flash-sale-gate.md), [ADR-007](../../adr/0007-what-counts-as-a-duplicate-checkout.md), [journal](../../journal/phase-5-concurrency-and-load.md). 5a: Redis, `cart-service` (giỏ có số phiên bản), checkout chống trùng, K3. 5b: flash sale (đợt sale có ngăn hàng riêng, "Mua ngay" giành suất trước khi tạo đơn, bốn chiến lược giành suất), rate limit ở gateway, bảng so sánh K2 năm dòng; mục tiêu độ trễ của `redis` chưa đạt trên runner 2 vCPU. 5c: Catalog thành `catalog-service`, monolith bị xoá. Kiểm tra trên trình duyệt chờ người kiểm tra |
| 6. Observability & chịu lỗi | 🟨 Đã xây xong, chờ đo trên máy local | [Thiết kế](2026-12-19-giai-doan-6-observability-chiu-loi-design.md), [ADR-008](../../adr/0008-traces-across-database-waits.md), [journal](../../journal/phase-6-observability-and-resilience.md). Một trace cho cả hành trình của đơn (ngữ cảnh trace lưu cùng dòng đang chờ trong database), Grafana LGTM trong profile `observability` sau công tắc `TELEMETRY_ENABLED`, hai dashboard có SLO, breaker cho route Catalog và Cart, timeout cho lời gọi lấy token service. Số đo (chi phí telemetry, K1–K6, D1–D4) chỉ có trên runner 4 lõi đã quá tải, K2 và một lần K3 trượt; cần đo lại trên máy local. Kiểm tra dashboard, trace và giao diện web trên trình duyệt chờ người kiểm tra |
| 7. CQRS & read model | 🟨 7a và 7b đã xây xong, chờ người kiểm tra trên trình duyệt và đo lại trên máy local | [Thiết kế](2026-12-21-giai-doan-7-cqrs-read-model-design.md), [journal](../../journal/phase-7-cqrs-read-model.md). 7a: `order-query-service` dựng read model chỉ từ `order-events` và trả lời mọi truy vấn đơn; gateway chia `GET`/`POST`; Order bỏ phần đọc; web hiện trang chờ cho đơn vừa đặt; `rebuild-order-query.sh`. Số đo chỉ có trên runner GitHub Actions (4 lõi, 15 GiB). "Mua ngay" trên trình duyệt chờ người kiểm tra. 7b: dòng thời gian, tìm kiếm đơn và tổng quan cho người bán, read model ở lại PostgreSQL ([ADR-009](../../adr/0009-postgresql-for-the-order-read-model.md)); tổng quan 366 ngày ở shop 100.000 đơn trượt mục tiêu (p95 1057,7 và 1079,0 ms so với 500 ms); checkout baseline sau chậm hơn trước khoảng 16%, chưa rõ nguyên nhân; giao diện 7b chờ người kiểm tra |
| 8. Kubernetes, monitor, benchmark & hoàn thiện | 🟨 8a và 8b-1 đã xây xong; 8b-2 và 8c chưa làm | [Journal](../../journal/phase-8-kubernetes-and-benchmark.md). 8a: cả hệ thống chạy trên k3d bằng hai chart Helm, dashboard "Hệ thống", K4 và K6 chạy được trên k3d; dashboard bằng mắt và giao diện web trên k3d chờ người kiểm tra. 8b-1: công cụ benchmark (`scripts/bench/bench.sh`, kịch bản S1 và S2, hai lớp, report tự sinh, dashboard "Benchmark"), chỉ chạy thử bằng profile `probe` trên runner; chưa có số đo. 8b-2 (đo thật trên máy của người làm dự án, report, kết luận) chưa làm. Ba mốc 8a (Kubernetes, Helm, monitor), 8b (benchmark, report), 8c (contract test, CI, README). [Thiết kế monitor và benchmark](2026-12-22-giai-doan-8-monitor-va-benchmark-design.md) đã duyệt (2026-12-22); [thiết kế Kubernetes của 8a](2026-12-22-giai-doan-8a-kubernetes-design.md) đã duyệt (2026-12-22) |

### Tiêu chí hoàn thành giai đoạn 2

| Tiêu chí | Kết quả |
|---|---|
| Checkout chạy end-to-end | Đạt: `scripts/smoke.sh`, chạy cả trong CI |
| Test Modulith xác nhận ranh giới module | Đạt: `ModularityTests` |
| Đo baseline bằng k6 | Đạt: p50 15,6 ms, p95 27,6 ms, p99 128,5 ms, ≈ 645 checkout/giây ([journal](../../journal/phase-2-modular-monolith.md)) |
| ADR-001 | Đạt: [ADR-001](../../adr/0001-start-with-modular-monolith.md) |

### Tiêu chí hoàn thành giai đoạn 3

| Tiêu chí | Kết quả |
|---|---|
| Inventory và Payment là service riêng, mỗi service một database | Đạt: `inventory-service`, `payment-service`; database `inventory`, `payment` trong cùng container PostgreSQL |
| Gateway là cửa vào duy nhất | Đạt: `gateway` (cổng 8080); `/internal/**` qua gateway trả 404, token người dùng gọi thẳng endpoint nội bộ nhận 403 (`smoke.sh` kiểm tra cả hai) |
| Checkout gọi REST đồng bộ, có timeout, circuit breaker, bulkhead, retry có chọn lọc | Đạt: charge không retry; test bằng WireMock (`CheckoutTests`, `ResilienceTests`) |
| K5: Inventory chậm thì hệ thống không sập | Đạt: xem sản phẩm p95 7 ms trong pha chậm (mức 3), so với 8,5 s ở mức 1; checkout `PAID` trở lại sau khi gỡ độ trễ mà không khởi động lại gì ([journal](../../journal/phase-3-service-split.md)) |
| Mất nhất quán được quan sát và ghi lại | Đạt: M1 tái hiện bằng `PaymentTimeoutTests` và `scripts/demo-payment-timeout.sh`; M2–M4 mô tả trong journal; trường hợp release đến trước reserve bị trễ quan sát được sau K5 và đã sửa |
| ADR về ranh giới service | Đạt: [ADR-002](../../adr/0002-service-boundaries-and-sync-calls.md) |
| Baseline qua gateway | Đo: p50 66,7 ms, p95 120,8 ms, p99 174,3 ms, ≈ 204 checkout/giây (giai đoạn 2: 15,6 / 27,6 / 128,5 ms, ≈ 645) |

### Tiêu chí hoàn thành mốc 4a

| Tiêu chí (spec giai đoạn 4, mục 8) | Kết quả |
|---|---|
| `smoke.sh` cho luồng bất đồng bộ xanh trong CI | Đạt: checkout hai shop → `RESERVED` → thanh toán → `PAID` → người bán xác nhận; đơn trên 10.000 thanh toán thất bại, quay về `RESERVED`, người mua huỷ, tồn kho trở lại; giỏ được xoá; `/internal/carts/...` 404 qua gateway, 403 với token người dùng |
| Test cho M2, M3, M4 và K6 | Đạt: danh sách test ở [journal giai đoạn 4](../../journal/phase-4-event-driven-saga.md) |
| `demo-outage-recovery.sh` | Đạt: Kafka chết thì checkout vẫn `200`, đơn sang `RESERVED` 49 s sau khi Kafka bật lại; Order bị `kill` sau checkout thì đơn sang `RESERVED` 43 s sau khi bật lại; monolith chết thì đơn đã có vẫn thanh toán và xác nhận được; Order chết thì vẫn xem sản phẩm, sửa giỏ |
| `k6-duplicate-replay.sh` với order, inventory, payment, monolith | Đạt: hơn 113 nghìn message được đọc lại từ đầu, trạng thái trước và sau y hệt |
| ADR-003, ADR-004 | Đạt: [ADR-003](../../adr/0003-transactional-outbox.md), [ADR-004](../../adr/0004-split-order-in-phase-4.md) |
| Baseline qua gateway | Đo: checkout p50 13,3 ms, p95 25,0 ms, p99 51,1 ms (giai đoạn 3: 66,7 / 120,8 / 174,3 ms); ≈ 85 checkout/giây, không so được với ≈ 204 của giai đoạn 3 vì vòng đo giờ chờ giỏ được xoá. `PENDING` → `RESERVED`: p50 khoảng 220 ms, p95 351–365 ms lúc không tải; p50 271,5 ms, p95 344,5 ms trong baseline |

### Tiêu chí hoàn thành mốc 4b

| Tiêu chí (spec giai đoạn 4, mục 8) | Kết quả |
|---|---|
| `smoke.sh` dùng ví thật: ít tiền thì thất bại, nạp thêm rồi thử lại thì thành công | Đạt: `smoke.sh` trả tiền bằng ví thật và nạp tiền sau khi bị từ chối; chạy trên stack thật, in `SMOKE OK` |
| Test M1; `demo-payment-timeout.sh` đổi kết luận | Đạt: ví trả lời chậm, đơn vẫn `PAID`, ví bị trừ một lần: `wallet debited once, payment still waiting: tries=2` (M1 test: `WalletCallTests.walletAnswersAfterTimeout_sameMerchantTxnIdResent_chargedOnce`; hỗ trợ: `sameTxnConcurrently_debitsOnce`, `settle_twice_publishesOnce`) |
| `k1-payment-retry.sh` và `k4-payment-outage.sh` chạy được | Đạt: K1 `declined: balance 0.00, order 10.00`, quá hạn `RESERVED` sang `CANCELLED` trong 30 s, tồn kho về 5; K4 (a) `PAID` 17 s sau khi payment bật lại, (b) 3 lần thử, `PAID` 3 s sau khi ví về |
| K3 ghi "một phần" | Đạt: xem bảng K1–K6 |

### Tiêu chí hoàn thành mốc 4c

| Tiêu chí (spec giai đoạn 4, mục 8) | Kết quả |
|---|---|
| `smoke.sh` đi tới `DELIVERED` (CI đặt độ trễ giao hàng ngắn) và kiểm tra Mailpit: email đã thanh toán gửi người mua, email đơn mới gửi người bán | Đạt trên stack thật khi làm 4c (`SMOKE OK`, đủ email, độ trễ 2 s) và trong CI (`compose-smoke` xanh trên PR của 4c, 2026-12-12) |
| `k6-duplicate-replay.sh` thêm shipping và notification: đọc lại từ đầu không tạo vận đơn mới, không gửi thêm email | Đạt trên stack thật (`K6 OK`, snapshot gồm vận đơn và số email, y hệt) |
| ADR-005 | Đạt: [ADR-005](../../adr/0005-orchestration-and-choreography.md) |
| README có sơ đồ Saga, bảng kịch bản lỗi và cách chạy, cổng mới, ghi chú `down -v` | Đạt |
| Journal giai đoạn 4 hoàn chỉnh; mục 9 ghi giai đoạn 4 hoàn thành | Đạt: [journal](../../journal/phase-4-event-driven-saga.md). Giao diện web và email chưa được xem bằng mắt trên trình duyệt |

### Tiêu chí hoàn thành mốc 5a

| Tiêu chí (spec giai đoạn 5, mục 8) | Kết quả |
|---|---|
| 1. `smoke.sh` xanh, giỏ đi qua cart-service | Script đã sửa ở task 6 (giỏ đi qua gateway tới cart-service, kiểm tra một checkout gửi lại). Đạt: xanh trên stack thật ở task 6 và trong CI (`compose-smoke`) trên PR của 5a (2026-12-12) |
| 2. `checkoutTwiceAtOnce_createsOrdersOnce` bật lại và xanh; test cho cùng `Idempotency-Key`, cùng phiên bản giỏ (hai tab), dòng thêm lại sau checkout không bị xoá | Đạt: `checkoutTwiceAtOnce_createsOrdersOnce`, `checkout_sameKeyAfterCartCleared_replaysWithoutReadingTheCart`, `checkout_differentKeysSameCartAtOnce_createsOrdersOnce`, `checkout_sameCartVersionAgain_replaysTheSameOrders` (order-service), `orderPlaced_lineChangedAfterCheckout_isKept` (cart-service) |
| 3. `k3-duplicate-checkout.sh` chạy được, số liệu vào journal | Đạt: `K3 OK`, 300 vòng, 300 `checkoutId`, 1.192 lần trả lại kết quả cũ, 8 `422` giỏ rỗng; database 300 đơn, 300 dòng `checkouts`. Phải nâng bulkhead của Order tới cart-service và monolith từ 20 lên 100 mới đạt ([journal](../../journal/phase-5-concurrency-and-load.md)) |
| 4. `checkout-baseline` chạy lại, so với giai đoạn 4 (p95 25 ms) | Đo: p50 48,1 ms, p95 105,0 ms, p99 136,8 ms (lần chạy sạch); chậm hơn giai đoạn 4 (13,3 / 25,0 / 51,1 ms), chưa tách nguyên nhân, khác máy đo. Một lần chạy khác ngay sau K3 vi phạm threshold (xem journal) |
| 5. `k6-duplicate-replay.sh` có group `cart-service` thay cho monolith | Script đã sửa ở task 6. Task 7 không chạy lại; kết quả trên stack thật **chờ kiểm tra** |
| ADR-007 | Đạt: [ADR-007](../../adr/0007-what-counts-as-a-duplicate-checkout.md) |
| CI xanh sau khi đẩy nhánh | Đạt: `test`, `plan-runner`, `compose-smoke` xanh trên PR của 5a (2026-12-12) |

### Tiêu chí hoàn thành mốc 5c

| Tiêu chí (spec giai đoạn 5, mục 8) | Kết quả |
|---|---|
| 1. Compose không còn monolith; `smoke.sh`, `demo-outage-recovery.sh`, `k6-duplicate-replay.sh` xanh | Đạt trên stack thật dựng từ volume trống (2026-12-18). CI xanh trên `main` tại `4c8603a` (chạy tay ngày 2026-12-19) |
| 2. README có sơ đồ kiến trúc mới, cổng mới, ghi chú `down -v`, cách chạy K2, K3 | Đạt |
| 3. Journal giai đoạn 5 hoàn chỉnh; bảng K1–K6 ghi K2, K3 **Đạt** | Đạt: [journal](../../journal/phase-5-concurrency-and-load.md) |

### Tiêu chí hoàn thành giai đoạn 6

Mọi kết quả dưới đây đo trên runner GitHub Actions (`nproc` 4, RAM 15 GiB, swap 2 GiB), ngày 2026-12-19; chưa đo trên máy local ([journal](../../journal/phase-6-observability-and-resilience.md)).

| Tiêu chí (spec giai đoạn 6, mục 5) | Kết quả |
|---|---|
| **6a.** 1. `trace-order.sh`: một đơn tới `DELIVERED` là một trace qua đủ tám service | Đạt trên runner: `TRACE OK`, 49–56 span qua đủ tám service, chờ outbox lâu nhất 197–585 ms giữa các lần chạy |
| **6a.** 2. `smoke.sh` xanh khi telemetry tắt, bật, và bật mà collector không chạy | Đạt trên runner: `SMOKE OK` cả ba trường hợp; collector tắt thì log không còn stack trace của exporter (sau khi hạ mức log) |
| **6b.** 3. `check-dashboards.sh`: mọi truy vấn của hai dashboard có dữ liệu | Đạt trên runner: `DASHBOARDS OK: 31 queries`, khi có traffic trong phút trước đó (không có traffic thì trượt ở "Checkout mỗi giây", đúng thiết kế) |
| **6b.** 4. Catalog treo thì `/api/products` trả `503` nhanh sau khi breaker mở; breaker của Cart đóng khi Cart trả `503` | Đạt: test `GatewayRoutingTests`; trên runner `docker compose pause catalog`: 19 lời gọi `503` sau 2 s, từ lời gọi thứ 20 `503` trong khoảng 4 ms, `/api/cart` vẫn `200`, hồi lại 9,3 s sau `unpause` |
| **6c.** 5. Chi phí telemetry trong journal | Đo trên runner (máy bão hoà CPU, ba lần mỗi bên): checkout p95 +8%, p50 +56%, throughput −24%; độ phân tán lớn, **cần đo lại trên máy local** |
| **6c.** 6. K1–K6 chạy lại khi telemetry bật; ảnh K4, K5, một trace trong README | Một phần: K1 (sau khi làm mới volume), K4, K6 `OK`; K5 chạy xong (không có điều kiện đạt/trượt); **K2 trượt** (ngưỡng độ trễ và 4/14 lần trả tiền nhận `503` khi breaker của order mở; độ đúng giữ được); **K3 trượt** lần đầu (request treo 10 s, không có đơn trùng), chạy lại một mình thì `K3 OK`. Ba ảnh có trong README |
| **6c.** 7. D1–D4 có kết luận và bằng chứng | Đạt về hình thức, trên runner: D1 lỗi lời gọi lấy token tái hiện bằng test và đã sửa, triệu chứng gốc không xuất hiện; D2 chưa kết luận; D3 không được ủng hộ (outbox chưa bao giờ quá 49 dòng); D4 đúng (5 lần, 42,2–43,2 s, chờ session timeout). Thêm: JVM dừng 9–16 s trong Full GC khi container sát `mem_limit` và đã dùng swap |
| **6c.** 8. ADR-008, README, hướng dẫn, mục 9 cập nhật | Đạt: [ADR-008](../../adr/0008-traces-across-database-waits.md), README mục "Quan sát hệ thống", `architecture.md`, `development.md`, `troubleshooting.md` |

### Tiêu chí hoàn thành mốc 7a

Đo trên runner GitHub Actions (`nproc` 4, RAM 15 GiB, swap 2 GiB), ngày 2026-12-21, stack dựng lại từ volume trống; chưa đo trên máy local ([journal](../../journal/phase-7-cqrs-read-model.md)).

| Tiêu chí (spec giai đoạn 7, mục 11) | Kết quả |
|---|---|
| 1. `docker compose stop order` rồi xem danh sách và chi tiết đơn vẫn `200`; order-service không còn endpoint `GET` nào cho đơn | Đạt trên runner: Order dừng, danh sách của người mua `200` (3 đơn), chi tiết `200` (`PAID`), danh sách đơn của shop `200` (4 đơn; người bán khác 0); lệnh `POST` huỷ `503`. Order-service không còn `@GetMapping`; `GET` thẳng vào cổng 8084 trả `403` |
| 2. `rebuild-order-query.sh` in `REBUILD OK` | Đạt trên runner: `REBUILD OK: 706 messages in 12s (58/s), 328 orders compared, 0 changed meanwhile` (tốc độ gồm cả thời gian JVM khởi động, không phải throughput) |
| 3. `smoke.sh` và `k6-duplicate-replay.sh` xanh; K1–K4 vẫn đạt như trước giai đoạn này | Đạt trên runner: `SMOKE OK`, `K6 OK` (snapshot gồm ba bảng read model), `K1 OK`, `K3 OK`, `K4 OK`. K2 (`redis`): đúng 10 `PAID`, không bán vượt, mọi kiểm tra đạt (kể cả `pay accepted` 10/10), chỉ trượt hai ngưỡng độ trễ như từ giai đoạn 5 (người thua p95 5,26 s, người thắng p95 843 ms) |
| 4. "Mua ngay" trên web không bao giờ dừng ở trang 404 khi hệ thống khoẻ | **Chưa kiểm tra**: cần người xem trên trình duyệt. Test web phủ phía server (trang chờ khi có `placed`, dừng sau 10 lần) |
| Checkout baseline trước và sau (spec mục 9) | Đo trên runner, cùng job, ba lần mỗi bên, trung vị: p95 33,3 ms trước, 36,4 ms sau (+9%, trong khoảng dao động giữa các lần cùng bên: 31,8–37,5 và 33,7–36,9 ms); 95,1 và 94,6 checkout/s; 0 lỗi. Không chậm đi rõ rệt; cần đo lại trên máy local |

### Tiêu chí hoàn thành mốc 7b

Đo trên runner GitHub Actions (4 CPU, 15 GB), chạy lần lượt, ngày 2026-12-21; chưa đo trên máy local ([journal](../../journal/phase-7-cqrs-read-model.md)).

| Tiêu chí (spec giai đoạn 7, mục 11) | Kết quả |
|---|---|
| 5. Tổng quan và tìm kiếm chạy qua gateway và web, có trong `smoke.sh` | Đạt trên runner: `SMOKE OK` kiểm tra dòng thời gian, tìm kiếm không dấu và tổng quan. Giao diện web chưa có người xem trên trình duyệt |
| 6. Các phép đo ở mục 9 có trong journal giai đoạn 7 | Có đủ năm phép đo. Đạt: độ trễ đọc (p95 226 và 230 ms, mục tiêu 1 s), tìm kiếm (p95 tối đa 161,3 và 181,3 ms, mục tiêu 200 ms), tổng quan 30 ngày (189,8 và 221,2 ms, mục tiêu 500 ms). **Trượt:** tổng quan 366 ngày (1057,7 và 1079,0 ms, mục tiêu 500 ms); checkout baseline (p95 trung vị 53,3 ms trước, 62,1 ms sau, khoảng +16%, chưa rõ nguyên nhân, không xen kẽ). Dựng lại: 84.962 message, 102,3 s với 1 consumer, 63,8 s với 3 (1,60 lần), mặc định thành 3 |
| 7. ADR-009; README, hướng dẫn kiến trúc, mục 9 cập nhật | Đạt: [ADR-009](../../adr/0009-postgresql-for-the-order-read-model.md) (chỉ PostgreSQL, không giữ index nào, điều kiện chọn lại OpenSearch), README, `architecture.md`, `development.md`, `troubleshooting.md`, mục này |

### Kịch bản lỗi K1–K6

| # | Trạng thái | Hiện có | Còn thiếu | Giai đoạn đích |
|---|---|---|---|---|
| K1 | **Đạt** | Thanh toán thất bại (ví từ chối vì thiếu tiền) thì đơn quay về `RESERVED`, người mua nạp tiền rồi thử lại thành công; quá hạn thì Order huỷ đơn và `ReleaseStock` đi qua outbox (`k1-payment-retry.sh`; test `PaymentSagaTests`, `PaymentDeadlineTests`) | | 4 |
| K2 | **Đạt** | Flash sale 1.000 người mua, 10 suất (`k2-flash-sale.sh`, k6): đúng 10 đơn `PAID`, không bán vượt, kho khớp, mỗi người tối đa một đơn, không ai nhận `429`, ở cả bốn chiến lược giành suất (5 trong 6 lần chạy có đúng 10 `PAID`; lần virtual threads đầu chỉ có 5, nghi suất bị rơi; không lần nào bán vượt). Bảng so sánh năm dòng ở [ADR-006](../../adr/0006-redis-as-the-flash-sale-gate.md) và [journal](../../journal/phase-5-concurrency-and-load.md). Test `inventory-service` từng chiến lược; K2 của giai đoạn 4 (10 người, 3 đơn vị) vẫn là test. Chạy lại với `redis` ở 5c trên máy 16 nhân: 10 `PAID`, 2 đơn quá hạn, 0 `5xx` | Mục tiêu độ trễ của `redis` chưa đạt: trên máy 16 nhân người thua p95 1,4 s (mục tiêu 50 ms), người thắng p95 278 ms (mục tiêu 100 ms); chưa biết chiến lược nào nhanh hơn | 5 |
| K3 | **Đạt** | Thanh toán hai lần chỉ tạo một lần thử, ví trừ nhiều nhất một lần mỗi lần thử (`payTwice_startsOneAttempt`, `payTwiceConcurrently_startsOneAttempt_bothGet202`, `sameTxnConcurrently_debitsOnce`). Checkout trùng không tạo đơn trùng: gửi lại cùng `Idempotency-Key` (kể cả sau khi giỏ đã xoá), checkout lại cùng phiên bản giỏ, hai request đồng thời (`checkoutTwiceAtOnce_createsOrdersOnce`, `checkout_differentKeysSameCartAtOnce_createsOrdersOnce`, `checkout_sameKeyAfterCartCleared_replaysWithoutReadingTheCart`); trên stack thật `scripts/k3-duplicate-checkout.sh`: `K3 OK`, 300 vòng, mỗi vòng đúng một bộ đơn (chạy lại ở 5c: 1.195 lần trả lại kết quả cũ, p95 360,5 ms trên máy 16 nhân) | Giới hạn đã biết: sửa giỏ trong khoảng trễ của outbox rồi checkout lại thì dòng cũ bị đặt lần nữa; request thua cuộc đua phiên bản giỏ với khoá mới thì không ghi khoá đó ([ADR-007](../../adr/0007-what-counts-as-a-duplicate-checkout.md)) | 5a |
| K4 | **Đạt** | Kafka chết thì checkout vẫn nhận đơn; Kafka hoặc Order chết thì đơn chờ rồi đi tiếp (`demo-outage-recovery.sh`); dừng payment hoặc cắt ví giữa lúc thanh toán thì đơn `PAID` khi chúng sống lại, số dư giảm một lần (`k4-payment-outage.sh`: 17 s và 3 s sau khi ví về) | | 4 |
| K5 | **Đạt** | Toxiproxy làm chậm inventory 5 s; thang đo 4 mức (+2 mức thêm) bằng `scripts/k5-slow-inventory.sh`; breaker và bulkhead giữ trang xem sản phẩm ở p95 7 ms. 4a chạy lại mức 3: checkout không còn gọi inventory, p95 11 ms trong pha chậm (giai đoạn 3: 2.117 ms). Giai đoạn 6: dashboard "Service" cho thấy breaker `gateway / inventory` mở và lời gọi bị từ chối, dashboard trễ so với sự kiện, và chưa cho thấy lúc sự cố kết thúc (ảnh trong README, đo trên runner) | Dashboard không cho thấy inventory chậm (độ trễ nằm ở Toxiproxy, gateway không có số liệu độ trễ theo route) | 3 (6 cho dashboard) |
| K6 | **Đạt** | Outbox, consumer idempotent theo `message-id` cộng kiểm tra trạng thái, dead-letter topic; test nhận trùng cho từng consumer và test kết quả cũ bị bỏ qua; `k6-duplicate-replay.sh` đọc lại mọi topic từ đầu, trạng thái y hệt; 4c thêm shipping và notification vào script: không vận đơn mới, không email thêm; `ShipmentDelivered` đến trước `ShipmentDispatched` vẫn cho `DELIVERED` kèm `trackingCode` | | 4 |

### Còn nợ so với thiết kế

- **Nợ của giai đoạn 7** (chi tiết ở [journal](../../journal/phase-7-cqrs-read-model.md)):
  - Tiêu chí 4 của 7a ("Mua ngay" không dừng ở 404) và giao diện 7b (dòng thời gian tự dài thêm, tổng quan ở màn hình hẹp, `<progress>`, bố cục form lọc, tìm không dấu rồi sang trang 2) chưa ai xem trên trình duyệt.
  - Mọi số đo của 7a và 7b chỉ có trên runner 4 CPU; cần đo lại trên máy local. Vì vậy các nợ số đo của giai đoạn 6 và 7a **chưa được trả**.
  - Tổng quan 366 ngày trượt (p95 hơn 1 s so với mục tiêu 500 ms ở shop 100.000 đơn); chưa phân tích nguyên nhân; cách sửa có thể (chưa thử): bảng cộng dồn theo ngày.
  - Checkout baseline sau giai đoạn 7 chậm hơn trước khoảng 16% (p95 62,1 so với 53,3 ms); chưa chẩn đoán, và còn một đợt lỗi 2,26% ở một lần chạy "sau".
  - Tìm kiếm chỉ đo tới 100.000 đơn một shop; ngưỡng chọn lại OpenSearch ở ADR-009 (ngoại suy cỡ 110.000 đến 125.000 đơn một shop) chưa đo.
  - Sau khi người mua huỷ, dòng `Đã huỷ` của dòng thời gian chỉ hiện khi tải lại trang; đơn huỷ sau `paid_at` vẫn tính vào doanh thu.

- **Sơ đồ C4 (context, container)** theo mục 6.7 chưa có; README có sơ đồ container và sơ đồ Saga dạng mermaid.
- **Nợ mới của giai đoạn 6** (chi tiết ở [journal](../../journal/phase-6-observability-and-resilience.md)):
  - Mọi số đo của giai đoạn 6 chỉ có trên runner 4 lõi; K2 trượt (độ trễ và `pay accepted`), K3 trượt một lần, `carts_emptied_within_5s` của baseline trượt 3/7 lần. Cần đo lại trên máy local.
  - JVM của order, gateway, inventory dừng 9–16 s trong Full GC khi container sát `mem_limit` và đã dùng swap (trên runner); tắt swap thì order và inventory bị OOM kill dưới K2. Đề xuất (chưa làm): đổi `mem_limit`, `MaxRAMPercentage` hay `memswap_limit` sau khi đo trên máy local.
  - Order bị `kill` thì đơn đứng khoảng 30 s chờ session timeout của consumer cũ (D4); đề xuất static membership, chưa làm.
  - `PaymentDeadlineJob` huỷ khoảng 16 đơn/s (trên runner): sau một lần đo tải, đơn mới phải chờ sau hàng chục nghìn đơn quá hạn.
  - Độ trễ K2 chưa có nguyên nhân (D2).
  - Dashboard: độ phân giải một phút, trạng thái hiện trễ tới một bước; không có độ trễ theo route ở gateway; chưa có panel Full GC riêng.
  - Log của exporter OTLP bị hạ mức: exporter hỏng chỉ thấy qua việc Grafana thiếu dữ liệu.
  - `TELEMETRY_ENABLED=false` vẫn tạo span (chỉ tắt export); chi phí tạo span chưa đo riêng.
  - Trace dài bằng cả hành trình của đơn, và đổi khi K6 đọc lại message (ADR-008).
  - Dashboard, trace trong Grafana và giao diện web chưa được người xem trên trình duyệt.
- **Đã trả ở giai đoạn 6:**
  - Route Catalog và route Cart ở gateway có circuit breaker và timeout riêng; không phản hồi thì `503`.
  - Dashboard theo thời gian thực cho K4, K5 (K5 chỉ thấy breaker, không thấy độ trễ).
  - Lời gọi lấy token client-credentials có timeout (D1, tái hiện bằng test).
  - p99 `PENDING` → `RESERVED` dao động (nợ của 4a): trên runner, hàng đợi outbox không phải nguyên nhân (D3); lần vọt lên 10 s là Full GC. Chưa kết luận cho máy local.
- **Nợ mới của mốc 4a** (chi tiết ở [journal giai đoạn 4](../../journal/phase-4-event-driven-saga.md)):
  - ~~Đơn trùng khi checkout lại trong khoảng trễ của outbox (dạng K3)~~ và ~~dòng thêm lại trước khi `OrderPlaced` tới bị xoá~~: đã trả ở mốc 5a (xem dưới).
  - `processed_messages` không được dọn.
  - Message trong dead-letter topic phải xử lý tay; chưa có công cụ gửi lại.
  - TTL 24 giờ của Inventory có thể trả hàng trước một `CommitStock` rất muộn; phải đối soát tay.
  - `/actuator/circuitbreakers` của order-service mở không cần token (demo cục bộ); Kafka dùng PLAINTEXT; secret dev trong repo.
  - Chưa giải thích được: 1 lỗi checkout trong K5 (1/618 ở 50 request/giây) và p99 của `PENDING` → `RESERVED` dao động giữa hai lần chạy (526 ms và 1.930 ms).
  - Giao diện web của 4a chưa được kiểm tra bằng tay trên trình duyệt.
- **Nợ mới của mốc 4b** (chi tiết ở [journal giai đoạn 4](../../journal/phase-4-event-driven-saga.md)):
  - Ví chết lâu hơn TTL 24 giờ của Inventory thì phải đối soát tay.
  - `NEEDS_REVIEW` phải xử lý tay; chưa có công cụ.
  - API key của ví là giá trị tĩnh trong repo (chỉ dùng cục bộ).
- **Nợ mới của mốc 4c** (chi tiết ở [journal giai đoạn 4](../../journal/phase-4-event-driven-saga.md)):
  - Email có thể gửi trùng khi Notification chết giữa lúc gửi và lúc commit (ADR-005).
  - Email người nhận được nhớ mãi trong cache; đổi email trên Keycloak cần khởi động lại Notification.
  - Email đầu tiên cho một người nhận chưa có trong cache đến muộn khi Keycloak chết.
  - Vận đơn giả lập không bao giờ thất bại, không có trả hàng.
  - Giao diện web và email của 4c chưa được xem bằng mắt trên trình duyệt.
- **Nợ mới của mốc 5a** (chi tiết ở [journal giai đoạn 5](../../journal/phase-5-concurrency-and-load.md)):
  - Sửa giỏ trong khoảng trễ của outbox rồi checkout lại thì dòng cũ bị đặt lần nữa (ADR-007).
  - Request thua cuộc đua phiên bản giỏ với một `Idempotency-Key` mới không ghi khoá đó; gửi lại sau khi giỏ đã xoá nhận `422` (ADR-007).
  - Đã sửa sau đánh giá cuối: lỗi đọc phản hồi từ cart-service (`RestClientException`, ví dụ `Request cancelled`) trước đây trả `500`, nay `Carts` và `Monolith` đổi thành `503`.
  - Checkout chậm hơn giai đoạn 4 (p95 105,0 ms so với 25,0 ms), chưa tách nguyên nhân; bulkhead 100 cho cart và monolith chỉ dựa vào K3.
  - Giao diện web của 5a chưa được xem bằng mắt trên trình duyệt.
- **Nợ mới của mốc 5b** (chi tiết ở [journal giai đoạn 5](../../journal/phase-5-concurrency-and-load.md) và [ADR-006](../../adr/0006-redis-as-the-flash-sale-gate.md)):
  - Mục tiêu độ trễ của `redis` (người thua p95 < 50 ms, người thắng p95 < 100 ms) chưa đạt trên runner 2 vCPU (và cả trên máy 16 nhân ở lần chạy 5c); bảng so sánh năm dòng chưa cho biết chiến lược nào nhanh hơn (mỗi dòng một lần chạy, runner nhiễu). Cần chạy lại trên máy nhiều nhân.
  - Breaker `inventory` của Order mở trong cơn dồn 1.000 người trên máy ít nhân (cửa sổ 20 lời gọi, ngưỡng chậm 2 s); bulkhead 200 và các ngưỡng này chỉ có K2 làm căn cứ.
  - Suất bị rơi, bộ đếm nhận dư một suất, người thắng bị huỷ oan khi đợt kết thúc lúc lần giành còn `CLAIMED`; mất Redis thì giành suất `503`.
  - Rate limit đọc `sub` không kiểm tra chữ ký; Redis chết thì rate limit cho qua.
  - Giao diện web của 5b chưa được xem bằng mắt trên trình duyệt.
- **Đã trả ở mốc 5b:** **K2 của giai đoạn 4** (1.000 đơn rồi huỷ 990): người thua bị từ chối ở cổng Redis, không tạo đơn.
- **Đã trả ở mốc 5a:**
  - **Đơn trùng khi checkout lại** (K3): bảng `checkouts` với `UNIQUE(buyer_id, cart_version)` và `UNIQUE(buyer_id, idempotency_key)`; `k3-duplicate-checkout.sh`.
  - **Dòng mới thêm lại bị xoá khi `OrderPlaced` tới**: cart-service chỉ xoá dòng không đổi kể từ lúc checkout (`changedAtVersion ≤ cartVersion`).
- **Đã trả ở mốc 4b:** **M1** (gửi lại cùng `merchantTxnId`, ví chỉ trừ một lần); ví giả trong process (thay bằng `wallet-provider`); `PaymentAttempt.record()` đọc rồi mới ghi (ghi có điều kiện).
- **Đã trả ở mốc 4a:**
  - **Mất nhất quán M2–M4**: lệnh `CommitStock`, `ReleaseStock`, `ReserveStock` và kết quả đi qua outbox cùng transaction với lúc đổi trạng thái, bên nhận thử lại tới khi xong; Kafka hay Order chết thì đơn chờ rồi đi tiếp.
  - **Reservation TTL**: thay bằng hạn chót thanh toán do Order giữ (mặc định 15 phút), cộng TTL lưới an toàn 24 giờ ở Inventory.
  - Xác nhận đơn trả 403 hoặc 404: Order kiểm tra quyền bằng `sellerId` đã chụp và trả 404 cho cả hai trường hợp.
  - Lỗi bất ngờ ở một shop giữa chừng trả 500: checkout tạo mọi đơn trong một transaction, không còn thanh toán trong lúc checkout.
  - Gateway chờ checkout tới 30 s: checkout không còn chờ Inventory hay Payment; route Order và route monolith có timeout 10 s, route Order có circuit breaker.
  - Khe hở "reserve và release của cùng đơn chạy đồng thời" ở Inventory: mọi lệnh của một đơn nằm trên một partition và được xử lý tuần tự.
- Đã trả ở giai đoạn 3: **Compose profiles** (profile `chaos` cho Toxiproxy); lỗi tạo tồn kho từ `ProductCreated` chỉ được thử lại khi khởi động lại và bản ghi `event_publication` không được dọn (không còn listener: inventory tạo dòng tồn kho khi người bán đặt lần đầu).
- Các lỗi nhỏ còn lại của giai đoạn 2:
  - Xoá sản phẩm không xoá dòng tồn kho.
  - Dữ liệu từ giai đoạn 1 không có chủ shop thật và không có tồn kho.
  - Đổi số lượng trong giỏ khi đang checkout thì thay đổi bị mất.
  - Tạo shop báo mọi lỗi ràng buộc dữ liệu là "slug đã được dùng".

## 10. Mở rộng sau giai đoạn 8

Các việc có thể làm thêm sau khi xong lộ trình 8 giai đoạn. Chúng không thuộc phạm vi chính, và mỗi việc làm riêng được.

- **Outbox bằng CDC (Debezium)** *(người làm dự án chọn đưa vào, 2026-12-09)*. Thay job gửi của một service (đề xuất: Order) bằng Kafka Connect, Debezium và Outbox Event Router, chạy trong profile Compose `cdc`. Hai cách chạy song song được nhờ bảng outbox đã dùng tên cột của Debezium. Đo và so với job tự viết: độ trễ từ lúc commit đến lúc consumer nhận, tải lên PostgreSQL, RAM. Kết quả ghi vào journal, và ADR về outbox cập nhật trạng thái.
- **Người bán từ chối đơn, kèm hoàn tiền** (chuyển từ 6.3.1). Cần thêm thao tác hoàn tiền ở wallet-provider và một nhánh bù trừ trong Saga.

Không đưa vào danh sách này: thanh toán khi nhận hàng (COD) và ví người bán (xem phi mục tiêu ở mục 3).
