#!/usr/bin/env bash
# End-to-end tests of pre.sh and post.sh with a fake Claude against a local bare origin.
# The origin has no root .gitignore and no scripts/plan-run, like a branch older than the runner.
set -euo pipefail

# shellcheck disable=SC1091  # resolved at run time
source "$(dirname "${BASH_SOURCE[0]}")/testlib.sh"
TOOLS="$(cd "$SCRIPTS_DIR/.." && pwd)"
PRE_SH="$TOOLS/scripts/plan-run/pre.sh"
POST_SH="$TOOLS/scripts/plan-run/post.sh"
BRANCH_NAME=feature/x

# setup: origin with docs/plan.md (2 tasks) on main, fake gh on PATH, env shared by pre and post
setup() {
    new_origin --no-gitignore
    ROOT="$(dirname "$ORIGIN")"
    mkdir -p docs "$ROOT/bin"
    printf '# Thử runner Implementation Plan\n\n### Task 1: a\n\n### Task 2: b\n' >docs/plan.md
    git add docs/plan.md
    git commit -q -m "plan"
    git push -q origin main
    ln -s "$TESTS_DIR/fake-gh" "$ROOT/bin/gh"
    export PATH="$ROOT/bin:$PATH"
    export FAKE_GH_LOG="$ROOT/gh.log"
    : >"$FAKE_GH_LOG"
    export HOME="$ROOT/home"
    mkdir -p "$HOME"
    export RUNNER_TEMP="$ROOT/runner-temp"
    mkdir -p "$RUNNER_TEMP"
    export PLAN_RUN_PUSH_URL="$ORIGIN"
    export PLAN=docs/plan.md BRANCH=$BRANCH_NAME BASE=main STOP_AFTER_MINUTES=270 TOOLS
    export MAX_ITERATIONS=2 RUN_URL=https://example.com/run/1 GITHUB_REPOSITORY=o/r GH_TOKEN=x
    export SUPERPOWERS_VERSION=7.0.2
    unset CONTEXT7_API_KEY
}

# fresh_clone: new runner, i.e. a clone of origin; cd's into it
fresh_clone() {
    local dir
    dir="$(mktemp -d "$ROOT/clone.XXXXXX")"
    git clone -q "$ORIGIN" "$dir" 2>/dev/null
    cd "$dir"
    git config user.name tester
    git config user.email tester@example.com
}

# run_pre: sets PRE_OUT to a fresh GITHUB_OUTPUT file
run_pre() {
    PRE_OUT="$(mktemp "$ROOT/pre-out.XXXXXX")"
    GITHUB_OUTPUT="$PRE_OUT" bash "$PRE_SH"
}

# run_post OUTCOME OUTPUT ITERATION: sets POST_OUT; BEFORE and TOTAL come from the pre output
run_post() {
    POST_OUT="$(mktemp "$ROOT/post-out.XXXXXX")"
    CLAUDE_OUTCOME="$1" CLAUDE_OUTPUT="$2" ITERATION="$3" \
        BEFORE="$(read_output before "$PRE_OUT")" TOTAL="$(read_output total "$PRE_OUT")" \
        GITHUB_OUTPUT="$POST_OUT" bash "$POST_SH"
}

# fake_claude N: what real SDD does, except creating .superpowers/sdd/.gitignore
fake_claude() {
    local n="$1" dir=.superpowers/sdd/plan
    mkdir -p "$dir" src
    echo docs/plan.md >"$dir/plan-path"
    [[ -f "$dir/progress.md" ]] || echo '# SDD ledger — plan: docs/plan.md' >"$dir/progress.md"
    echo "- Task $n: complete (fake)" >>"$dir/progress.md"
    echo "task $n" >"src/task-$n.txt"
    git add -A
    git commit -q -m "feat: task $n"
    echo scratch >wip.txt
}

# first_iteration: pre, fake claude on task 1, post (continue)
first_iteration() {
    setup
    fresh_clone
    run_pre
    fake_claude 1
    run_post success '{"status":"continue","reason":"hết giờ"}' 1
}

test_firstIteration_onBranchPredatingRunner_continues() {
    first_iteration
    assert_eq 2 "$(read_output total "$PRE_OUT")"
    assert_eq 0 "$(read_output before "$PRE_OUT")"
    assert_contains "$(read_output prompt "$PRE_OUT")" "docs/plan.md"
    assert_contains "$(read_output claude_args "$PRE_OUT")" "--model claude-sonnet-5-5"
    assert_eq continue "$(read_output status "$POST_OUT")"
    local log
    log="$(git --git-dir="$ORIGIN" log --format=%s "$BRANCH_NAME" | head -n2)"
    assert_eq $'chore(sdd): ledger checkpoint (vòng 1)\nfeat: task 1' "$log"
    local files
    files="$(git --git-dir="$ORIGIN" show --name-only --format= "$BRANCH_NAME~1")"
    assert_not_contains "$files" ".superpowers/"
    local ledger
    ledger="$(git --git-dir="$ORIGIN" show "$BRANCH_NAME:.superpowers/ledger/plan/progress.md")"
    assert_contains "$(tail -n1 <<<"$ledger")" "thay đổi chưa commit đã bị bỏ"
    assert_eq "" "$(cat "$FAKE_GH_LOG")"
}

test_secondIteration_resumesAndFinishesWithReadyPr() {
    first_iteration
    fresh_clone
    run_pre
    assert_eq 1 "$(read_output before "$PRE_OUT")"
    assert_file .superpowers/sdd/plan/progress.md
    fake_claude 2
    run_post success '{"status":"done","reason":"xong","pr_body":"## Tóm tắt\n- ok"}' 2
    assert_eq "done" "$(read_output status "$POST_OUT")"
    assert_eq "chore(sdd): remove execution ledger" "$(git --git-dir="$ORIGIN" log -1 --format=%s "$BRANCH_NAME")"
    local log
    log="$(cat "$FAKE_GH_LOG")"
    assert_contains "$log" "pr create"
    assert_not_contains "$log" "--draft"
}

test_iterationWithoutProgress_stopsWithDraftPr() {
    first_iteration
    fresh_clone
    run_pre
    run_post failure '' 2
    assert_eq stopped:no-progress "$(read_output status "$POST_OUT")"
    assert_contains "$(cat "$FAKE_GH_LOG")" "--draft"
}

test_workingLedgerDeleted_stopsWithErrorAndPushes() {
    first_iteration
    fresh_clone
    run_pre
    fake_claude 2
    # What SDD's final step does: rm -rf <workspace>
    rm -rf .superpowers/sdd/plan
    run_post success '{"status":"done","reason":"xong","pr_body":"x"}' 2
    assert_eq stopped:error "$(read_output status "$POST_OUT")"
    assert_contains "$(read_output reason "$POST_OUT")" "xoá ledger đang làm việc"
    assert_eq "feat: task 2" "$(git --git-dir="$ORIGIN" log -1 --format=%s "$BRANCH_NAME")"
}

test_workingLedgerDeletedOnFirstIteration_doneStillStopsWithError() {
    setup
    fresh_clone
    run_pre
    fake_claude 1
    rm -rf .superpowers/sdd/plan
    run_post success '{"status":"done","reason":"xong","pr_body":"x"}' 1
    assert_eq stopped:error "$(read_output status "$POST_OUT")"
}

test_lastIteration_withProgress_stopsAtCap() {
    setup
    fresh_clone
    run_pre
    fake_claude 1
    MAX_ITERATIONS=1 run_post success '{"status":"continue","reason":"x"}' 1
    assert_eq stopped:cap "$(read_output status "$POST_OUT")"
    assert_contains "$(cat "$FAKE_GH_LOG")" "--draft"
}

test_preFailure_reportsError() {
    setup
    fresh_clone
    if PLAN=docs/khong-co.md run_pre 2>/dev/null; then
        return 1
    fi
    PLAN=docs/khong-co.md BEFORE='' TOTAL='' run_post_raw
    assert_eq stopped:error "$(read_output status "$POST_OUT")"
    assert_eq "" "$(cat "$FAKE_GH_LOG")"
    assert_eq "" "$(git --git-dir="$ORIGIN" branch --list "$BRANCH_NAME")"
}

test_stopAfterMinutes_mustBeBelowHardTimeout() {
    setup
    fresh_clone
    local v
    for v in 330 -1 abc ""; do
        if STOP_AFTER_MINUTES="$v" run_pre 2>/dev/null; then
            echo "pre.sh accepted stop_after_minutes=[$v]" >&2
            return 1
        fi
    done
    STOP_AFTER_MINUTES=329 run_pre
    STOP_AFTER_MINUTES=0 run_pre
}

# run_post_raw: post after a failed pre, so there are no pre outputs
run_post_raw() {
    POST_OUT="$(mktemp "$ROOT/post-out.XXXXXX")"
    CLAUDE_OUTCOME=skipped CLAUDE_OUTPUT='' ITERATION=1 GITHUB_OUTPUT="$POST_OUT" bash "$POST_SH"
}

test_pushRejected_stopsWithError() {
    setup
    fresh_clone
    run_pre
    fake_claude 1
    local mine="$PWD"
    fresh_clone
    echo other >other.txt
    git add other.txt
    git commit -q -m other
    git push -q origin "HEAD:refs/heads/$BRANCH_NAME"
    cd "$mine"
    run_post success '{"status":"continue","reason":"x"}' 1
    assert_eq stopped:error "$(read_output status "$POST_OUT")"
    assert_contains "$(read_output reason "$POST_OUT")" "push bị từ chối"
}

test_doneWithPrFailure_setsPrFailedAndKeepsLedger() {
    first_iteration
    fresh_clone
    run_pre
    fake_claude 2
    FAKE_GH_FAIL_CREATE=1 run_post success '{"status":"done","reason":"xong","pr_body":"x"}' 2
    assert_eq "done" "$(read_output status "$POST_OUT")"
    assert_eq "true" "$(read_output pr_failed "$POST_OUT")"
    assert_contains "$(read_output reason "$POST_OUT")" "không tạo/cập nhật được PR"
    assert_contains "$(git --git-dir="$ORIGIN" ls-tree -r --name-only "$BRANCH_NAME")" ".superpowers/ledger/plan/progress.md"
}

test_prOk_prFailedFalse() {
    first_iteration
    assert_eq "false" "$(read_output pr_failed "$POST_OUT")"
}

test_unresolvableStatus_stillReportsError() {
    setup
    fresh_clone
    run_pre
    fake_claude 1
    POST_OUT="$(mktemp "$ROOT/post-out.XXXXXX")"
    CLAUDE_OUTCOME=success CLAUDE_OUTPUT='{"status":"continue"}' ITERATION=1 MAX_ITERATIONS=2 \
        BEFORE='a b' TOTAL=2 GITHUB_OUTPUT="$POST_OUT" bash "$POST_SH"
    assert_eq "stopped:error" "$(read_output status "$POST_OUT")"
    assert_contains "$(read_output reason "$POST_OUT")" "không xác định được"
}

run_tests
