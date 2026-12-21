### Task 7: Đo lần cuối, ADR-009 và tài liệu

**Files:**
- Create: `docs/adr/0009-postgresql-for-the-order-read-model.md`, `scripts/k6/results/checkout-baseline-phase-7b-{before,after}.json`
- Modify: `docs/journal/phase-7-cqrs-read-model.md`, `README.md`, `docs/guides/{architecture,development,troubleshooting}.md`, thiết kế tổng (mục 9), thiết kế giai đoạn 7 (trạng thái); có thể `application.yml` và `compose.yaml` (số consumer)

- [ ] **Step 1: Baseline trước và sau giai đoạn 7, cùng máy, cùng buổi.** Cách làm y như Task 7 Step 1 của plan 7a: "trước" từ worktree tại `f9a0009` (project `mp7before`), "sau" từ nhánh này (`mp7after`), mỗi bên một lần làm nóng và ba lần đo, lưu lần có p95 ở giữa; ghi `nproc`, `free -g`, load. Lần này **xen kẽ** hai bên nếu máy đủ RAM để dựng lại nhanh, nếu không thì ghi rõ là lần lượt. Xong thì `down -v` `mp7before` và xoá worktree; giữ `mp7after` cho Step 2.

- [ ] **Step 2: Tốc độ dựng lại trên topic lớn.** Trên `mp7after`, topic đã có hàng chục nghìn event từ baseline. `docker compose stop order` để không còn event mới (job hết hạn vẫn huỷ đơn sau khi đo tải), rồi chạy `REPLAY_TIMEOUT=1800 bash scripts/rebuild-order-query.sh` hai lần với `ORDER_QUERY_CONSUMERS=1` và hai lần với `3`. Lấy số ở dòng `Replay alone`. Mặc định thành `3` nếu nhanh hơn ít nhất 1,5 lần, nếu không giữ `1`.

- [ ] **Step 3: Chạy lại toàn bộ script nghiệm thu** trên `mp7b` dựng từ volume mới, với code cuối cùng: `smoke.sh`, `rebuild-order-query.sh`, `k6-duplicate-replay.sh`, `demo-outage-recovery.sh`, `measure-read-lag.sh`, `measure-order-search.sh`. K1–K4 không cần chạy lại: 7b không đụng tới đường ghi.

- [ ] **Step 4: ADR-009** theo khuôn của ADR-008. Quyết định: chỉ PostgreSQL. Gồm: ba hướng ở mục 3 của spec; bảng số đo của Task 6; index nào giữ, index nào bỏ, vì sao; cái giá (không xếp hạng, không sửa lỗi gõ, `count(*)` lớn dần theo shop, dựng lại thì gián đoạn phần đọc). Điều kiện chọn lại OpenSearch, viết thành ngưỡng: p95 tìm kiếm ở shop lớn nhất vượt 200 ms với index đã chọn, kèm cỡ shop mà số đo cho thấy điều đó xảy ra (ghi rõ là ngoại suy nếu chưa đo); hoặc có yêu cầu xếp hạng, sửa lỗi gõ, hay tìm kiếm cho người mua trên toàn sàn.

- [ ] **Step 5: Tài liệu.**
  - Journal: mục `## 7b` cùng cấu trúc với 7a (đã xây, quyết định, số liệu kèm điều kiện đo, giới hạn, cần người kiểm tra). Bảng năm phép đo của mục 9 spec, mỗi dòng ghi đạt hay trượt. Giới hạn phải có: sau khi người mua huỷ đơn, dòng `Đã huỷ` chỉ hiện khi tải lại trang (huỷ xong thì trang ngừng hỏi trạng thái).
  - README: trạng thái giai đoạn 7, bảng API (`timeline`, tham số lọc, `summary`), `ORDER_QUERY_CONSUMERS`, hai script đo, dòng `Replay alone`, mục "Tiến hoá". Thay câu "độ trễ này chưa được đo" bằng số đo.
  - `architecture.md`: mục về phần đọc thêm tổng quan, tìm kiếm và link ADR-009; bảng "Service chết thì sao": Order Query chết thì mất cả tổng quan. `development.md`: thêm cột vào `search_text` hay đổi cách bỏ dấu thì phải dựng lại read model. `troubleshooting.md`: tổng quan lệch với danh sách vì một bên tính ngày trả tiền, bên kia ngày đặt.
  - Thiết kế tổng: trạng thái giai đoạn 7, bảng "Tiêu chí hoàn thành mốc 7b" (tiêu chí 5–7), mục "Còn nợ". Giai đoạn 7 chỉ được ghi ✅ khi tiêu chí 4 của 7a cũng đã có người xem trên trình duyệt; nếu chưa thì 🟨.
  - Đo trên máy local thì ghi phần nợ nào của giai đoạn 6, 7a đã trả; đo trên runner thì ghi là cần đo lại.

- [ ] **Step 6: Danh sách cho người kiểm tra trên trình duyệt**, ghi vào journal: "Mua ngay" không dừng ở 404 (tiêu chí 4 của 7a); dòng thời gian tự dài thêm khi đơn đổi trạng thái; trang tổng quan ở màn hình hẹp; tìm không dấu rồi sang trang 2.

- [ ] **Step 7: Kiểm tra lần cuối và commit.** Run: `./mvnw -B verify`. Expected: `BUILD SUCCESS`. Xoá stack và volume của `mp7b`, `mp7after`. Commit: `docs: phase 7b, overview, search and the read store decision`.

- [ ] **Step 8: PR.** Đẩy nhánh `phase-7b`, mở PR vào `main`, tiêu đề `Giai đoạn 7b — Dòng thời gian, tổng quan, tìm kiếm`. Chạy bằng workflow `Execute plan` thì bỏ qua bước này: runner tự làm. Trước khi merge phải chạy tay `gh workflow run CI --ref phase-7b`.
