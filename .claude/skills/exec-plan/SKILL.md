---
name: exec-plan
description: Dispatch a superpowers plan to the "Execute plan" GitHub Actions workflow from the user's machine. Use when the user asks to run a plan "bằng flow exec-plan", "bằng workflow", "trên CI/GitHub Actions", to resume or re-trigger such a run, or to check why a run failed.
---

# exec-plan: chạy plan trên GitHub Actions

Workflow `.github/workflows/execute-plan.yml` checkout một branch, cho Claude thực thi plan bằng subagent-driven-development qua tối đa 4 vòng, push sau mỗi vòng và mở PR khi dừng. Việc của bạn trên máy chỉ là đưa plan lên remote và dispatch. Mọi thứ cần biết để dispatch nằm ở đây; mở script trong `scripts/plan-run/` chỉ khi cần debug.

Repo: `Solo-Knowledge/marketplace-microservices`. Base mặc định: `main`. Branch theo quy ước `phase-<mốc>` (vd. plan `...-giai-doan-5b-...md` → `phase-5b`).

## Các bước

1. **Xác định plan và branch.** Plan nằm ở `docs/superpowers/plans/<file>.md`. Kiểm tra plan có heading `### Task N:` (`grep -cE '^### Task [0-9]+:' <plan>` > 0): workflow đếm task theo đúng định dạng này, 0 task là dừng ngay ở bước chuẩn bị.

2. **Rà plan theo các ràng buộc của runner** (sửa plan trước khi commit nếu vi phạm):
   - Runner chỉ push fast-forward. Bước nào cần đưa `main` vào branch thì dùng `git merge origin/main`, vì rebase viết lại lịch sử và làm bước push hỏng.
   - Runner tự push và mở PR. Bước "push branch và tạo PR" trong plan ghi rõ: khi chạy bằng workflow `Execute plan` thì bỏ qua.
   - Bước cần người (xem trình duyệt, kiểm tra tay) được runner ghi vào mục `Cần người kiểm tra` của ledger rồi đi tiếp; plan không cần sửa gì cho chúng.

3. **Đưa plan lên remote.** Commit plan, `git pull -q --ff-only origin main`, `git push origin main`. Runner đọc plan từ remote:
   - branch chưa có trên remote → tạo từ `origin/<base>`, đọc plan ở đó;
   - branch đã có → đọc plan ở `origin/<branch>`. Sửa plan trên `main` sau đó thì phải merge `main` vào branch rồi push branch, nếu không runner chạy bản plan cũ.

4. **Dispatch** và lấy URL lượt chạy:

   ```bash
   git ls-remote --heads origin <branch>   # rỗng = branch mới, có = làm tiếp
   gh workflow run execute-plan.yml --ref main \
     -f plan=docs/superpowers/plans/<file>.md -f branch=<branch> -f base=main
   sleep 5 && gh run list -w execute-plan.yml -L 1
   ```

   Input tuỳ chọn: `max_iterations` (`1`–`4`, mặc định 4), `stop_after_minutes` (0–329, mặc định 270). Chỉ đặt khi người dùng yêu cầu. `branch` không được là `main` hay trùng `base`.

5. **Báo lại** cho người dùng: link lượt chạy, plan, branch (mới hay làm tiếp), base, các tham số khác mặc định. Nhắc: người dùng tắt workflow CI trong lúc plan chạy, nên trước khi merge PR phải chạy CI tay: `gh workflow run CI --ref <branch>`.

Bước xong khi `gh run list` trả về lượt chạy mới mang tên `Execute plan · <branch> · <plan>`.

## Tham khảo

**Nhiều plan cùng lúc:** concurrency group là `execute-plan-<branch>`. Khác branch thì chạy song song. Cùng branch thì lượt sau xếp hàng, và GitHub chỉ giữ một lượt chờ cho mỗi group (lượt chờ mới thay lượt chờ cũ).

**Làm tiếp sau khi dừng:** dispatch lại với cùng `branch`. Tiến độ nằm trong ledger `.superpowers/ledger/<slug-plan>/` đã commit trên branch; runner import nó và bỏ qua task đã `complete`.

**Chuyển ledger giữa máy và CI:** `scripts/sdd-ledger.sh export <plan>` (máy → CI, rồi commit và push), `scripts/sdd-ledger.sh import <plan>` (CI → máy).

**Trạng thái mỗi vòng** (`done`, `continue`, `stopped:*`): bảng ở mục "Chạy plan trên GitHub Actions" trong `README.md`. Vòng dừng `stopped:*` mở PR nháp, lý do ghi ở đầu PR.

**Debug lượt chạy hỏng:**
- `gh run view <id> --log-failed`; danh sách job: `gh api "repos/Solo-Knowledge/marketplace-microservices/actions/runs/<id>/jobs?filter=all"`.
- Run hỏng mà không có job nào (iter-1 không xuất hiện) là lỗi cấp workflow, thường do kiểu input giữa `execute-plan.yml` và `execute-plan-iteration.yml`: `workflow_dispatch` truyền input `number`/`choice` dưới dạng chuỗi, nên phải bọc `fromJSON(...)`. GitHub không trả thông báo lỗi này qua API; lint để tìm: `docker run --rm -v "$PWD:/repo" -w /repo rhysd/actionlint:latest -no-color .github/workflows/execute-plan*.yml`.
- `stopped:error` "push bị từ chối": lịch sử branch trên remote đã bị viết lại hoặc có người push song song.
- Prompt mà Claude trên runner nhận: `.github/plan-runner/prompt.md`.
