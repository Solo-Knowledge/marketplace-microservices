# Task 9 report: tài liệu giai đoạn 6

Status: DONE_WITH_CONCERNS
Commit: 4c78587 `docs: phase 6 documentation: ADR-008, README, guides; local measurements still pending` (trailer Co-Authored-By: Claude Sonnet 5.5, theo chỉ dẫn). `git add README.md CLAUDE.md docs` only. Step 7 bỏ qua (không push).

Runner: GitHub Actions, nproc 4, RAM 15 GB, swap 2 GB.

## Đã làm

- Step 1: `docs/adr/0008-traces-across-database-waits.md` (mới): vì sao lưu ngữ cảnh trace trong database (cùng transaction với dòng đang chờ), vì sao một trace thay vì span link, vì sao starter thay vì agent; cái giá (trace dài, trace đổi khi K6 đọc lại, lấy mẫu 100%, quên lưu ở chỗ chờ mới thì trace đứt, không có span SQL). Ghi khoá `management.tracing.export.otlp.enabled` (không phải khoá của plan) và lý do. ADR-003: một dòng đính chính dưới chỗ "`tracingspancontext` ... hiện chưa ghi gì".
- Step 2: README
  - trạng thái giữ 5/8, cộng một câu "giai đoạn 6 đã xây xong, chờ đo lại trên máy local";
  - cổng 3000/3200/9090/4318;
  - ghi chú nâng cấp 5c → 6 không cần `down -v`;
  - dòng gateway (dòng cũ ~150): bốn route có breaker, Catalog/Cart không phản hồi thì `503` (trước là `502`/`504`), Cart không tính `503`;
  - mục mới "Quan sát hệ thống": lệnh bật một dòng; hai link `http://localhost:3000/d/orders` và `/d/services`; bảng biến TELEMETRY_ENABLED, TRACING_SAMPLING, OTLP_URL, GATEWAY_CATALOG_TIMEOUT, GATEWAY_CART_TIMEOUT, GATEWAY_BREAKER_ENABLED; metrics nghiệp vụ; các cột trace_context; listener observation; telemetry tắt vẫn tạo span; log của exporter bị hạ mức; `trace-order.sh` và `check-dashboards.sh` (ghi rõ cần traffic); ba ảnh, ghi là chụp trên runner; chi phí đo trên runner;
  - link ADR-008, dòng "Tiến hoá" giai đoạn 6 ("đã xây xong, chờ đo trên máy local").
- Step 3:
  - `troubleshooting.md`: "Đơn bị kẹt" bắt đầu bằng trace (trace-order.sh, trace_context, cách đọc khoảng hở / span outbox / Full GC), rồi mới SQL; mục breaker có bốn route; hai dòng triệu chứng mới (Grafana trống, check-dashboards `no series`); link journal 6.
  - `architecture.md`: đoạn "Trace: một đơn, một trace" trong "Ba cơ chế phải hiểu" (đổi tiêu đề thành "Ba cơ chế phải hiểu (và trace)"); dòng catalog và cart trong "Service chết thì sao" ghi `503`.
  - `development.md`: checklist service mới có `<<: *telemetry`, khối `management`/`logging` (chép từ shipping), listener observation, starter qua `common`; checklist mới "Thêm job có việc chờ trong database" (cột `trace_context`, `traces.current()`, `continueIn`, test cho ngữ cảnh NULL).
  - `CLAUDE.md`: thêm dòng Bất biến nguyên văn.
- Step 4:
  - Thiết kế tổng mục 9: ngày 2026-12-19, vẫn "Đã xong 5/8"; dòng giai đoạn 6 "🟨 Đã xây xong, chờ đo trên máy local" kèm link;
  - bảng tiêu chí 6a/6b/6c (8 dòng, ghi rõ trượt: K2, K3 lần đầu);
  - dòng CI của 5c sửa thành "CI xanh trên `main` tại `4c8603a` (chạy tay ngày 2026-12-19)";
  - K5 bỏ "Dashboard theo thời gian thực" khỏi cột còn thiếu, thay bằng giới hạn thật (không thấy độ trễ inventory);
  - nợ mới của giai đoạn 6 và "Đã trả ở giai đoạn 6" (breaker Catalog/Cart chuyển từ danh sách nợ sang đây).
  - Spec giai đoạn 6: trạng thái "đã triển khai; đã xây xong, chờ đo trên máy local".
- Journal: thêm mục "Đính chính và trạng thái (Task 9)":
  - đính chính giả định "máy local (16 lõi)" thành "ghi nproc/free -g của máy thật";
  - chỉ dẫn tới hai mục "Cần đo lại trên máy local" đã có;
  - kết quả kiểm tra cuối, kể cả lần seed trượt.

## Step 5: kiểm tra từ volume trống

1. `docker compose --profile observability down -v`
2. `./mvnw -B verify`: **BUILD SUCCESS**, 562 test, 0 failure, 0 error, 0 skipped, 11:25 min. Chạy trên cây làm việc trước khi sửa docs; chỉ docs thay đổi sau đó.
3. Lên stack: `export TELEMETRY_ENABLED=true SHIPPING_DISPATCH_DELAY=2s SHIPPING_DELIVERY_DELAY=2s; docker compose --profile observability up -d --build --wait`. Có thêm độ trễ giao hàng ngắn và `--wait` so với lệnh một dòng trong README. Khoảng 54 s (image có cache).
4. Lần chạy đầu: `seed-demo.sh` → `SEED FAILED: PUT /api/inventory/<id>: expected 200, got 503 ... /fallback/inventory`.
   - Breaker `inventory` của gateway ghi 1 lời gọi lỗi, vẫn đóng.
   - Log không có WARN/ERROR liên quan; Tempo không có trace > 1 s.
   - Nguyên nhân chưa xác định. Có thể là timeout 2 s ở lần gọi đầu khi inventory còn lạnh, nhưng chưa kiểm chứng.
5. Chạy lại cả chuỗi khoảng 2 phút sau, không đổi gì:
   - `SEED OK`
   - `SMOKE OK`
   - `TRACE OK`: trace 1b5ff5cb…, đủ 8 service, 49 span, chờ outbox lâu nhất 197 ms
   - `DASHBOARDS OK: 31 queries`
6. Stack đã down (`docker compose --profile observability down`, giữ volume); `docker ps` trống.

## Concerns

1. Lần seed đầu sau khi dựng mới trượt với `503` từ inventory (xem trên), chưa rõ nguyên nhân. CI `compose-smoke` có thể gặp nếu chạy seed ngay sau `--wait`. Đã ghi vào journal.
2. Trạng thái giai đoạn 6 không phải ✅: theo ruling, mọi số đo chỉ có trên runner. Khi đo trên máy local xong, cần:
   - sửa mục 9 (dòng 6 và bảng tiêu chí), README (trạng thái 6/8, dòng Tiến hoá), spec giai đoạn 6;
   - thêm số đo vào journal.
3. "Cần người kiểm tra" không đổi: dashboard, trace trong Grafana (`http://localhost:3000`), giao diện web `http://localhost:8081`, Mailpit `http://localhost:8025`. Link `/d/orders`, `/d/services` trong README dựa trên uid đã kiểm qua API (Task 6), chưa mở bằng trình duyệt.
4. Khoảng span/outbox trong ADR-008 và bảng tiêu chí (49–56 span, 197–585 ms) gộp các lần chạy của Task 4, 6, 7 và lần này, đều trên runner.
5. Step 7 (push, PR, CI) không làm theo chỉ dẫn.
