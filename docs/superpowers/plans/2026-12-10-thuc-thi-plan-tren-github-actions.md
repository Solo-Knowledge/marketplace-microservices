# Thực thi plan superpowers trên GitHub Actions Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Workflow `Execute plan` nhận vào một plan superpowers và một branch. Claude Code thực thi plan bằng subagent-driven-development qua tối đa 4 vòng, mỗi vòng ≤ 6 giờ. Ledger được giữ trong branch, và khi dừng thì có một PR.

**Architecture:** Mỗi vòng là một job của reusable workflow `execute-plan-iteration.yml`, gồm ba phần: `pre.sh` → `anthropics/claude-code-action` → `post.sh`. Hai script bash bao quanh bước Claude lo mọi việc có tác động ra ngoài: chuyển branch, nạp và lưu ledger, push, tạo PR. Claude chỉ có token đọc và trả trạng thái qua structured output. Workflow `execute-plan.yml` nối 4 job vòng lại với nhau; job sau chỉ chạy khi job trước trả `continue`.

**Tech Stack:** GitHub Actions (`workflow_dispatch`, `workflow_call`), `anthropics/claude-code-action@v1`, plugin `superpowers@claude-plugins-official`, bash, git, `gh`, `jq`, `envsubst`; kiểm tra tĩnh bằng `koalaman/shellcheck` và `rhysd/actionlint` chạy qua Docker.

**Spec:** `docs/superpowers/specs/2026-12-10-thuc-thi-plan-tren-github-actions-design.md`

## Global Constraints

**Giá trị cố định**
- Input của `workflow_dispatch`:
  - `plan` (bắt buộc);
  - `branch` (bắt buộc);
  - `base`, mặc định `main`;
  - `max_iterations`, kiểu choice `1`–`4`, mặc định `4`;
  - `stop_after_minutes`, kiểu number, mặc định `270`.
- Mốc thời gian: hạn dừng êm là `stop_after_minutes` (mặc định 270 phút). Bước Claude có `timeout-minutes: 330` và `continue-on-error: true`. Cả job có `timeout-minutes: 355`.
- `concurrency`: `group: execute-plan-${{ inputs.branch }}`, `cancel-in-progress: false`.
- Đường dẫn ledger:
  - bản làm việc: `.superpowers/sdd/<slug>/`;
  - bản commit: `.superpowers/ledger/<slug>/`;
  - `<slug>` là tên file plan bỏ đuôi `.md`;
  - khi export thì bỏ các file `*.diff`.
- Đếm task:
  - tổng số task: các dòng khớp `^### Task [0-9]+:` trong plan;
  - task đã xong: số N **khác nhau** trên các dòng khớp `^- Task [0-9]+: complete` trong `progress.md`.
- Commit do workflow tạo dùng identity `github-actions[bot]` / `41898282+github-actions[bot]@users.noreply.github.com`, với đúng các message:
  - `chore(sdd): ledger checkpoint (vòng <K>)`;
  - `chore(sdd): remove execution ledger`.
- Khi bỏ thay đổi chưa commit, thêm vào ledger đúng một dòng: `- <UTC ISO-8601>: vòng <K> kết thúc (claude: <outcome>); thay đổi chưa commit đã bị bỏ`.
- Trạng thái của một vòng chỉ nhận một trong các giá trị: `done`, `continue`, `stopped:blocked`, `stopped:no-progress`, `stopped:cap`, `stopped:error`.
- `claude_args` có dạng `--model claude-sonnet-5-5 --permission-mode bypassPermissions --json-schema '<schema rút gọn>'`. Khi có `CONTEXT7_API_KEY` thì thêm `--mcp-config <file>`.
- Plugin:
  - `plugin_marketplaces: https://github.com/anthropics/claude-plugins-official.git`;
  - `plugins: superpowers@claude-plugins-official`.
- Context7:
  - URL `https://mcp.context7.com/mcp`;
  - header `Authorization: Bearer <key>`.
- Phiên bản action: `actions/checkout@v7` và `actions/setup-java@v6` (temurin 25, `cache: maven`), giống `ci.yml`; `anthropics/claude-code-action@v1`.

**Token và quyền**
- Job chỉ khai báo `permissions: contents: read`.
- Claude nhận `github_token: ${{ github.token }}`.
- `PLAN_RUNNER_TOKEN` (PAT) chỉ xuất hiện trong các bước bash và trong bước checkout (với `persist-credentials: false`).
- Push luôn là fast-forward. Không bao giờ dùng `--force`.
- Giá trị input và output của Claude được đưa vào script qua `env:`. Không chèn `${{ }}` vào giữa câu lệnh shell.

**Script**
- Viết bằng bash, bắt đầu bằng `set -euo pipefail`, thụt lề 4 dấu cách, comment tiếng Anh, theo kiểu `scripts/*.sh` hiện có.
- Script làm việc trên repo ở **thư mục hiện tại** (`git rev-parse --show-toplevel`). Nó tìm `lib.sh` theo vị trí của chính file script, không theo thư mục hiện tại.
- Trên runner chỉ dùng các công cụ có sẵn trên `ubuntu-latest`: git, jq, gh, envsubst, tar.
- Lint, chạy ở gốc repo, kết quả phải rỗng: `docker run --rm -v "$PWD:/mnt" -w /mnt koalaman/shellcheck:<tag> scripts/sdd-ledger.sh scripts/plan-run/*.sh scripts/plan-run/tests/*.sh`. Ghim một tag ổn định cụ thể và kiểm tra tag mới nhất trên Docker Hub khi làm Task 1.
- Test: `bash scripts/plan-run/tests/run.sh`. Lệnh in `PASS`/`FAIL` cho từng test và trả mã khác 0 nếu có test hỏng.

**Khác với spec, có chủ ý**
- Trạng thái và nội dung PR đi qua structured output của action (`--json-schema` → `steps.<id>.outputs.structured_output`), không qua file trong `$RUNNER_TEMP/plan-run/`. Như vậy mục còn ngỏ ở spec 8 về việc ghi file được giải quyết luôn.
- Công cụ (script, prompt, settings, rule) lấy từ ref của workflow (`main`). Chúng được chép sang `$RUNNER_TEMP/plan-runner` **trước khi** chuyển branch, vì branch tạo từ trước khi có runner (như `phase-4`) không có các file này. Rule được cài vào `~/.claude/rules/` của runner, nên không file nào lọt vào working tree.
- `.gitignore` gốc bỏ qua `.superpowers/`, nên mọi lệnh `git add` cho ledger đều dùng `-f`. Dòng ignore đó được giữ nguyên.
- Thêm input `stop_after_minutes` để thử nhánh `continue` mà không phải chờ 4,5 giờ.
- Spec 5.7 có trạng thái `stopped:error` riêng cho trường hợp Claude lỗi trước khi chạy. Ở đây trạng thái này chỉ dùng khi bước Claude bị **skip** (một bước chuẩn bị hỏng) hoặc khi push hỏng. Lỗi xảy ra bên trong action (thiếu secret, cài plugin hỏng) được xét theo tiến độ và thành `stopped:no-progress`; reason vẫn ghi `claude: failure`.
- Không ghim phiên bản superpowers, vì chưa kiểm chứng được input `plugins` có nhận phiên bản hay không. Phiên bản thực tế được ghi vào chân trang PR.
- Thêm một job vào `ci.yml` để chạy test và lint cho script và workflow.

## Review Focus

- **Branch được tạo trước khi có runner** (như `phase-4`): trên branch không có `scripts/plan-run/`, `.github/plan-runner/` hay `.claude/rules/`. Vòng chạy vẫn phải thành công nhờ công cụ đã chép từ `main`. Test `firstIteration_onBranchPredatingRunner_continues` (Task 5).
- **Subagent chạy `git add -A`** trong khi ledger đang nằm trong working tree: commit của task không được chứa đường dẫn nào dưới `.superpowers/`. Test `firstIteration_onBranchPredatingRunner_continues` kiểm tra commit `feat: task 1` (Task 5); `import_createsIgnoreFileWhenMissing` (Task 1).
- **Có người push lên branch trong lúc vòng đang chạy:** push bị từ chối, không force, vòng kết thúc `stopped:error` và ghi rõ lý do. Test `push_rejectsNonFastForward_withoutForcing` (Task 2); `pushRejected_stopsWithError` (Task 5).
- **Structured output của Claude** không phải JSON hợp lệ, rỗng, hoặc chứa `$(...)`, backtick hay xuống dòng: được coi như "không ghi gì", và văn bản vào PR nguyên văn, không lệnh nào bị chạy. Test `resolve_invalidJson_treatedAsNoStatus` (Task 3); `finish_bodyWithShellMetacharacters_isLiteral` (Task 3).
- **Chạy lại trên branch đã có PR:** sửa PR cũ, không tạo PR thứ hai. `done` chuyển PR nháp sang ready; `stopped:*` chuyển PR ready về nháp. Test `finish_existingDraft_done_editsAndMarksReady` và `finish_existingReady_stopped_editsAndMarksDraft` (Task 3).

---

## Cấu trúc file

```
.github/workflows/execute-plan.yml            # workflow_dispatch: input, concurrency, 4 job vòng nối nhau
.github/workflows/execute-plan-iteration.yml  # workflow_call: một vòng = checkout → pre.sh → Claude → post.sh
.github/workflows/ci.yml                      # (sửa) thêm job plan-runner: test + shellcheck + actionlint
.github/plan-runner/prompt.md                 # mẫu prompt (envsubst)
.github/plan-runner/status-schema.json        # JSON schema cho structured output
.github/plan-runner/settings.json             # settings Claude Code: permissions.deny
.github/plan-runner/fixtures/smoke-plan.md    # plan mẫu 2 task để thử thật sau khi merge
.claude/rules/context7.md                     # bản sao rule của người dùng
.gitignore                                    # (sửa) thêm .claude/worktrees/
scripts/sdd-ledger.sh                         # import|export ledger giữa .superpowers/sdd và .superpowers/ledger
scripts/plan-run/lib.sh                       # hàm dùng chung: slug, đường dẫn, đếm task, git của workflow, push
scripts/plan-run/checkout-branch.sh           # checkout branch có sẵn hoặc tạo từ base
scripts/plan-run/checkpoint.sh                # dọn working tree, ghi chú ledger, export, commit
scripts/plan-run/resolve-status.sh            # bảng trạng thái (spec 5.7)
scripts/plan-run/finish.sh                    # xoá ledger khi done, tạo/sửa PR
scripts/plan-run/render-prompt.sh             # dựng prompt từ mẫu
scripts/plan-run/claude-args.sh               # dựng claude_args, cấu hình MCP Context7 nếu có key
scripts/plan-run/pre.sh                       # phần đầu của một vòng
scripts/plan-run/post.sh                      # phần cuối của một vòng
scripts/plan-run/tests/{testlib.sh,run.sh,fake-gh,test-*.sh}
README.md                                     # (sửa) mục "Chạy plan trên GitHub Actions"
```

---

### Task 1: Ledger trong branch

**Files:**
- Create: `scripts/plan-run/lib.sh`, `scripts/sdd-ledger.sh`
- Test: `scripts/plan-run/tests/testlib.sh`, `scripts/plan-run/tests/run.sh`, `scripts/plan-run/tests/test-sdd-ledger.sh`, `scripts/plan-run/tests/test-progress.sh`

**Interfaces:**
- Produces:
  - `lib.sh` (dùng bằng `source`):
    - `die MSG`: in ra stderr và `exit 1`;
    - `plan_slug PLAN` → `<slug>`;
    - `work_dir PLAN` → `.superpowers/sdd/<slug>`;
    - `ledger_dir PLAN` → `.superpowers/ledger/<slug>`;
    - `count_total PLAN` → số nguyên;
    - `count_complete PLAN` → số nguyên, đọc `$(work_dir PLAN)/progress.md`, trả 0 nếu chưa có file;
    - `wf_git ARGS...`: chạy `git -c user.name='github-actions[bot]' -c user.email='41898282+github-actions[bot]@users.noreply.github.com' ARGS...`.
  - `scripts/sdd-ledger.sh import [--force] PLAN`:
    - tạo `.superpowers/sdd/.gitignore` với nội dung `*` nếu chưa có;
    - nếu có bản commit thì chép bản commit vào bản làm việc;
    - từ chối (exit 1) khi `progress.md` của bản làm việc đã có và khác bản commit, trừ khi truyền `--force`.
  - `scripts/sdd-ledger.sh export PLAN`:
    - thay bản commit bằng bản làm việc, bỏ `*.diff`;
    - stage bằng `git add -f -A -- <ledger_dir>`;
    - nếu chưa có `progress.md` thì không làm gì và exit 0.
  - `testlib.sh`:
    - `assert_eq EXPECTED ACTUAL [MSG]`, `assert_contains TEXT NEEDLE`, `assert_not_contains TEXT NEEDLE`, `assert_file PATH`, `assert_no_file PATH`;
    - `new_origin`: tạo repo bare và một clone có commit đầu trên `main` đã push. Hàm đặt `ORIGIN` và `WORK`, rồi `cd "$WORK"`;
    - `read_output KEY FILE`: đọc được cả dạng `key=value` lẫn `key<<DELIM`;
    - `run_tests`: chạy từng hàm `test_*` trong một subshell, mỗi test trong thư mục tạm riêng.

- [ ] **Step 1: Viết test thất bại.**

```bash
# test-sdd-ledger.sh — plan "docs/plan.md", slug "plan"
test_import_createsIgnoreFileWhenMissing      # không có ledger → sau import: cat .superpowers/sdd/.gitignore == "*"
test_import_copiesLedgerIntoWorkspace         # .superpowers/ledger/plan/{progress.md,plan-path} → có ở .superpowers/sdd/plan/
test_import_refusesToOverwriteDifferentLocalLedger_withoutForce
    # progress.md ở hai nơi khác nhau → exit ≠ 0, bản làm việc giữ nguyên; --force → bị ghi đè
test_import_sameContent_isNoop                # giống nhau → exit 0
test_export_copiesWorkspaceExceptDiffs_andStagesThem
    # sdd/plan/{progress.md,task-1-brief.md,review-a..b.diff} →
    # git diff --cached --name-only == ledger/plan/progress.md, ledger/plan/task-1-brief.md (không có .diff)
test_export_removesFilesGoneFromWorkspace     # ledger/plan/old.md đã commit, workspace không có → staged deletion
test_export_withoutWorkspaceLedger_doesNothing  # exit 0, git diff --cached rỗng

# test-progress.sh
test_countTotal_countsTaskHeadings
    # "### Task 1:", "### Task 2:", "### Task 10:", "## Task 3:", "#### Task 4:" → 3
test_countComplete_countsDistinctCompletedTasks
    # "- Task 1: complete (a)", "- Task 1: complete (b)", "- Task 2: implementer DONE", "- Task 3: complete" → 2
test_countComplete_missingLedger_isZero
```

  Trong mọi test, repo thử phải có `.gitignore` gốc chứa `.superpowers/`, giống repo thật, để kiểm chứng rằng `-f` là bắt buộc.
- [ ] **Step 2: Chạy** `bash scripts/plan-run/tests/run.sh`. Expected: FAIL, vì `lib.sh` và `sdd-ledger.sh` chưa có.
- [ ] **Step 3: Cài đặt `lib.sh` và `sdd-ledger.sh`** theo Interfaces. Export dùng `tar -C <work> --exclude='*.diff' -cf - . | tar -C <ledger> -xf -` sau khi đã xoá và tạo lại thư mục ledger.
- [ ] **Step 4: Chạy lại test và shellcheck** (lệnh ở Global Constraints). Expected: mọi test PASS, shellcheck không in gì.
- [ ] **Step 5: Commit:** `feat(plan-run): keep the SDD ledger in the branch`

---

### Task 2: Thao tác git của một vòng

**Files:**
- Create: `scripts/plan-run/checkout-branch.sh`, `scripts/plan-run/checkpoint.sh`
- Modify: `scripts/plan-run/lib.sh`
- Test: `scripts/plan-run/tests/test-branch.sh`

**Interfaces:**
- Consumes: `lib.sh` và `sdd-ledger.sh export` (Task 1).
- Produces:
  - `checkout-branch.sh PLAN BRANCH BASE`:
    - in ra `created` hoặc `existing`;
    - ref nguồn `SRC` là `origin/BRANCH` nếu có `refs/remotes/origin/BRANCH`, nếu không thì là `origin/BASE`;
    - kiểm tra plan **trước** khi checkout bằng `git cat-file -e "SRC:PLAN"`, để một đường dẫn plan sai không tạo ra branch;
    - sau đó chạy `git checkout -B BRANCH SRC`;
    - exit 1 kèm thông báo, **không đổi HEAD và không tạo branch**, khi: BRANCH rỗng; `git check-ref-format --branch` từ chối BRANCH; BRANCH bằng BASE; BRANCH là `main`; không có `origin/BASE`; hoặc PLAN không có trong SRC.
  - `checkpoint.sh PLAN BRANCH ITERATION CLAUDE_OUTCOME`:
    - nếu HEAD không ở BRANCH thì `git checkout -f BRANCH`;
    - nếu `git status --porcelain` khác rỗng: chạy `git reset --hard -q HEAD` và `git clean -fdq` (**không** `-x`), rồi thêm dòng ghi chú (Global Constraints) vào `progress.md` nếu file đó có;
    - chạy `sdd-ledger.sh export PLAN`; nếu có gì được stage thì `wf_git commit -m "chore(sdd): ledger checkpoint (vòng ITERATION)"`;
    - in ra `discarded=yes|no` và `committed=yes|no`.
  - `lib.sh` thêm `push_branch BRANCH`:
    - URL đích là `$PLAN_RUN_PUSH_URL` nếu có; nếu không thì `https://x-access-token:${PLAN_RUNNER_TOKEN}@${GITHUB_SERVER_URL#https://}/${GITHUB_REPOSITORY}.git`, trong đó `GITHUB_SERVER_URL` mặc định là `https://github.com`;
    - chạy `git push -q "$url" "HEAD:refs/heads/$BRANCH"`, không force;
    - trả mã khác 0 nếu bị từ chối.

- [ ] **Step 1: Viết test thất bại.**

```bash
test_checkout_newBranch_createdFromBase       # in "created"; HEAD == origin/main; nhánh hiện tại == BRANCH
test_checkout_existingRemoteBranch_isCheckedOut  # origin có BRANCH đi trước main 1 commit → "existing"; HEAD == commit đó
test_checkout_refusesBaseAndMain              # BRANCH=main → exit≠0; BRANCH=dev BASE=dev → exit≠0
test_checkout_missingPlan_fails
    # PLAN không có trên branch → exit≠0, stderr chứa đường dẫn plan; HEAD không đổi; không có refs/heads/BRANCH
test_checkpoint_discardsWipAndNotesLedger
    # sửa 1 file tracked + thêm wip.txt; có .superpowers/sdd/plan/progress.md →
    # "discarded=yes"; git status --porcelain rỗng; dòng cuối progress.md khớp
    # '^- [0-9TZ:-]+: vòng 1 kết thúc \(claude: failure\); thay đổi chưa commit đã bị bỏ$';
    # git log -1 --format=%s == "chore(sdd): ledger checkpoint (vòng 1)";
    # git show HEAD:.superpowers/ledger/plan/progress.md chứa dòng ghi chú
test_checkpoint_returnsToBranchWhenClaudeLeftIt  # git checkout -b other → sau checkpoint nhánh hiện tại == BRANCH
test_checkpoint_nothingChanged_makesNoCommit  # chạy 2 lần; lần 2 in "committed=no", HEAD không đổi
test_checkpoint_keepsIgnoredWorkspace         # .superpowers/sdd/plan/task-1-brief.md vẫn còn sau checkpoint
test_push_fastForwards                        # PLAN_RUN_PUSH_URL=$ORIGIN → origin BRANCH == HEAD
test_push_rejectsNonFastForward_withoutForcing
    # một clone khác push thêm commit lên BRANCH → push_branch trả ≠0; ref BRANCH trên origin không đổi
```
- [ ] **Step 2: Chạy** `bash scripts/plan-run/tests/run.sh`. Expected: các test mới FAIL.
- [ ] **Step 3: Cài đặt** `checkout-branch.sh`, `checkpoint.sh` và `push_branch` theo Interfaces.
- [ ] **Step 4: Chạy lại test và shellcheck.** Expected: mọi test PASS, shellcheck không in gì.
- [ ] **Step 5: Commit:** `feat(plan-run): check out the plan branch and save each iteration`

---

### Task 3: Kết luận một vòng: trạng thái và PR

**Files:**
- Create: `scripts/plan-run/resolve-status.sh`, `scripts/plan-run/finish.sh`
- Test: `scripts/plan-run/tests/test-resolve-status.sh`, `scripts/plan-run/tests/test-finish.sh`, `scripts/plan-run/tests/fake-gh`

**Interfaces:**
- Consumes: `lib.sh` gồm `push_branch`, `ledger_dir`, `plan_slug`, `wf_git` (Task 1–2).
- Produces:
  - `resolve-status.sh`:
    - chỉ đọc biến môi trường: `CLAUDE_OUTCOME` (`success|failure|cancelled|skipped` hoặc rỗng), `CLAUDE_OUTPUT` (JSON `{status, reason, pr_body}` hoặc rỗng), `BEFORE`, `AFTER`, `TOTAL`, `ITERATION`, `MAX_ITERATIONS`;
    - in đúng hai dòng: `status=<trạng thái>` và `reason=<một dòng>`. Ký tự xuống dòng trong reason được thay bằng dấu cách.
  - `finish.sh`:
    - đọc biến môi trường: `STATUS`, `REASON`, `PR_BODY`, `PLAN`, `BRANCH`, `BASE`, `ITERATION`, `SUPERPOWERS_VERSION`, `RUN_URL`, `GITHUB_REPOSITORY`, `GH_TOKEN`, cùng các biến mà `push_branch` dùng;
    - in ra `pr=<số>` hoặc `pr=none`.
  - `fake-gh` (dùng trong test):
    - ghi mỗi lần gọi thành một dòng `"$*"` vào `$FAKE_GH_LOG`;
    - với `pr list`, in `$FAKE_GH_PR_LIST` (mặc định `[]`);
    - với `pr create`, in `https://github.com/o/r/pull/42`.

Thuật toán của `resolve-status.sh`:

```
if CLAUDE_OUTCOME in ("", "skipped"):        stopped:error        "Claude không chạy vì một bước chuẩn bị bị lỗi"
s = jq -r '.status // empty' <<< CLAUDE_OUTPUT   (JSON hỏng → s rỗng)
if s == "blocked":                           stopped:blocked      .reason, hoặc "Claude báo bị chặn" nếu rỗng
if s == "done" and AFTER == TOTAL:           done                 "Xong TOTAL/TOTAL task"
if AFTER > BEFORE:
    if ITERATION >= MAX_ITERATIONS:          stopped:cap          "Đã chạy hết MAX_ITERATIONS vòng; còn (TOTAL-AFTER)/TOTAL task"
    else:                                    continue             "Xong AFTER/TOTAL task"
else:                                        stopped:no-progress  "Vòng ITERATION không hoàn thành thêm task nào (claude: CLAUDE_OUTCOME)"
```

Thuật toán của `finish.sh`:
1. `STATUS == continue` thì in `pr=none` và thoát, không gọi gh.
2. Nếu `git rev-list --count origin/BASE..HEAD` bằng 0 thì in `pr=none` và thoát, không gọi gh.
3. Nếu `STATUS == done` và ledger đang được git theo dõi: chạy `git rm -r -q` cho ledger, `wf_git commit -m "chore(sdd): remove execution ledger"`, rồi `push_branch`.
4. Tiêu đề PR là dòng `# ` đầu tiên của plan, bỏ `# ` ở đầu và bỏ hậu tố ` Implementation Plan`.
5. Nội dung PR được ghi vào một file tạm (`printf '%s'`, không qua `eval` hay heredoc mở):
   - Với `stopped:*`, mở đầu bằng:
     ```
     > **Dừng (<STATUS>):** <REASON>
     > Vòng <ITERATION> · [lần chạy](<RUN_URL>) · làm tiếp: chạy lại workflow "Execute plan" với `branch=<BRANCH>`.
     ```
   - Tiếp theo là `PR_BODY`. Nếu `PR_BODY` rỗng thì thay bằng `Claude không soạn nội dung PR. Tiến độ xem ở .superpowers/ledger/<slug>/progress.md.`
   - Cuối cùng là chân trang: `---`, rồi `Plan: \`<PLAN>\` · superpowers <SUPERPOWERS_VERSION> · [lần chạy](<RUN_URL>)`, rồi `🤖 Generated with [Claude Code](https://claude.com/claude-code)`.
6. Tìm PR đang mở: `gh pr list --repo R --head BRANCH --base BASE --state open --json number,isDraft`.
   - Chưa có: `gh pr create --repo R --base BASE --head BRANCH --title T --body-file F`, thêm `--draft` nếu trạng thái là `stopped:*`.
   - Đã có: `gh pr edit N --repo R --body-file F`. Sau đó, nếu `done` và PR đang nháp thì `gh pr ready N --repo R`; nếu `stopped:*` và PR không nháp thì `gh pr ready N --repo R --undo`.

- [ ] **Step 1: Viết test thất bại.**

```bash
# test-resolve-status.sh — mỗi dòng: biến vào → status
test_resolve_skipped_isError                  # OUTCOME=skipped → stopped:error
test_resolve_blocked_usesClaudeReason         # {"status":"blocked","reason":"thiếu\nspec"} → stopped:blocked, reason="thiếu spec"
test_resolve_doneAndAllComplete_isDone        # done, AFTER=TOTAL=3 → done
test_resolve_doneButTasksMissing_isJudgedByProgress  # done, BEFORE=1 AFTER=2 TOTAL=3, ITER=1 MAX=4 → continue
test_resolve_progress_continues               # không output, BEFORE=0 AFTER=2 → continue, reason "Xong 2/5 task"
test_resolve_progressOnLastIteration_isCap    # ITER=4 MAX=4, AFTER>BEFORE → stopped:cap, reason chứa "còn 1/5 task"
test_resolve_noProgress_stops                 # OUTCOME=failure, AFTER==BEFORE → stopped:no-progress, reason chứa "claude: failure"
test_resolve_invalidJson_treatedAsNoStatus    # CLAUDE_OUTPUT='{oops' , AFTER>BEFORE → continue (không lỗi jq)

# test-finish.sh — PATH có fake-gh (tên "gh"), PLAN_RUN_PUSH_URL=$ORIGIN,
# plan "docs/plan.md" có dòng đầu "# Thử runner Implementation Plan"
test_finish_continue_doesNothing              # pr=none; FAKE_GH_LOG rỗng
test_finish_noCommitsAhead_opensNoPr          # branch == origin/main → pr=none; log rỗng
test_finish_done_removesLedgerAndOpensReadyPr
    # HEAD %s == "chore(sdd): remove execution ledger"; git ls-tree HEAD không có .superpowers/ledger/plan;
    # origin BRANCH == HEAD; log có "pr create" + "--title Thử runner", không có "--draft"; pr=42;
    # file body chứa PR_BODY, "superpowers 7.0.2", RUN_URL
test_finish_stopped_opensDraftWithReasonFirst
    # dòng 1 body == "> **Dừng (stopped:blocked):** thiếu spec"; log có "--draft"; ledger còn trong HEAD
test_finish_existingDraft_done_editsAndMarksReady   # FAKE_GH_PR_LIST='[{"number":7,"isDraft":true}]' → "pr edit 7", "pr ready 7", không "pr create"
test_finish_existingReady_stopped_editsAndMarksDraft  # '[{"number":7,"isDraft":false}]', stopped:no-progress → "pr ready 7 --repo … --undo"
test_finish_bodyWithShellMetacharacters_isLiteral
    # PR_BODY='$(touch pwned) `touch pwned2`' → body chứa nguyên văn chuỗi đó; không có file pwned, pwned2
test_finish_emptyPrBody_usesFallback          # body chứa ".superpowers/ledger/plan/progress.md"
```

  Để test đọc được file body, `fake-gh` khi nhận `--body-file F` thì chép F sang `$FAKE_GH_LOG.body`.
- [ ] **Step 2: Chạy** `bash scripts/plan-run/tests/run.sh`. Expected: các test mới FAIL.
- [ ] **Step 3: Cài đặt** `resolve-status.sh` và `finish.sh` theo hai thuật toán trên.
- [ ] **Step 4: Chạy lại test và shellcheck.** Expected: mọi test PASS, shellcheck không in gì.
- [ ] **Step 5: Commit:** `feat(plan-run): decide each iteration's outcome and open the pull request`

---

### Task 4: Đầu vào cho Claude: prompt, schema, settings, args

**Files:**
- Create: `.github/plan-runner/prompt.md`, `.github/plan-runner/status-schema.json`, `.github/plan-runner/settings.json`, `scripts/plan-run/render-prompt.sh`, `scripts/plan-run/claude-args.sh`
- Test: `scripts/plan-run/tests/test-claude-inputs.sh`

**Interfaces:**
- Produces:
  - `render-prompt.sh TEMPLATE`:
    - đọc biến môi trường `PLAN`, `BRANCH`, `STOP_AFTER_EPOCH`;
    - tự tính `STOP_AFTER_UTC=$(date -u -d "@$STOP_AFTER_EPOCH" +%Y-%m-%dT%H:%M:%SZ)`;
    - chạy `envsubst '${PLAN} ${BRANCH} ${STOP_AFTER_EPOCH} ${STOP_AFTER_UTC}'` và in kết quả ra stdout.
  - `claude-args.sh TOOLS_DIR OUT_DIR`:
    - đọc `CONTEXT7_API_KEY` (có thể không có);
    - in `claude_args` trên một dòng;
    - khi có key: ghi `OUT_DIR/mcp-context7.json` với quyền `600` (dùng `jq -n` để chèn key) và thêm `--mcp-config OUT_DIR/mcp-context7.json`;
    - không in key ra stdout.
  - `status-schema.json`, chép nguyên văn:

```json
{"type":"object","properties":{"status":{"type":"string","enum":["done","continue","blocked"]},"reason":{"type":"string"},"pr_body":{"type":"string"}},"required":["status","reason"],"additionalProperties":false}
```

  - `settings.json`, chép nguyên văn:

```json
{"permissions":{"deny":["Bash(git push)","Bash(git push *)","Bash(gh pr *)","Bash(gh api *)","Bash(gh workflow *)"]}}
```

  - `prompt.md` viết bằng tiếng Việt và phải nói đủ các ý sau (spec 5.6). Câu chữ do người làm task tự viết:
    1. Đây là lần chạy tự động trên GitHub Actions và không ai trả lời. Plan là `${PLAN}`. Branch `${BRANCH}` đã được checkout, là branch tính năng mà người dùng đồng ý cho triển khai trên đó. Làm ngay trong working tree này: **không tạo worktree, không tạo hay checkout branch khác**.
    2. Thực thi plan bằng `superpowers:subagent-driven-development`. Nếu đã có ledger thì làm tiếp theo `resuming.md` của skill.
    3. Không push, không tạo hay sửa PR, không merge, không dùng `superpowers:finishing-a-development-branch`; workflow lo việc đó. Không sửa `.superpowers/ledger/`. Không commit `.superpowers/sdd/`.
    4. Không có người để hỏi. Thao tác phá huỷ hoặc nhạy cảm về bảo mật thì không làm và ghi ruling. Nếu plan không thể đi tiếp thì trả `blocked` kèm lý do.
    5. Bước nào cần con người (kiểm tra tay trên trình duyệt, xem giao diện) thì không giả kết quả. Ghi bước đó vào ledger dưới mục `Cần người kiểm tra`.
    6. Trước khi bắt đầu **một task mới của plan**, so `date +%s` với `${STOP_AFTER_EPOCH}` (tức `${STOP_AFTER_UTC}`). Nếu đã quá hạn thì không nhận task mới: cập nhật ledger và trả `continue`. Hạn này không chặn final review khi mọi task đã xong.
    7. Khi mọi task đã có dòng `complete` và final review của SDD đã xong, trả `done` cùng `pr_body` bằng tiếng Việt, gồm các mục: `## Tóm tắt` (theo từng task), `## Quyết định đã tự đưa ra` (các ruling kèm cái giá nếu sai), `## Cần người kiểm tra`, `## Finding để lại`.
    8. Câu trả lời cuối cùng là structured output gồm `status` (`done|continue|blocked`), `reason`, và `pr_body` (bắt buộc khi `done`).

- [ ] **Step 1: Viết test thất bại.**

```bash
test_render_substitutesValues
    # PLAN=docs/p.md BRANCH=feat/x STOP_AFTER_EPOCH=1800000000 → output chứa "docs/p.md", "feat/x",
    # "1800000000", "2027-01-15T08:00:00Z"; không còn chuỗi "${"
test_template_coversRequiredPoints
    # prompt.md chứa: "superpowers:subagent-driven-development", "resuming.md",
    # "superpowers:finishing-a-development-branch", ".superpowers/ledger/", ".superpowers/sdd/",
    # "Cần người kiểm tra", "${STOP_AFTER_EPOCH}", "worktree", "blocked", "continue", "done", "pr_body"
test_schema_isValidAndQuoteFree               # jq -e '.properties.status.enum == ["done","continue","blocked"]'; không có ký tự '
test_settings_deniesPushAndPrCommands         # jq: .permissions.deny chứa đủ 5 luật ở trên
test_args_withoutContext7
    # == "--model claude-sonnet-5-5 --permission-mode bypassPermissions --json-schema '$(jq -c . status-schema.json)'"
test_args_withContext7_writesPrivateMcpConfig
    # CONTEXT7_API_KEY=k-123 → output kết thúc bằng "--mcp-config $OUT/mcp-context7.json"; output không chứa "k-123";
    # stat -c %a == 600; jq: .mcpServers.context7.type=="http", .url=="https://mcp.context7.com/mcp",
    # .headers.Authorization=="Bearer k-123"
```
- [ ] **Step 2: Chạy** `bash scripts/plan-run/tests/run.sh`. Expected: các test mới FAIL.
- [ ] **Step 3: Viết** `prompt.md`, `status-schema.json`, `settings.json`, `render-prompt.sh`, `claude-args.sh` theo Interfaces.
- [ ] **Step 4: Chạy lại test và shellcheck.** Expected: mọi test PASS, shellcheck không in gì.
- [ ] **Step 5: Commit:** `feat(plan-run): prompt, output schema and permissions for the unattended run`

---

### Task 5: Hai đầu của một vòng: `pre.sh` và `post.sh`

**Files:**
- Create: `scripts/plan-run/pre.sh`, `scripts/plan-run/post.sh`
- Test: `scripts/plan-run/tests/test-iteration.sh`

**Interfaces:**
- Consumes: mọi script ở Task 1–4.
- Produces:
  - `pre.sh`:
    - chạy ở gốc repo cần làm việc;
    - đọc biến môi trường: `PLAN`, `BRANCH`, `BASE`, `STOP_AFTER_MINUTES`, `TOOLS` (thư mục chứa `scripts/`, `.github/plan-runner/` và có thể có `.claude/rules/`), `RUNNER_TEMP`, `GITHUB_OUTPUT`, `HOME`, `CONTEXT7_API_KEY` (có thể không có).
    - Các bước theo thứ tự:
      1. `checkout-branch.sh`;
      2. tính `total`; nếu bằng 0 thì `die "plan không có task nào: <PLAN>"`;
      3. `sdd-ledger.sh import` (không `--force`);
      4. tính `before`;
      5. chép `$TOOLS/.claude/rules/*.md` vào `$HOME/.claude/rules/`, nếu thư mục nguồn có;
      6. `STOP_AFTER_EPOCH = now + STOP_AFTER_MINUTES*60`;
      7. dựng prompt bằng `render-prompt.sh`;
      8. dựng args bằng `claude-args.sh "$TOOLS" "$RUNNER_TEMP/plan-run"`.
    - Ghi vào `GITHUB_OUTPUT`: `total`, `before`, `claude_args`, và `prompt` (dạng `prompt<<DELIM`, với `DELIM` ngẫu nhiên).
  - `post.sh`:
    - đọc biến môi trường: `PLAN`, `BRANCH`, `BASE`, `ITERATION`, `MAX_ITERATIONS`, `BEFORE`, `TOTAL` (rỗng thì coi là 0), `CLAUDE_OUTCOME`, `CLAUDE_OUTPUT`, `TOOLS`, `RUN_URL`, `GITHUB_OUTPUT`, `GITHUB_STEP_SUMMARY` (có thể không có), `GITHUB_REPOSITORY`, `GH_TOKEN`, các biến của `push_branch`, và `SUPERPOWERS_VERSION`. Nếu `SUPERPOWERS_VERSION` rỗng thì lấy thư mục có phiên bản lớn nhất trong `$HOME/.claude/plugins/cache/claude-plugins-official/superpowers/`; nếu cũng không có thì dùng `không rõ`.
    - Các bước theo thứ tự:
      1. Nếu không có `refs/heads/$BRANCH` (pre hỏng trước khi checkout): status `stopped:error`, bỏ qua bước 2–5.
      2. `checkpoint.sh PLAN BRANCH ITERATION CLAUDE_OUTCOME`.
      3. `push_branch`. Nếu push hỏng: status `stopped:error`, reason `push bị từ chối (branch trên remote đã đổi?)`, bỏ qua bước 4–5.
      4. Tính `after`, rồi chạy `resolve-status.sh`.
      5. Chạy `finish.sh` (truyền `PR_BODY=$(jq -r '.pr_body // empty')` lấy từ `CLAUDE_OUTPUT`; JSON hỏng thì để rỗng).
    - Ghi `status` và `reason` vào `GITHUB_OUTPUT`, và một dòng `status — reason` vào `GITHUB_STEP_SUMMARY` nếu biến này có. Luôn exit 0 khi đã ghi được output.

**Claude giả trong test.** Hàm `fake_claude TASK_N` chạy trong clone. Nó làm việc mà SDD thật làm, **trừ** việc tạo `.superpowers/sdd/.gitignore`:
- ghi `.superpowers/sdd/plan/plan-path`; tạo `progress.md` nếu chưa có, với dòng đầu `# SDD ledger — plan: docs/plan.md`; rồi **thêm** dòng `- Task N: complete (fake)`;
- tạo `src/task-N.txt`, rồi chạy `git add -A` và `git commit -m "feat: task N"`;
- tạo thêm `wip.txt` mà không commit.

Repo origin trong test **không có** `.gitignore` gốc và **không có** `scripts/plan-run`, để mô phỏng một branch tạo từ trước khi có runner. Plan `docs/plan.md` có 2 task. `TOOLS` trỏ tới gốc của repo thật đang được test.

- [ ] **Step 1: Viết test thất bại.**

```bash
test_firstIteration_onBranchPredatingRunner_continues
    # pre: output total=2, before=0; prompt chứa "docs/plan.md"; claude_args chứa "--model claude-sonnet-5-5"
    # fake_claude 1; post với CLAUDE_OUTCOME=success CLAUDE_OUTPUT='{"status":"continue","reason":"hết giờ"}'
    #   ITERATION=1 MAX_ITERATIONS=2 → status=continue
    # origin BRANCH: log %s == ["chore(sdd): ledger checkpoint (vòng 1)", "feat: task 1", …]
    # git show --name-only --format= <commit "feat: task 1"> không có dòng nào bắt đầu bằng ".superpowers/"
    # origin có .superpowers/ledger/plan/progress.md, dòng cuối là ghi chú "thay đổi chưa commit đã bị bỏ"
    # FAKE_GH_LOG rỗng
test_secondIteration_resumesAndFinishesWithReadyPr
    # tiếp nối test trên, nhưng dùng clone MỚI của origin (giống runner mới)
    # pre → before=1; .superpowers/sdd/plan/progress.md có sẵn từ import
    # fake_claude 2; post với '{"status":"done","reason":"xong","pr_body":"## Tóm tắt\n- ok"}' ITERATION=2
    # → status=done; origin HEAD %s == "chore(sdd): remove execution ledger"; log gh có "pr create" và không có "--draft"
test_iterationWithoutProgress_stopsWithDraftPr
    # sau vòng 1; vòng mới không gọi fake_claude; CLAUDE_OUTCOME=failure, CLAUDE_OUTPUT='' → status=stopped:no-progress;
    # log gh có "--draft"
test_lastIteration_withProgress_stopsAtCap    # MAX_ITERATIONS=1, fake_claude 1, status continue → stopped:cap; "--draft"
test_preFailure_reportsError
    # PLAN=docs/khong-co.md → pre exit≠0; post với CLAUDE_OUTCOME=skipped, BEFORE='' TOTAL='' → status=stopped:error;
    # log gh rỗng; origin không có BRANCH
test_pushRejected_stopsWithError
    # sau pre + fake_claude 1, một clone khác push lên BRANCH → post → status=stopped:error, reason chứa "push bị từ chối"
```

  Để test chạy được hai vòng liên tiếp, đặt sẵn một nhánh trên origin: chạy vòng 1 trong hàm dựng chung, rồi các test sau làm tiếp từ trạng thái đó.
- [ ] **Step 2: Chạy** `bash scripts/plan-run/tests/run.sh`. Expected: các test mới FAIL.
- [ ] **Step 3: Cài đặt** `pre.sh` và `post.sh` theo Interfaces.
- [ ] **Step 4: Chạy lại test và shellcheck.** Expected: mọi test PASS, shellcheck không in gì.
- [ ] **Step 5: Commit:** `feat(plan-run): prepare and close an iteration around the Claude run`

---

### Task 6: Workflow, rule, CI và tài liệu

**Files:**
- Create: `.github/workflows/execute-plan.yml`, `.github/workflows/execute-plan-iteration.yml`, `.claude/rules/context7.md`, `.github/plan-runner/fixtures/smoke-plan.md`
- Modify: `.gitignore`, `.github/workflows/ci.yml`, `README.md`

**Interfaces:**
- Consumes: `pre.sh` và `post.sh` với đúng tên biến và output ở Task 5; `settings.json` (Task 4).
- Produces:
  - `execute-plan-iteration.yml` (`on.workflow_call`):
    - input: `plan`, `branch`, `base` (string), `iteration`, `max_iterations`, `stop_after_minutes` (number);
    - secret dùng qua `secrets: inherit`;
    - output `status`, lấy từ `jobs.run.outputs.status`.
  - `execute-plan.yml`, với tên hiển thị `Execute plan`.

- [ ] **Step 1: Viết `execute-plan-iteration.yml`.** Job `run` chạy trên `ubuntu-latest`, với `timeout-minutes: 355`, `permissions: contents: read`, output `status: ${{ steps.post.outputs.status }}`. Các bước theo thứ tự:
  1. `actions/checkout@v7` với `fetch-depth: 0`, `token: ${{ secrets.PLAN_RUNNER_TOKEN }}`, `persist-credentials: false`, không đặt `ref` (để lấy ref của workflow).
  2. Chép công cụ: `tar -cf - scripts/sdd-ledger.sh scripts/plan-run .github/plan-runner .claude/rules | tar -C "$RUNNER_TEMP/plan-runner" -xf -` (tạo thư mục trước). Ghi `TOOLS=$RUNNER_TEMP/plan-runner` vào `$GITHUB_ENV`.
  3. `actions/setup-java@v6`, temurin 25, `cache: maven`.
  4. `id: pre`: `bash "$TOOLS/scripts/plan-run/pre.sh"`. Mọi input đưa vào qua `env:`; `CONTEXT7_API_KEY: ${{ secrets.CONTEXT7_API_KEY }}`.
  5. `id: claude`: `anthropics/claude-code-action@v1`, với `timeout-minutes: 330` và `continue-on-error: true`, `with:`
     - `prompt: ${{ steps.pre.outputs.prompt }}`, `claude_args: ${{ steps.pre.outputs.claude_args }}`;
     - `settings: ${{ runner.temp }}/plan-runner/.github/plan-runner/settings.json`;
     - `github_token: ${{ github.token }}`;
     - `claude_code_oauth_token: ${{ secrets.CLAUDE_CODE_OAUTH_TOKEN }}`, `anthropic_api_key: ${{ secrets.ANTHROPIC_API_KEY }}`;
     - `plugin_marketplaces` và `plugins` như ở Global Constraints.
  6. `id: post`, `if: always()`: `bash "$TOOLS/scripts/plan-run/post.sh"`, với `env:`
     - `CLAUDE_OUTCOME: ${{ steps.claude.outcome }}`, `CLAUDE_OUTPUT: ${{ steps.claude.outputs.structured_output }}`;
     - `BEFORE` và `TOTAL` lấy từ `steps.pre.outputs`;
     - `PLAN_RUNNER_TOKEN` và `GH_TOKEN` cùng là `${{ secrets.PLAN_RUNNER_TOKEN }}`;
     - `RUN_URL: ${{ github.server_url }}/${{ github.repository }}/actions/runs/${{ github.run_id }}`;
     - các input của vòng.
  7. `if: always() && startsWith(steps.post.outputs.status, 'stopped')`: in `::error::<status>: <reason>` (đưa vào qua `env:`) rồi `exit 1`.
- [ ] **Step 2: Viết `execute-plan.yml`.**
  - `on.workflow_dispatch` với các input như ở Global Constraints;
  - `permissions: contents: read` và `concurrency` như ở Global Constraints;
  - các job `iter-1` đến `iter-4` đều `uses: ./.github/workflows/execute-plan-iteration.yml`, với `secrets: inherit`, `iteration: <k>`, `max_iterations: ${{ fromJSON(inputs.max_iterations) }}`, cùng các input còn lại;
  - với `k ≥ 2`: `needs: iter-<k-1>` và `if: needs.iter-<k-1>.outputs.status == 'continue'`.
- [ ] **Step 3: Rule, `.gitignore` và plan mẫu.**
  - Chạy `mkdir -p .claude/rules && cp ~/.claude/rules/context7.md .claude/rules/context7.md`.
  - Thêm dòng `.claude/worktrees/` vào nhóm `# Local tooling` của `.gitignore`.
  - Viết `.github/plan-runner/fixtures/smoke-plan.md` theo định dạng plan của writing-plans: H1 là `# Thử runner Implementation Plan`, và dòng `**Spec:** không có — plan mẫu chỉ dùng để thử runner`. Plan có 2 task:
    - Task 1: `scripts/plan-run/smoke/greet.sh` in `Xin chào, thế giới`, kèm test `scripts/plan-run/smoke/greet-test.sh`;
    - Task 2: `greet.sh NAME` in `Xin chào, NAME`, kèm test.
- [ ] **Step 4: Thêm job `plan-runner` vào `ci.yml`**, chạy song song với `test`, gồm các bước:
  - `actions/checkout@v7`;
  - `bash scripts/plan-run/tests/run.sh`;
  - shellcheck (lệnh ở Global Constraints);
  - `docker run --rm -v "$PWD:/repo" -w /repo rhysd/actionlint:<tag>`. Ghim tag ổn định mới nhất trên Docker Hub.
- [ ] **Step 5: Thêm mục `## Chạy plan trên GitHub Actions` vào `README.md`.** Viết bằng tiếng Việt, ngắn gọn, gồm:
  - Thiết lập một lần:
    - một trong hai secret `CLAUDE_CODE_OAUTH_TOKEN` (dùng gói đăng ký, có thể bị ngắt khi chạm hạn mức) hoặc `ANTHROPIC_API_KEY` (trả theo token);
    - `PLAN_RUNNER_TOKEN`: PAT fine-grained cho riêng repo này, quyền Contents, Pull requests và Workflows ở mức read/write (Workflows cần để push commit sửa `.github/workflows/`);
    - tuỳ chọn `CONTEXT7_API_KEY`.
  - Cách chạy: `gh workflow run execute-plan.yml -f plan=docs/superpowers/plans/<file>.md -f branch=<branch>`.
  - Bảng các trạng thái và ý nghĩa.
  - Làm tiếp: chạy lại với cùng `branch`.
  - Chuyển qua lại giữa máy và CI bằng `scripts/sdd-ledger.sh export|import` (spec 5.10).
  - Chi phí: repo private nên phút Actions bị tính phí; plan cỡ 4a tốn khoảng 5,5 giờ.
- [ ] **Step 6: Kiểm tra.**
  - Chạy actionlint (lệnh ở Step 4) ở gốc repo. Expected: không có lỗi.
  - Chạy `bash scripts/plan-run/tests/run.sh` và shellcheck. Expected: mọi test PASS, shellcheck không in gì.
  - Chạy `git check-ignore -q .claude/worktrees/x && echo ignored`. Expected: `ignored`.
  - Chạy `git status --short .claude`. Expected: chỉ có `.claude/rules/context7.md`.
- [ ] **Step 7: Commit:** `ci: run superpowers plans on GitHub Actions and open a pull request`

---

## Nghiệm thu sau khi merge (người dùng làm)

Phần này không phải một task. Workflow `workflow_dispatch` chỉ chạy được khi file workflow đã nằm trên `main`, và việc chạy thật cần secret, tạo PR và tốn phút runner lẫn token. Executor liệt kê phần này trong báo cáo cuối để người dùng tự làm.

1. Merge PR của plan này vào `main`, rồi tạo các secret ở README.
2. **Lần A: dừng vì không tiến triển, có PR nháp.**
   - Chạy `gh workflow run execute-plan.yml -f plan=.github/plan-runner/fixtures/smoke-plan.md -f branch=plan-runner-smoke -f max_iterations=1 -f stop_after_minutes=0`.
   - Kỳ vọng:
     - `iter-1` đỏ với `stopped:no-progress`;
     - có PR nháp với dòng `> **Dừng (stopped:no-progress):** …`;
     - branch có `.superpowers/ledger/smoke-plan/progress.md` chứa bảng pre-flight.
3. **Lần B: làm tiếp, sang vòng 2, xong.**
   - Chạy lại cùng lệnh nhưng với `-f max_iterations=3 -f stop_after_minutes=5`.
   - Kỳ vọng:
     - `iter-1` báo `continue` sau khi xong ít nhất 1 task;
     - một vòng sau báo `done`;
     - PR chuyển sang ready, có đủ các mục ở Task 4 mục 7 và chân trang có phiên bản superpowers;
     - commit cuối là `chore(sdd): remove execution ledger`;
     - `ci.yml` chạy trên PR.
4. **Kiểm tra ledger không lẫn vào commit của task.**
   - Chạy `git fetch origin plan-runner-smoke && git log origin/main..origin/plan-runner-smoke --format='%h %s' --name-only`.
   - Kỳ vọng: chỉ các commit `chore(sdd): …` chạm tới `.superpowers/`.
5. Dọn dẹp: đóng PR và xoá branch `plan-runner-smoke`.
