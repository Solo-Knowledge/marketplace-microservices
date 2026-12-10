# Thực thi plan superpowers trên GitHub Actions — Design

Ngày: 2026-12-10 · Trạng thái: chờ duyệt

## 1. Mục đích

Một plan superpowers, khi đã được viết và chốt (ví dụ `docs/superpowers/plans/2026-12-09-giai-doan-4a-xuong-song-saga.md`), sẽ được Claude Code thực thi trên GitHub Actions từ đầu đến cuối. Cách thực thi giống như khi chạy ở máy bằng `superpowers:subagent-driven-development` (SDD). Kết quả cuối cùng là một PR.

Không có tương tác: không @claude, không comment trong issue hay PR, không chờ người trả lời. Người dùng chỉ đưa vào plan và branch, rồi nhận về PR.

Lý do: một plan cỡ 4a chạy ở máy mất khoảng 5,5 giờ cho 12/13 task, chiếm máy và phải có người trông. Plan có thể bị ngắt giữa chừng (lần 4a bị ngắt ở Task 12 vì máy khởi động lại) và cần làm tiếp được từ chỗ đã dừng.

## 2. Mục tiêu, không làm, và những kết quả coi là thất bại

**Mục tiêu**
- Chạy một plan đã chốt trên một branch tính năng, đến khi mọi task xong rồi tạo PR.
- Làm tiếp được một branch đang dở, dù việc trước đó chạy trên CI hay ở máy. Chuyển được theo cả hai chiều: máy → CI và CI → máy.
- Vượt được giới hạn 6 giờ mỗi job bằng cách chạy nhiều vòng nối tiếp nhau.
- Mọi quyết định Claude tự đưa ra (ruling) và mọi bước cần người kiểm tra tay đều hiện trong PR.

**Không làm**
- Trả lời comment review hay @claude trong PR hoặc issue.
- Tự merge PR.
- Viết spec hoặc plan trên CI. Brainstorming và writing-plans vẫn làm ở máy.
- Tự rebase khi `base` thay đổi trong lúc plan đang chạy.
- Chạy hai lần cùng lúc trên một branch.
- Dùng self-hosted runner.

**Coi là thất bại, dù workflow có chạy**
- PR báo "xong" trong khi còn task chưa làm, hoặc test chưa từng được chạy.
- Lặp hết vòng này đến vòng khác trên một task bị kẹt, tốn hàng giờ runner và token mà không tiến lên.
- Claude push, force-push hoặc merge vào `main`, hay vào bất kỳ branch nào ngoài branch được giao.
- File ledger lẫn vào các commit của task, hoặc còn nằm trong diff cuối cùng của PR.
- Hỏi người qua comment PR hoặc issue.

## 3. Ràng buộc đã kiểm chứng

| Ràng buộc | Nguồn |
|---|---|
| Khi có input `prompt`, claude-code-action chạy tự động, không cần trigger phrase. Chế độ này chỉ nhận các sự kiện `workflow_dispatch`, `repository_dispatch`, `schedule` và `workflow_run`; không nhận `push`. | `anthropics/claude-code-action`: `src/github/context.ts`, `docs/experimental.md` |
| Mặc định action từ chối actor là bot. Muốn cho phép thì phải khai báo `allowed_bots`. | `docs/security.md` |
| Action cài plugin qua hai input `plugins` và `plugin_marketplaces`. Superpowers ở máy là `superpowers@claude-plugins-official` bản 7.0.2, lấy từ marketplace `https://github.com/anthropics/claude-plugins-official.git`. | `action.yml`, `~/.claude/plugins/cache` |
| Action thêm `--permission-mode auto`. `claude_args` của người dùng được nối vào sau nên ghi đè được. | `src/modes/agent/index.ts` |
| Mỗi job trên runner GitHub chạy tối đa 6 giờ. | Giới hạn của GitHub Actions |
| Push hoặc tạo PR bằng `GITHUB_TOKEN` thì không kích hoạt workflow khác (`ci.yml` sẽ không chạy trên PR đó). Ngoại lệ duy nhất là `workflow_dispatch` và `repository_dispatch`. | Tài liệu GitHub Actions |
| `ci.yml` chỉ chạy khi push lên `main` và trên `pull_request`. Push lên branch tính năng chưa có PR thì không chạy CI. | `.github/workflows/ci.yml` |
| Repo để private, nên phút Actions có tính phí. | `gh repo view` |
| SDD đặt ledger ở `.superpowers/sdd/<tên-plan>/progress.md`, ngay trong working tree. Thư mục `.superpowers/sdd/` tự gitignore bằng `*`. | `skills/subagent-driven-development/scripts/sdd-workspace` |
| SDD làm tiếp từ ledger: nếu dòng đầu ghi đúng plan, nó bỏ qua các task đã có dòng `Task <N>: complete` và làm tiếp từ task đầu tiên chưa có dòng đó. Task có dòng cuối là một vòng sửa thì làm tiếp vòng sửa kế tiếp. | `references/resuming.md` |
| SDD chỉ dừng để hỏi người trong bốn trường hợp: thao tác không đảo ngược được; thao tác nhạy cảm về bảo mật; tác động ra ngoài worktree như merge, push lên branch dùng chung hay publish; plan hỏng tới mức mọi hướng đi đều là đoán. Mọi chỗ mơ hồ khác thì nó tự ra ruling rồi làm tiếp. | `SKILL.md` |
| Claude Code đọc `.claude/rules/*.md` trong repo, nạp lúc khởi động như CLAUDE.md. | code.claude.com/docs/en/memory |
| Mỗi task trong plan là một heading `### Task <N>:`. | Các plan trong `docs/superpowers/plans/` |
| Thời gian thực tế ở máy: giai đoạn 3 khoảng 2 giờ; 4a khoảng 5,5 giờ cho 12/13 task. | `git log` |

## 4. Các cách đã cân nhắc

**Lưu ledger giữa các lần chạy**
- *A. Artifact của Actions.* Upload cuối mỗi job, đầu job sau tra API tìm artifact mới nhất rồi tải bằng `actions/download-artifact` kèm `github-token` và `run-id`. Ưu điểm là PR sạch. Nhược điểm: ledger và code nằm hai nơi nên có thể lệch nhau, và artifact hết hạn theo thời gian lưu giữ. Việc lệch đã xảy ra ở máy: cùng plan 4a, ledger ở checkout chính dừng ở Task 4, còn ledger trong worktree `phase-4` đã tới Task 12.
- **B. Commit ledger vào chính branch. Người dùng chọn cách này.** Checkout branch là có đủ cả code lẫn ledger, và chuyển qua lại giữa máy với CI được.

**Lặp qua giới hạn 6 giờ**
- **Nối nhiều job trong một lần chạy. Mình chọn cách này.** N job gọi cùng một reusable workflow; job sau chỉ chạy khi job trước trả về `continue`. Actor vẫn là người bấm, mọi vòng hiện trên một trang run.
- *Job tự gọi lại workflow bằng `gh workflow run`.* Lần chạy mới có actor `github-actions[bot]`, nên phải thêm `allowed_bots` và quyền `actions: write`. Mỗi vòng lại thành một run riêng.
- *Self-hosted runner* (job được chạy tới 5 ngày). Loại, vì cần một máy luôn bật, trái với lý do chuyển lên CI.

**Đưa rule của người dùng lên CI**
- **Commit vào `.claude/rules/` trong repo. Mình chọn cách này.** Rule không đổi giữa các lần chạy, và cùng một rule áp dụng cho cả máy lẫn CI.
- *Lưu trong artifact hoặc secret rồi ghi ra `~/.claude/rules` khi chạy.* Phức tạp hơn mà không được gì thêm.

## 5. Thiết kế

### 5.1 Đầu vào (`workflow_dispatch`)

| Input | Bắt buộc | Ý nghĩa |
|---|---|---|
| `plan` | có | Đường dẫn plan, tính từ gốc repo |
| `branch` | có | Branch tính năng. Từ chối nếu trùng `base` hoặc `main`. |
| `base` | không, mặc định `main` | Branch gốc khi tạo branch mới, và là đích của PR |
| `max_iterations` | không, mặc định 4, tối đa 4 | Số vòng tối đa |

Đặt `concurrency` ở mức workflow với `group: execute-plan-<branch>` và `cancel-in-progress: false`. Lần chạy thứ hai trên cùng branch sẽ xếp hàng chờ, không chạy chồng.

### 5.2 Tổng quan

```
workflow_dispatch(plan, branch, base, max_iterations)
 └─ vòng 1 ─(continue)→ vòng 2 ─(continue)→ vòng 3 ─(continue)→ vòng 4
     mỗi vòng: chuẩn bị → Claude chạy SDD → lưu lại → xác định trạng thái
     trạng thái done          → dọn ledger, tạo hoặc cập nhật PR (ready)
     trạng thái stopped:<lý do> → tạo hoặc cập nhật PR nháp, ghi lý do ở đầu
```

Chỉ khi plan dừng mới có PR. Các vòng giữa chỉ push branch, nên chưa chạy CI. Riêng trường hợp branch đã có sẵn PR thì mỗi lần push vẫn kích hoạt CI.

### 5.3 Một vòng

1. **Checkout.** Dùng token `PLAN_RUNNER_TOKEN` với `fetch-depth: 0`. Nếu `origin/<branch>` đã có thì checkout nó; nếu chưa thì tạo từ `origin/<base>`. Sau đó kiểm tra file `plan` có tồn tại trên branch; không có thì dừng với thông báo rõ ràng.
2. **Nạp ledger.** Chạy `scripts/sdd-ledger.sh import <plan>` (xem 5.4). Ghi lại số dòng `Task <N>: complete` hiện có, gọi là `before`.
3. **Môi trường.** `actions/setup-java` bản Java 25 temurin, `cache: maven`. Docker có sẵn trên `ubuntu-latest` (Testcontainers và Compose dùng).
4. **Hạn dừng.** Đặt `PLAN_RUN_STOP_AFTER` bằng thời điểm bắt đầu vòng cộng 270 phút.
5. **Claude.** Bước `anthropics/claude-code-action@v1` với `timeout-minutes: 330`, prompt như ở 5.6, plugin superpowers, và quyền như ở 5.5.
6. **Dọn dẹp** (`if: always()`). Nếu Claude đã rời khỏi `<branch>` thì checkout lại branch này. Sau đó bỏ mọi thay đổi chưa commit ngoài ledger bằng `git reset --hard` và `git clean -fd`. **Không** dùng `-x`, vì `-x` xoá luôn `.superpowers/sdd`. Nếu có thứ bị bỏ, workflow ghi thêm một dòng vào ledger, ví dụ `- <thời điểm>: vòng K kết thúc (<lý do>); thay đổi chưa commit đã bị bỏ`.
7. **Lưu ledger** (`if: always()`). Chạy `scripts/sdd-ledger.sh export <plan>`. Nếu có thay đổi thì commit `chore(sdd): ledger checkpoint (vòng K)`.
8. **Push** (`if: always()`). Dùng `PLAN_RUNNER_TOKEN`, chỉ fast-forward, không bao giờ force.
9. **Xác định trạng thái** theo 5.7, rồi đưa ra làm output của job.
10. **Kết thúc**, chỉ khi trạng thái khác `continue`: làm theo 5.8.

`timeout-minutes` của cả job đặt khoảng 355 phút. Hạn dừng 270 phút là cho Claude dừng êm. Mốc 330 phút là chặn cứng, để các bước 6–10 còn đủ thời gian chạy trước khi hết 6 giờ.

### 5.4 Ledger trong branch

- **Bản commit** nằm ở `.superpowers/ledger/<tên-plan>/`, là thư mục được git theo dõi bình thường. Bản này gồm mọi file trong workspace của SDD trừ `*.diff` (các review package tạo lại được từ git) và các file trạng thái của vòng (5.6).
- **Bản làm việc** vẫn là `.superpowers/sdd/<tên-plan>/`, bị ignore. SDD đọc và ghi ở đây như bình thường.
- `scripts/sdd-ledger.sh import|export <plan>` sao chép giữa hai thư mục này. `<tên-plan>` là tên file plan bỏ đuôi `.md`, đúng như `sdd-workspace` đặt. Workflow dùng script này; người dùng cũng dùng nó ở máy.
- `import` phải tạo `.superpowers/sdd/.gitignore` có nội dung `*` nếu file này chưa có. Repo không theo dõi file nào trong `.superpowers/`, nên trên một checkout mới, file ignore này chỉ xuất hiện khi SDD chạy `sdd-workspace`. Nếu ledger được chép vào trước thời điểm đó mà chưa có file ignore, `git add -A` của subagent sẽ commit luôn ledger.
- **Vì sao không commit thẳng thư mục `.superpowers/sdd/`:** file đã được theo dõi vẫn bị `git add -A` đưa vào commit dù nằm trong thư mục ignore. Khi đó các subagent sẽ vô tình commit thay đổi ledger lẫn vào commit của task. Tách ra hai thư mục thì chỉ workflow động tới bản commit, và chỉ ở bước 7.
- **Khi xong (`done`):** một commit `chore(sdd): remove execution ledger` xoá `.superpowers/ledger/<tên-plan>/` trước khi PR chuyển sang ready. Các ruling và mục "cần người kiểm tra" đã nằm trong nội dung PR. Khi dừng giữa chừng, ledger được giữ lại vì cần cho lần chạy tiếp theo.

### 5.5 Ai làm gì, quyền và token

| Việc | Ai làm |
|---|---|
| Viết code, chạy test, commit từng task, ghi ledger, ghi file trạng thái và nội dung PR | Claude (SDD) |
| Checkout, nạp và lưu ledger, push, tạo PR hay chuyển PR sang ready | Các bước bash của workflow |

- Claude nhận `github_token: ${{ github.token }}`, còn job chỉ khai báo `permissions: contents: read`. Vì vậy Claude **không thể** push, kể cả khi prompt bị hiểu sai. Action ghi token này vào remote URL, nên bước push phải tự đặt lại remote URL bằng `PLAN_RUNNER_TOKEN`.
- `PLAN_RUNNER_TOKEN` là PAT fine-grained, chỉ cấp cho repo này, quyền Contents, Pull requests và Workflows ở mức read/write (Workflows là bắt buộc để push được commit sửa `.github/workflows/`, như `ci.yml`). PR mở bằng token này thì `ci.yml` chạy được. Token chỉ dùng ở các bước bash, không đưa cho Claude.
- Runner là máy dùng một lần và plan do chính người dùng viết, nên Claude chạy với `--permission-mode bypassPermissions`. Phải tránh để chế độ `auto` chặn một lệnh mà không có ai để duyệt. Thêm lớp chặn trong `settings` bằng `permissions.deny`: `Bash(git push:*)`, `Bash(gh pr:*)`, `Bash(gh workflow:*)`.

### 5.6 Prompt cho Claude

Prompt bắt buộc phải nói rõ những điều sau. Câu chữ do builder viết.

- Đây là lần chạy tự động trên GitHub Actions và không ai trả lời. Plan là `<plan>`. Branch `<branch>` đã được checkout và là branch tính năng mà người dùng cho phép triển khai trên đó.
- Thực thi plan bằng `superpowers:subagent-driven-development`. Nếu ledger đã có thì làm tiếp theo `resuming.md`.
- Không push, không tạo hay sửa PR, không merge, không dùng `superpowers:finishing-a-development-branch`; workflow lo phần đó. Không động vào `.superpowers/ledger/`. Không commit `.superpowers/sdd/`.
- Không có người để hỏi. Thao tác phá huỷ hoặc nhạy cảm về bảo mật thì không làm và ghi ruling. Nếu plan không đi tiếp được thì ghi trạng thái `blocked` kèm lý do rồi thoát.
- Bước nào cần người làm (kiểm tra tay trên trình duyệt, xem giao diện…) thì không giả kết quả. Ghi bước đó vào ledger, dưới mục "Cần người kiểm tra".
- Trước khi bắt đầu một task mới, kiểm tra `date` so với `PLAN_RUN_STOP_AFTER`. Nếu đã quá hạn thì không nhận task mới: cập nhật ledger, ghi trạng thái `continue`, rồi thoát.
- Khi mọi task đã có dòng `complete` và final review của SDD đã xong: ghi trạng thái `done` và soạn nội dung PR gồm tóm tắt theo task, các ruling, mục "Cần người kiểm tra", các finding Minor để lại, và phiên bản superpowers đã dùng.
- File trạng thái (`done|continue|blocked` + lý do) và file nội dung PR nằm ở `$RUNNER_TEMP/plan-run/`.

### 5.7 Xác định trạng thái

`total` là số heading `### Task <N>:` trong plan. `after` là số dòng `Task <N>: complete` trong ledger sau vòng này.

| Claude ghi | Số task xong | Kết quả |
|---|---|---|
| `blocked` | bất kỳ | `stopped:blocked` |
| `done` | `after == total` | `done` |
| `done` | `after < total` | được coi như `continue`, xét theo hai dòng dưới |
| `continue` hoặc không ghi gì | `after > before` | `continue`; riêng vòng cuối thì `stopped:cap` |
| `continue` hoặc không ghi gì | `after == before` | `stopped:no-progress` |
| bước Claude lỗi trước khi chạy (thiếu secret, cài đặt hỏng) | — | `stopped:error` |

Trường hợp "không ghi gì" bao gồm hết hạn 330 phút và hết hạn mức sử dụng của tài khoản Claude. Nếu một task thật sự cần lâu hơn một vòng thì `no-progress` sẽ dừng lại, và người dùng tự chạy lại với cùng branch. Cách này được chọn có chủ ý: thà dừng sớm còn hơn đốt thêm 4 vòng.

### 5.8 PR

- Nếu branch chưa có PR thì tạo bằng `gh pr create --base <base> --head <branch>`. Nếu đã có thì cập nhật nội dung.
- `done`: xoá ledger như ở 5.4, push, chuyển PR sang ready (`gh pr ready` nếu PR đang là nháp). Nội dung PR lấy từ file Claude soạn.
- `stopped:*`: PR nháp. Đầu nội dung ghi lý do dừng, task đang dở và cách làm tiếp (chạy lại workflow với cùng `branch`).
- Tiêu đề PR lấy từ heading H1 của plan.

### 5.9 Môi trường của Claude trên CI

- Plugin: `plugin_marketplaces: https://github.com/anthropics/claude-plugins-official.git`, `plugins: superpowers@claude-plugins-official`. Ghi phiên bản thực tế vào PR. Nếu action hoặc CLI cho phép thì ghim phiên bản.
- Rule: chép `~/.claude/rules/context7.md` vào `.claude/rules/context7.md` và commit. Thêm `.claude/worktrees/` vào `.gitignore` (hiện cả `.claude/` đang untracked).
- Context7 là tuỳ chọn: chỉ cấu hình MCP Context7 qua `--mcp-config` khi có secret `CONTEXT7_API_KEY`. Nếu không có, Claude vẫn kiểm tra API bằng cách đọc jar trong `~/.m2`, như các subagent đã làm khi chạy 4a.
- Model của controller: `--model claude-sonnet-5-5`. Model của subagent do SDD tự chọn, như khi chạy ở máy.

### 5.10 Chuyển một branch dở dang giữa máy và CI

**Từ máy lên CI** (ví dụ `phase-4`):
1. Commit file plan nếu còn untracked. Với phần sửa dở chưa commit, chọn một trong hai: commit dưới dạng WIP hoặc bỏ đi. Thêm một dòng vào ledger ghi lại lựa chọn đó.
2. Chạy `scripts/sdd-ledger.sh export <plan>` từ đúng working tree có ledger mới nhất, rồi commit.
3. Push branch, sau đó chạy workflow với `branch=<branch đó>`.

**Từ CI về máy:** pull branch, chạy `scripts/sdd-ledger.sh import <plan>`, rồi chạy SDD như bình thường.

## 6. Thiết lập một lần

- Một trong hai secret: `CLAUDE_CODE_OAUTH_TOKEN` (dùng gói đăng ký; một vòng có thể bị ngắt khi chạm hạn mức sử dụng, khi đó 5.7 xử lý như trường hợp không ghi gì) hoặc `ANTHROPIC_API_KEY` (tính tiền theo token).
- `PLAN_RUNNER_TOKEN` như mô tả ở 5.5: PAT fine-grained với quyền Contents, Pull requests và Workflows ở mức read/write.
- Tuỳ chọn: `CONTEXT7_API_KEY`.
- Các thay đổi `.gitignore` và `.claude/rules/` ở 5.9.

## 7. Quyết định mình tự đưa ra

1. Nối job trong một lần chạy, tối đa 4 vòng (khoảng 22 giờ), thay vì để job tự gọi lại workflow.
2. Dừng êm ở phút 270, chặn cứng ở phút 330.
3. Ledger được commit ở `.superpowers/ledger/<tên-plan>/` và sao chép qua lại với thư mục làm việc; bỏ `*.diff`; xoá khi `done`.
4. Claude chỉ có token đọc. Push và PR do workflow làm bằng PAT.
5. Thay đổi chưa commit lúc kết thúc vòng bị bỏ đi; vòng sau làm lại task đó.
6. Chỉ tạo PR khi plan dừng: ready nếu `done`, nháp nếu `stopped:*`.
7. Vòng nào không hoàn thành thêm task nào thì dừng (`no-progress`).
8. Claude chạy với `bypassPermissions` cộng danh sách `deny`.
9. Rule được commit vào `.claude/rules/`; Context7 là tuỳ chọn.
10. Controller dùng Sonnet 5.5 (đổi từ Opus ngày 2026-12-10 theo yêu cầu người dùng).

## 8. Để lại cho builder

- Cấu trúc YAML cụ thể: reusable workflow hay composite action, và cách nối output giữa các job khi một số job bị skip.
- Kiểm tra `permissions.deny` có còn hiệu lực dưới `bypassPermissions` ở phiên bản Claude Code mà action cài.
- Kiểm tra Claude ghi được vào `$RUNNER_TEMP/plan-run/`. Nếu không được, dùng `.superpowers/sdd/<tên-plan>/run/` và loại thư mục này khỏi export.
- Cách viết nội dung PR, theo phong cách các PR trước trong repo.
- Ghim phiên bản superpowers, nếu làm được.
- Cách xác thực MCP Context7 hiện tại.
- **Kiểm thử workflow** bằng một plan nhỏ dùng xong bỏ (2–3 task) trên một branch thử, đặt hạn dừng ngắn để đi qua đủ các nhánh: branch mới; làm tiếp branch có sẵn ledger; `continue` sang vòng 2; `blocked`; `no-progress`; `done` có xoá ledger. Ngoài ra kiểm tra ledger không lọt vào bất kỳ commit task nào.
- Cách tính `before`/`after` dựa vào định dạng ledger của SDD (`Task <N>: complete`). Nếu superpowers đổi định dạng này thì bước kiểm tra phải đổi theo. Cần ghi chú điều đó ngay trong script.
