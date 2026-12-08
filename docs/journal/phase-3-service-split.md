# Giai đoạn 3 — Tách Inventory, Payment và giao tiếp đồng bộ

## Đã xây

Inventory và Payment thành hai service riêng (cổng 8082, 8083), mỗi service một database và user trong cùng container PostgreSQL. Gateway (Spring Cloud Gateway Server Web MVC, cổng 8080) là cửa vào duy nhất; monolith còn Catalog, Cart, Order ở cổng 8090. Order gọi hai service qua REST với token service (client credentials), bọc bằng Resilience4j. Chế độ chaos (Toxiproxy) và thang đo K5 chạy bằng script. Lý do các quyết định: [ADR-002](../adr/0002-service-boundaries-and-sync-calls.md); thiết kế chi tiết: [giai đoạn 3](../superpowers/specs/2026-12-08-giai-doan-3-tach-service-design.md).

Luồng checkout mỗi đơn (mỗi lần đổi trạng thái là một transaction ngắn, không giữ transaction trong lúc gọi mạng):

```
lưu PENDING → reserve → RESERVED → charge → commit → PAID
              ├ thiếu hàng         → CANCELLED(OUT_OF_STOCK)
              ├ 409 tranh chấp     → CANCELLED(CONTENTION)
              └ lỗi/timeout/breaker → release → CANCELLED(INVENTORY_UNAVAILABLE)
                                 charge từ chối      → release → CANCELLED(PAYMENT_DECLINED)
                                 charge lỗi/timeout  → release → CANCELLED(PAYMENT_UNAVAILABLE)
```

## Vấn đề gặp phải và cách giải

**Java và PostgreSQL sắp UUID khác nhau → deadlock.** Giai đoạn 2 đã chống deadlock bằng cách cập nhật dòng tồn kho theo thứ tự `product_id`. Sau khi tách, `reserve` sắp bằng `UUID.compareTo` (so hai số `long` **có dấu**), còn `commit`/`release` khoá dòng theo `ORDER BY product_id` của PostgreSQL (so từng byte **không dấu**). Với hai UUID khác nhau ở bit đầu, hai thứ tự ngược nhau. Lỗi không lộ trong test thường; nó lộ ở lần chạy K5 đầu tiên, khi giỏ của người mua tích nhiều sản phẩm (đơn bị huỷ thì hàng ở lại giỏ): 1.848 lần `deadlock detected` trong 15 phút, inventory-service hết connection và trả lời chậm hơn 30 s **ngay cả khi đã gỡ độ trễ**. Test `concurrentReserveAndRelease_ofProductsTheDatabaseSortsDifferently_neverDeadlock` dùng hai UUID cố ý sắp khác nhau và tái hiện được lỗi; cách giải là sắp trong Java ở cả ba chỗ. Số liệu K5 đo trước khi sửa bị bỏ.

**Tranh chấp chuyển sang inventory-service.** Vòng thử lại khi thua optimistic lock nằm trong service (tối đa 4 lần, mỗi lần một transaction); hết lượt thì trả `409` và Order huỷ đơn với lý do `CONTENTION`. `commit`/`release` khoá dòng (`SELECT ... FOR NO KEY UPDATE`) thay vì thử lại, vì chúng không được phép thất bại vì tranh chấp: đơn đã được trả tiền hoặc đã bị huỷ.

**Spring Cloud BOM hạ phiên bản Resilience4j.** BOM của Spring Cloud 2025.1.5 kéo Resilience4j về 2.3.0, bản chưa hỗ trợ Boot 4. Import `resilience4j-bom` 2.4.0 trước BOM của Spring Cloud; gateway loại `resilience4j-spring-boot3` do Spring Cloud CircuitBreaker kéo vào.

**Path mập mờ lọt qua gateway.** `/api/../internal/products/...` được chuẩn hoá thành `/internal/...` ở backend sau khi gateway đã khớp route `/api/**`. Gateway từ chối (400) mọi path thô có `..`, `.`, `%2e`, `%2f`, `%5c`, `\` hoặc `;` trước khi định tuyến.

**Swagger UI qua gateway gọi vào địa chỉ nội bộ.** Tài liệu OpenAPI do từng service sinh ghi `servers` là `http://monolith:8090`. Mỗi service khai báo server tương đối `/`, nên "Try it out" đi qua gateway.

**Dữ liệu cũ.** `orders.cancel_reason` rộng 20 ký tự, không đủ cho `INVENTORY_UNAVAILABLE`; migration V10 nới ra 32 và xoá ba bảng đã chuyển đi.

## Thang đo K5: Inventory chậm 5 s

**Kịch bản** ([k5-slow-inventory.js](../../scripts/k6/k5-slow-inventory.js), chạy bằng [k5-slow-inventory.sh](../../scripts/k5-slow-inventory.sh)): tải đến đều 80 request/giây (`constant-arrival-rate`, 200–2.000 VU), gồm 70% `GET /api/products` (xem sản phẩm, chỉ chạm monolith), 20% "thêm 1 sản phẩm vào giỏ rồi checkout" (20 người mua), 10% `GET /api/inventory/{id}` (xem tồn kho, gateway → inventory). Ba pha 60 s: bình thường → Toxiproxy thêm 5.000 ms mỗi chiều vào **mọi** đường tới inventory (monolith và gateway) → gỡ. Một request phụ mỗi giây gọi thẳng monolith (bỏ qua gateway) để biết app nào hết thread; trạng thái các breaker được lấy mẫu mỗi 5 s. Timeout của k6 là 30 s.

**Chọn tải.** Tiêu chí: ở mức 1, p95 xem sản phẩm pha 2 ≥ 10 lần pha 1. 50 request/giây không đạt (p95 không đổi, 7 ms); 80 request/giây đạt (14 ms → 8.550 ms). Giữ nguyên 80 cho mọi mức. Ở mức 1, k6 bỏ 648 lượt vì hết VU, nên tải thật trong pha 2 thấp hơn 80 một chút.

**Máy và phiên bản:** như [giai đoạn 2](phase-2-modular-monolith.md#baseline-k6); gateway giới hạn 320 MB, monolith 512 MB, inventory và payment 384 MB. Toxiproxy 2.12.0. Kết quả gốc: [scripts/k6/results/](../../scripts/k6/results/).

| Mức | Cấu hình (monolith và gateway) | Xem sản phẩm p95 pha 1 → 2 → 3 | Checkout pha 2: trung vị / p95 / lỗi HTTP | Xem tồn kho pha 2: trung vị / p95 / lỗi | Checkout `PAID` pha 3 |
|---|---|---|---|---|---|
| 1 | thread thường, không timeout, tắt Resilience4j | 14 → **8.550** → 7 ms | 10.284 / 13.102 ms / 67,5% | 10.712 / 16.495 ms / 0% | 98% |
| 2 | thread thường, timeout 2 s, tắt | 11 → 6 → 6 ms | 4.018 / 4.142 ms / 0% | 2.003 / 2.003 ms / 97% | 99% |
| 3 | thread thường, timeout 2 s, **bật** | 11 → 7 → 6 ms | **15** / 2.117 ms / 0% | **2** / 2.005 ms / 100% | 95% |
| 4 | **virtual**, timeout 2 s, bật | 12 → 6 → 6 ms | 18 / 2.117 ms / 0% | 2 / 2.005 ms / 100% | 94% |
| thêm | virtual, timeout 2 s, tắt | 11 → 6 → 6 ms | 4.021 / 4.031 ms / 0% | 2.003 / 2.004 ms / 97% | 99% |
| thêm | virtual, không timeout, tắt | 11 → 6 → 6 ms | 10.002 / 10.003 ms / 86% | 10.005 / 10.007 ms / 0% | 99% |

Trong pha 2, mọi checkout không lỗi HTTP đều trả `200` với đơn `CANCELLED(INVENTORY_UNAVAILABLE)`, trừ mức 1 và mức "virtual, không timeout": ở đó 57% và 49% đơn vẫn được `PAID` sau khoảng 10 s, nhưng phần lớn người mua đã nhận `504` từ gateway trước đó.

**Mức 1 — lỗi dây chuyền.** Mỗi checkout giữ một thread của monolith ít nhất 10 s (reserve đi và về qua hai lần trễ 5 s), rồi thêm 10 s cho commit. Với 16 checkout/giây, monolith cần hơn 200 thread, đúng bằng trần của Tomcat. Request gọi thẳng monolith (bỏ qua gateway) cũng chậm theo: trung vị 1,6 s, p95 5,9 s, nên **monolith hết thread trước**. Gateway chồng thêm lên đó: thread của nó bị giữ bởi checkout (tới 10 s, timeout của route monolith) và xem tồn kho (10 s); xem sản phẩm qua gateway có trung vị 3,1 s. Lỗi `504` của checkout đến từ timeout 10 s của gateway với monolith, một giới hạn không mức nào thay đổi. (Sau review cuối giai đoạn, timeout này được nâng lên 30 s, vì 10 s ngắn hơn đường checkout xấu nhất của chính monolith; các số liệu K5 ở đây đo với 10 s.) Sau khi gỡ độ trễ, hệ thống tự hồi phục trong vài giây.

**Mức 2 — chỉ thêm timeout.** Mỗi lời gọi tới inventory giữ thread tối đa 2 s; checkout tốn khoảng 4 s (reserve hết giờ, rồi release cũng hết giờ). Với tải này, số thread bị giữ không chạm trần 200, nên xem sản phẩm không bị ảnh hưởng. Mọi checkout trong pha 2 đều bị huỷ, và mỗi người mua vẫn chờ 4 s cho một câu trả lời đã biết trước. Ở tải lớn hơn, mức 2 cũng sẽ sập: timeout chỉ làm thread được trả lại sớm hơn, không giới hạn số thread bị giữ.

**Mức 3 — breaker và bulkhead.** Breaker của monolith và gateway mở khoảng 5 s sau khi bắt đầu chậm (sau 20 lời gọi lỗi), từ đó checkout và xem tồn kho được từ chối ngay: trung vị 15 ms và 2 ms. p95 vẫn khoảng 2,1 s vì gồm những lời gọi trước khi breaker mở và các lời gọi thử mỗi 10 s khi breaker nửa mở. Sau khi gỡ độ trễ, breaker đóng lại ở lần thử kế tiếp; 10% lượt xem tồn kho của pha 3 bị từ chối trong khoảng đó. Checkout `PAID` trở lại mà không khởi động lại gì.

**Mức 4 và virtual threads.** Mức 4 cho số liệu gần như y hệt mức 3: khi breaker đã từ chối nhanh thì không còn thread nào bị giữ lâu, trần 200 thread không còn quan trọng. Hai lần chạy thêm cho thấy virtual threads làm được gì khi **không** có Resilience4j:

- Virtual, không timeout: xem sản phẩm p95 vẫn 6 ms, so với 8.550 ms ở mức 1. Lỗi dây chuyền biến mất vì không còn pool thread để hết. Nhưng checkout và xem tồn kho vẫn treo 10 s, và số request đang chờ cứ tăng theo tải: chúng không làm hỏng request khác nữa mà chuyển thành bộ nhớ, connection và tải dồn lên inventory. Không còn trần 200 thread thì cũng không còn gì báo cho hệ thống biết là đang quá tải.
- Virtual, timeout 2 s: giống hệt mức 2, vì ở tải này mức 2 cũng chưa chạm trần thread.

Kết luận: virtual threads chặn được kiểu lỗi "một backend chậm làm treo cả trang không liên quan", nhưng không thay được timeout và breaker. Người mua vẫn chờ, backend chậm vẫn bị dồn thêm việc. Mặc định của giai đoạn 3 giữ thread thường (mức 3).

**Hàng kẹt sau K5 (đã sửa).** Sau các lần chạy K5, inventory còn 5.790 đơn vị ở `reserved` (120 dòng), thuộc các đơn `CANCELLED(INVENTORY_UNAVAILABLE)`. Request reserve bị trễ 5 s đến inventory **sau** request release của cùng đơn: release không thấy gì để trả, rồi reserve mới giữ hàng, dù release đã trả `204`. Review cuối giai đoạn xếp lỗi này nặng hơn M3 (release "thành công" mà không có tác dụng) và nó đã được sửa: release ghi nhớ đơn vào bảng `released_orders`, reserve đến sau thấy đơn đã được trả thì không giữ gì và trả `409` (test `reserve_arrivingAfterReleaseOfSameOrder_holdsNothing`). Vẫn còn một khe hẹp: reserve và release của cùng đơn chạy **đồng thời** trong hai transaction thì release không thấy hàng reserve chưa commit; khe này chờ reservation TTL ở giai đoạn 4.

## So với baseline giai đoạn 2

Cùng kịch bản ([checkout-baseline.js](../../scripts/k6/checkout-baseline.js)), cùng máy, volume mới (`docker compose down -v`), nay qua gateway. Đo ngày 2026-12-08.

| Chỉ số (`POST /api/checkout`) | Giai đoạn 2 | Giai đoạn 3 |
|---|---|---|
| p50 | 15,6 ms | 66,7 ms |
| p95 | 27,6 ms | 120,8 ms |
| p99 | 128,5 ms | 174,3 ms |
| Max | 697 ms | 1,59 s |
| Throughput khi đủ 20 người mua | ≈ 645 checkout/giây | ≈ 204 checkout/giây (24.425 trong 120 s) |
| Tổng số checkout | 107.736 | 33.038 |
| Đơn bị huỷ vì `CONTENTION` | 67 (0,06%) | 14 (0,04%) |
| Request HTTP lỗi | 0 / 215.558 | 0 / 66.158 |

Mỗi checkout giờ có thêm một chặng gateway, ba lời gọi HTTP tới hai service (reserve, charge, commit), mỗi lời gọi kèm kiểm tra JWT, và ba transaction ngắn ở monolith cộng một transaction cho mỗi lời gọi ở phía service, thay cho một transaction duy nhất. Trên cùng một máy, các tiến trình này còn tranh CPU của nhau. Chậm hơn khoảng 4 lần là cái giá của tách service khi chưa có lợi ích nào về scale (mỗi service một instance). Chưa phân tích chi tiết thời gian của từng chặng; việc đó cần tracing ở giai đoạn 6.

**Kiểm tra dữ liệu sau khi chạy:** số đơn vị đã chốt ở inventory (33.040) bằng đúng số đơn vị trên các đơn đã thanh toán ở monolith, không còn hàng ở `reserved`, không có lỗi hay deadlock trong log.

## Mất nhất quán (chưa vá, chờ giai đoạn 4)

| # | Tình huống | Kết quả | Tái hiện |
|---|---|---|---|
| M1 | Payment đã thu tiền nhưng trả lời sau timeout 2 s | Payment `SUCCEEDED`, đơn `CANCELLED(PAYMENT_UNAVAILABLE)`, hàng đã trả kho: **khách mất tiền, không có hàng** | Test `PaymentTimeoutTests.paymentSlowerThanTimeout_chargedButOrderCancelled`; script `bash scripts/demo-payment-timeout.sh` |
| M2 | Thu tiền xong, commit thất bại sau hết số lần retry | Đơn `PAID` nhưng hàng kẹt ở `reserved` mãi (chưa có TTL) | Mô tả; chỗ xảy ra có chú thích trong `OrderPlacer` |
| M3 | Release thất bại sau khi huỷ đơn | Hàng kẹt ở `reserved` | Mô tả; trường hợp release đến trước một reserve bị trễ đã được sửa (xem "Hàng kẹt sau K5") |
| M4 | Monolith chết giữa giữ hàng và thu tiền | Đơn kẹt `PENDING`/`RESERVED`, hàng kẹt | Mô tả: `docker compose kill monolith` giữa một checkout |

Kết quả của script M1 trên Compose:

```
Order 2b5a9302-...: CANCELLED / PAYMENT_UNAVAILABLE
               order_id               | amount |  status
 2b5a9302-f953-43d9-a7d6-034fad2cbb30 |   6.50 | SUCCEEDED
DEMO OK: order CANCELLED / PAYMENT_UNAVAILABLE, payment SUCCEEDED
```

Độ trễ chỉ đặt trên chiều trả lời của proxy payment: request đến payment ngay và tiền được thu, chỉ câu trả lời đến muộn. Retry charge không giải được M1: Payment chưa idempotent, gọi lại sẽ nhận `409`. Cách giải đúng là Saga có bước bù trừ (hoàn tiền) và reservation TTL ở giai đoạn 4, cùng idempotency key cho Payment ở giai đoạn 5.

## Giới hạn đã biết

- Gateway không có circuit breaker cho route monolith; checkout chờ tối đa 30 s (timeout của route) trước khi nhận `504`. Một shop có inventory treo mà breaker chưa mở tốn tới ~12,5 s (reserve và release, mỗi lời gọi ba lần 2 s), nên giỏ từ ba shop trở lên vẫn có thể vượt 30 s. Cần một hạn chót cho cả lần checkout.
- Mức tải K5 vừa đủ để thấy lỗi dây chuyền trên máy này; ở tải lớn hơn, mức 2 cũng sẽ sập. Chưa đo.
- Hàng kẹt ở `reserved` (M2–M4) không có công cụ dọn; phải sửa tay trong database.
- K3 (hai checkout đồng thời của cùng người mua bị trừ tiền hai lần) vẫn chưa giải; test tái hiện vẫn tắt, chờ giai đoạn 5.

Chạy lại:

```bash
docker compose down -v && docker compose up -d --build
bash scripts/seed-demo.sh && bash scripts/smoke.sh
bash scripts/k6/run-baseline.sh                                       # baseline qua gateway
RATE=80 PRE_VUS=200 MAX_VUS=2000 bash scripts/k5-slow-inventory.sh 1  # rồi 2, 3, 4, virtual-no-resilience, virtual-no-timeout
bash scripts/demo-payment-timeout.sh                                  # M1
```
