### Task 7: Kiểm chứng cuối và tài liệu

**Files:**
- Create: `docs/journal/phase-7-cqrs-read-model.md`, `scripts/k6/results/checkout-baseline-phase-7a-{before,after}.json`
- Modify: `README.md`, `CLAUDE.md`, `docs/guides/{architecture,development,troubleshooting}.md`, mục 9 của thiết kế tổng, thiết kế giai đoạn 7 (mục 4 và trạng thái)

- [ ] **Step 1: Baseline trước và sau, cùng máy, cùng buổi.** "Trước" chạy từ worktree tại `f9a0009` với `COMPOSE_PROJECT_NAME=mp7before`, "sau" từ nhánh này với `mp7after`; hai project có volume riêng, chạy lần lượt. Mỗi bên: `up -d --build`, `seed-demo.sh`, một lần làm nóng bỏ đi, rồi ba lần `run-baseline.sh`; lưu lần có p95 ở giữa. Ghi `nproc`, `free -g` và load trước mỗi lần. Xong thì `down -v` **hai project này** và xoá worktree. Chạy trên runner GitHub Actions thì cả hai bên phải đo trong cùng một job (nếu `f9a0009` chưa có thì `git fetch` nó), và journal ghi rõ số đo từ runner, cần đo lại trên máy local.

- [ ] **Step 2: K1–K4 trên stack `mp7a` dựng lại từ volume mới.** K1, K3, K4: `OK`. K2: đúng 10 đơn `PAID`, không bán vượt; ngưỡng độ trễ của K2 đã trượt từ trước giai đoạn này nên chỉ ghi lại. Kết quả nào kém hơn journal giai đoạn 5, 6 thì tìm nguyên nhân trước khi đi tiếp: K2 giờ hỏi trạng thái ở Order Query.

- [ ] **Step 3: Tài liệu.** Chỉ ghi số đã đo, kèm cấu hình máy.
  - README: dòng trạng thái, bảng cổng (8090), "tám database", sơ đồ mermaid, số app, bảng API (hai dòng `GET` của người mua ghi thêm: đơn vừa đặt có thể `404` trong chốc lát), breaker của gateway, lệnh chạy bằng Maven, `rebuild-order-query.sh`, mục "Tiến hoá", ghi chú nâng cấp dùng lệnh ở Task 6 Step 7 (không cần `down -v`).
  - `architecture.md`: bảng dữ liệu, bảng Kafka (`order-events` thêm `order-query`), mục ngắn về phần đọc và độ trễ, bảng "Service chết thì sao": `order-service` vẫn xem được đơn; `order-query-service` chết thì không xem được đơn nhưng checkout và thanh toán vẫn chạy; `Kafka` chết thì đơn mới chưa xem được.
  - `troubleshooting.md`: "Đơn đã đặt mà xem thì 404", gồm xem lag, xem dead-letter topic, dựng lại.
  - `development.md`: thêm field vào `OrderSnapshot` thì read model chỉ có nó sau khi thêm cột và dựng lại.
  - `CLAUDE.md`, mục "Bất biến": **Read model chỉ dựng từ `order-events`.** `order-query-service` không gọi Order; không quyết định nghiệp vụ nào dựa trên nó.
  - Journal: những gì đã xây, số đo, giới hạn đã biết (đọc gián đoạn khi dựng lại; đơn vừa đặt chưa có trong danh sách; nút "Thanh toán" có thể hiện lại trong chốc lát).
  - Thiết kế giai đoạn 7, mục 4: ghi đính chính rằng nâng cấp không cần `down -v`. Thiết kế tổng: trạng thái và bảng tiêu chí 7a.

- [ ] **Step 4: Đối chiếu tiêu chí 7a (mục 11 của spec).** Ghi kết quả từng tiêu chí 1–4 vào thiết kế tổng. Tiêu chí 4 ("Mua ngay" không dừng ở 404) cần người xem trên trình duyệt; chưa xem thì ghi là chưa.

- [ ] **Step 5: Kiểm tra lần cuối và commit.** Run: `./mvnw -B verify`. Expected: `BUILD SUCCESS`. Commit: `docs: phase 7a, order reads served by order-query`.

- [ ] **Step 6: PR.** Đẩy nhánh `phase-7a` và mở PR vào `main`, tiêu đề `Giai đoạn 7a — Tách phần đọc đơn`. Khi chạy bằng workflow `Execute plan` thì bỏ qua bước này: runner tự làm. CI đang tắt trong lúc chạy plan, nên trước khi merge phải chạy tay `gh workflow run CI --ref phase-7a`.
