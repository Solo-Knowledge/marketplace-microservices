### Task 5: Tài liệu của mốc 4b

**Files:**
- Modify: `README.md`, `docs/journal/phase-4-event-driven-saga.md`, `docs/superpowers/specs/2026-12-08-marketplace-microservices-design.md` (mục 9), `docs/superpowers/specs/2026-12-09-giai-doan-4-event-driven-saga-design.md` (mục 4.8)

- [ ] **Step 1: README.**
  - Bảng cổng thêm `8085 | wallet-provider`. Dòng 8083 đổi thành "lần thử thanh toán, gọi wallet-provider".
  - Thay đoạn "Bộ sách sưu tầm bìa da … ví giả lập ở mốc 4a" bằng: seed nạp 1000.00 cho `buyer1` và `buyer2`; trả đơn 12000.00 thì thất bại; `scripts/top-up.sh buyer1 12000` rồi bấm "Thanh toán" lại.
  - Mục "Kịch bản lỗi": thêm `k1-payment-retry.sh`, `k4-payment-outage.sh`, `demo-payment-timeout.sh`, mỗi script một dòng mô tả.
  - Mục "Chế độ chaos": thêm proxy `wallet`.
  - Ghi chú: cần `docker compose down -v` một lần để tạo database `wallet`.
  - Mục "Tiến hoá": thêm dòng mốc 4b. Bỏ câu "Ví giả lập của mốc 4a nằm trong payment-service…".

- [ ] **Step 2: Journal giai đoạn 4, thêm phần "Mốc 4b".**
  - Đã làm gì.
  - M1 trước và sau: giai đoạn 3 thì đơn bị huỷ dù tiền đã bị trừ; 4b thì số liệu của `demo-payment-timeout.sh`.
  - Thời gian phục hồi của K4 (a) và (b), K1 quá hạn, lấy từ Task 4.
  - Giới hạn đã biết:
    - ví chết lâu hơn TTL 24 giờ của Inventory;
    - `NEEDS_REVIEW` phải xử lý tay, chưa có công cụ;
    - API key tĩnh trong repo.
  - Bỏ hai dòng nợ đã trả: "`PaymentAttempt.record()` đọc rồi mới ghi" (sửa bằng `settle_twice_publishesOnce`) và "Ví giả tạm thời".

- [ ] **Step 3: Mục 9 của thiết kế tổng.**
  - Dòng đầu: cập nhật ngày, bỏ chữ "trên nhánh `phase-4`", ghi "4a, 4b xong; còn 4c".
  - Bảng giai đoạn: giai đoạn 4 thành "🔄 Đang làm — 4a, 4b xong".
  - Thêm bảng "Tiêu chí hoàn thành mốc 4b" theo 4 tiêu chí ở mục 8 của spec giai đoạn 4, kèm kết quả thật.
  - Bảng K1–K6:
    - **K1** thành **Đạt** (`k1-payment-retry.sh`);
    - **K4** thành **Đạt** (`demo-outage-recovery.sh` + `k4-payment-outage.sh`);
    - **K3** giữ "Một phần": mỗi lần thử trừ tiền nhiều nhất một lần (`sameTxnConcurrently_debitsOnce`, M1 test), checkout trùng chờ giai đoạn 5.
  - Mục "Còn nợ": M1 đã trả, ví giả đã thay; thêm nợ mới từ journal.

- [ ] **Step 4: Spec giai đoạn 4, mục 4.8.** Thêm các dòng cho những chỗ plan chi tiết hơn spec:
  - `200` với `status` lạ, hay 4xx khác `401`, thì `NEEDS_REVIEW` như `409`;
  - giãn cách tính từ `tries`;
  - ghi kết quả có điều kiện `status = 'PENDING'`;
  - wallet-provider không phụ thuộc `common`.

- [ ] **Step 5: Kiểm tra toàn bộ.**
  Run: `./mvnw -B verify`
  Expected: BUILD SUCCESS. Sau khi push nhánh, CI (`test`, `compose-smoke`) xanh.

- [ ] **Step 6: Commit.**

  ```bash
  git add README.md docs
  git commit -m "docs: phase 4b wallet, K1 and K4 results, M1 resolved"
  ```

- [ ] **Step 7: Push branch và tạo PR.**

  Khi chạy bằng workflow `Execute plan` trên GitHub Actions thì **bỏ qua bước này**: workflow tự push và mở PR (quy tắc 3 trong `.github/plan-runner/prompt.md`). Khi chạy trên máy:

  ```bash
  git push -u origin phase-4b
  gh pr create --base main --head phase-4b --title "Giai đoạn 4b: ví và thanh toán đúng một lần" --body-file <file>
  ```

  Body PR viết bằng tiếng Việt, gồm `## Tóm tắt` (theo từng task), `## Cách kiểm tra` (lệnh test và script đã chạy, kèm kết quả), `## Cần người kiểm tra`; dòng cuối là `🤖 Generated with [Claude Code](https://claude.com/claude-code)`.
  Expected: `gh pr view phase-4b --json state -q .state` in `OPEN`.
