# Giai đoạn 2 — Modular monolith hoàn chỉnh

## Đã xây

Thêm `inventory`, `payment` (giả lập), `cart`, `order` bên cạnh `catalog`; phân quyền người mua/người bán qua Keycloak; ranh giới module được kiểm tra bằng Spring Modulith ([ADR-001](../adr/0001-start-with-modular-monolith.md)).

## Vấn đề gặp phải và cách giải

**Không bán vượt khi nhiều người mua cùng lúc.** `stock_items` có `@Version` và `CHECK (available >= 0)`. Transaction thua cuộc đua bị rollback toàn bộ rồi chạy lại, tối đa 3 lần; hết lượt thì đơn được lưu là `CANCELLED/CONTENTION`.

**Deadlock giữa các đơn nhiều sản phẩm.** Optimistic locking không tránh được deadlock: hai transaction cập nhật hai dòng tồn kho theo thứ tự ngược nhau vẫn khoá chéo nhau. Test `concurrentReserve_withLinesInOppositeOrder_neverDeadlocks` tái hiện được lỗi `deadlock detected` của PostgreSQL. Cách giải: luôn cập nhật theo thứ tự `product_id`.

**Phát hiện xung đột trước khi thu tiền.** `reserve` ghi xuống database ngay, nên xung đột lộ ra trước bước thanh toán, không phải lúc commit.

**Hàng đã trả tiền còn nằm trong giỏ.** Nếu chỉ dọn giỏ sau khi xử lý hết các shop, một lỗi bất ngờ ở shop sau sẽ để lại hàng đã thanh toán trong giỏ và người mua có thể mua lần nữa. Giỏ được dọn ngay sau mỗi đơn thành công.

## Giới hạn đã biết

- **Bấm "Thanh toán" hai lần đồng thời thì bị trừ tiền hai lần:** cả hai request đọc cùng một giỏ, tạo hai đơn đã thanh toán và trừ kho hai lần. Đây là kịch bản K3, dự kiến giải ở giai đoạn 5; test `sameBuyerCheckingOutTwiceAtOnce_paysOnce` tái hiện lỗi và đang được tắt (`@Disabled`) cho đến lúc đó.
- Bước dọn giỏ nằm ngoài transaction của đơn: app chết đúng giữa hai bước thì hàng đã trả tiền vẫn còn trong giỏ.
- Tiền được "thu" bên trong transaction database. Làm được vì cổng thanh toán là giả lập; cổng thật không rollback được.

## Baseline (k6)

Mốc so sánh cho giai đoạn 3–5. Đo một lần, ngày 2026-12-08.

**Kịch bản** ([checkout-baseline.js](../../scripts/k6/checkout-baseline.js)): 1 shop, 20 sản phẩm giá 10.00, tồn kho 1.000.000 mỗi sản phẩm; 20 người mua, mỗi người lặp "bỏ ngẫu nhiên 1 sản phẩm vào giỏ → checkout", không nghỉ; tăng dần 30 s, giữ 2 phút, giảm dần 30 s.

**Máy:** Intel i5-13400F (16 luồng), 15 GiB RAM, WSL2 (kernel 6.18.58.1), Docker 29.5.3, Compose 5.1.4. App, PostgreSQL, Keycloak và k6 chạy chung máy này. Container app giới hạn 512 MB (heap tối đa 75%), connection pool mặc định.

**Phiên bản:** Temurin JDK 25.0.5.1, Spring Boot 4.1.3, Spring Modulith 2.1.3, PostgreSQL 18.7, Keycloak 26.8.2, k6 2.4.0.

| Chỉ số (`POST /api/checkout`) | Giá trị |
|---|---|
| p50 | 15,6 ms |
| p95 | 27,6 ms |
| p99 | 128,5 ms |
| Max | 697 ms |
| Throughput khi đủ 20 người mua | ≈ 645 checkout thành công/giây (77.433 trong 120 s) |
| Tổng số checkout | 107.736 |
| Đơn bị huỷ vì `CONTENTION` | 67 (0,06%) |
| Request HTTP lỗi | 0 / 215.558 |

Độ trễ tính trên cả lần chạy, gồm cả hai đoạn tăng/giảm tải. Ngưỡng đặt trước (`http_req_failed < 1%`, `checks > 99%`) đều đạt. Chưa phân tích nguyên nhân của đuôi p99.

**Kiểm tra dữ liệu sau khi chạy:** số đơn vị trừ khỏi kho bằng đúng số đơn vị trên các dòng đơn đã thanh toán (107.732), không còn hàng bị giữ (`reserved = 0`), app không ghi lỗi hay deadlock nào.

Chạy lại:

```bash
docker compose down -v && docker compose up -d --build
bash scripts/smoke.sh          # chờ stack sẵn sàng
bash scripts/k6/run-baseline.sh
```
