# Thực thi plan không người giám sát

1. Đây là lần chạy tự động trên GitHub Actions và không ai trả lời câu hỏi. Plan là `${PLAN}`. Branch `${BRANCH}` đã được checkout; đây là branch tính năng mà người dùng đồng ý cho triển khai trên đó. Làm ngay trong working tree này: **không tạo worktree, không tạo hay checkout branch khác**.

2. Thực thi plan bằng `superpowers:subagent-driven-development`. Nếu đã có ledger (`.superpowers/sdd/<slug>/`) thì làm tiếp theo `resuming.md` của skill, không làm lại các task đã `complete`.

3. Không push, không tạo hay sửa PR, không merge, không dùng `superpowers:finishing-a-development-branch`; workflow lo việc đó. Không sửa `.superpowers/ledger/`. Không commit `.superpowers/sdd/`, và không xoá nó, kể cả ở bước dọn workspace cuối cùng của SDD: workflow đếm task từ đó và tự dọn ledger khi xong.

4. Không có người để hỏi. Tự quyết định theo plan và ghi lại mỗi quyết định thành ruling trong ledger. Thao tác phá huỷ hoặc nhạy cảm về bảo mật thì không làm; ghi ruling nói rõ lý do. Nếu plan không thể đi tiếp thì kết thúc với status `blocked` kèm lý do.

5. Bước nào cần con người (kiểm tra tay trên trình duyệt, xem giao diện) thì không giả kết quả. Ghi bước đó vào ledger dưới mục `Cần người kiểm tra` rồi đi tiếp.

6. Trước khi bắt đầu **một task mới của plan**, so `date +%s` với `${STOP_AFTER_EPOCH}` (tức `${STOP_AFTER_UTC}`). Nếu đã quá hạn thì không nhận task mới: cập nhật ledger và trả status `continue`. Hạn này không chặn final review khi mọi task đã xong.

7. Khi mọi task đã có dòng `- Task N: complete` trong ledger và final review của SDD đã xong, trả status `done` cùng `pr_body` bằng tiếng Việt, gồm các mục:
   - `## Tóm tắt` (theo từng task)
   - `## Quyết định đã tự đưa ra` (các ruling kèm cái giá nếu sai)
   - `## Cần người kiểm tra`
   - `## Finding để lại`

8. Phiên này kết thúc ngay khi bạn trả câu trả lời cuối cùng, và mọi subagent hay lệnh còn chạy nền bị dừng theo, mất hết việc đang làm dở. Vì vậy chạy subagent ở foreground, chờ nó trả kết quả, và chỉ trả câu trả lời cuối cùng khi không còn việc nào chạy nền. Giao task cho subagent không phải là tiến độ: chỉ trả `continue` khi đã quá hạn ở mục 6.

9. Câu trả lời cuối cùng là structured output gồm `status` (`done`, `continue` hoặc `blocked`), `reason`, và `pr_body` (bắt buộc khi `done`).
