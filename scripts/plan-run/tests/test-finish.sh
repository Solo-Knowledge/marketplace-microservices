#!/usr/bin/env bash
# Tests for finish.sh. Plan is docs/plan.md (slug "plan"); gh is replaced by fake-gh.
set -euo pipefail

# shellcheck disable=SC1091  # resolved at run time
source "$(dirname "${BASH_SOURCE[0]}")/testlib.sh"
FINISH_SH="$SCRIPTS_DIR/plan-run/finish.sh"

# setup: origin with the plan on main, fake gh on PATH, branch feature/x one ledger commit ahead
setup() {
    new_origin
    mkdir -p docs
    printf '# Thử runner Implementation Plan\n\n### Task 1: a\n' >docs/plan.md
    git add docs/plan.md
    git commit -q -m "plan"
    git push -q origin main
    git checkout -q -b feature/x
    git push -q origin feature/x
    mkdir -p .superpowers/ledger/plan bin
    echo "- Task 1: complete (abc)" >.superpowers/ledger/plan/progress.md
    git add -f .superpowers/ledger/plan
    git commit -q -m "chore(sdd): ledger checkpoint (vòng 1)"
    git fetch -q origin
    ln -s "$TESTS_DIR/fake-gh" bin/gh
    export PATH="$PWD/bin:$PATH"
    export FAKE_GH_LOG="$PWD/gh.log"
    : >"$FAKE_GH_LOG"
    export PLAN_RUN_PUSH_URL="$ORIGIN"
    export PLAN=docs/plan.md BRANCH=feature/x BASE=main ITERATION=1 SUPERPOWERS_VERSION=7.0.2
    export RUN_URL=https://example.com/run/1 GITHUB_REPOSITORY=o/r GH_TOKEN=x
    export STATUS="done" REASON="Xong 1/1 task" PR_BODY="Nội dung PR"
}

test_finish_continue_doesNothing() {
    setup
    local out
    out="$(STATUS="continue" bash "$FINISH_SH")"
    assert_eq "pr=none" "$out"
    assert_eq "" "$(cat "$FAKE_GH_LOG")"
}

test_finish_noCommitsAhead_opensNoPr() {
    setup
    git reset -q --hard origin/main
    local out
    out="$(bash "$FINISH_SH")"
    assert_eq "pr=none" "$out"
    assert_eq "" "$(cat "$FAKE_GH_LOG")"
}

test_finish_done_removesLedgerAndOpensReadyPr() {
    setup
    local out log body
    out="$(bash "$FINISH_SH")"
    assert_eq "pr=42" "$out"
    assert_eq "chore(sdd): remove execution ledger" "$(git log -1 --format=%s)"
    assert_eq "" "$(git ls-tree -r --name-only HEAD .superpowers/ledger/plan)"
    assert_eq "$(git rev-parse HEAD)" "$(git --git-dir="$ORIGIN" rev-parse feature/x)"
    log="$(cat "$FAKE_GH_LOG")"
    assert_contains "$log" "pr create"
    assert_contains "$log" "--title Thử runner"
    assert_not_contains "$log" "--title Thử runner Implementation"
    assert_not_contains "$log" "--draft"
    body="$(cat "$FAKE_GH_LOG.body")"
    assert_contains "$body" "Nội dung PR"
    assert_contains "$body" "superpowers 7.0.2"
    assert_contains "$body" "https://example.com/run/1"
}

test_finish_stopped_opensDraftWithReasonFirst() {
    setup
    local out
    out="$(STATUS=stopped:blocked REASON="thiếu spec" bash "$FINISH_SH")"
    assert_eq "pr=42" "$out"
    assert_eq "> **Dừng (stopped:blocked):** thiếu spec" "$(head -n1 "$FAKE_GH_LOG.body")"
    assert_contains "$(cat "$FAKE_GH_LOG")" "--draft"
    assert_eq ".superpowers/ledger/plan/progress.md" "$(git ls-tree -r --name-only HEAD .superpowers/ledger/plan)"
}

test_finish_existingDraft_done_editsAndMarksReady() {
    setup
    local log
    FAKE_GH_PR_LIST='[{"number":7,"isDraft":true}]' bash "$FINISH_SH" >/dev/null
    log="$(cat "$FAKE_GH_LOG")"
    assert_contains "$log" "pr edit 7"
    assert_contains "$log" "pr ready 7"
    assert_not_contains "$log" "pr create"
}

test_finish_existingReady_stopped_editsAndMarksDraft() {
    setup
    local log
    FAKE_GH_PR_LIST='[{"number":7,"isDraft":false}]' STATUS=stopped:no-progress \
        bash "$FINISH_SH" >/dev/null
    log="$(cat "$FAKE_GH_LOG")"
    assert_contains "$log" "pr edit 7"
    assert_contains "$log" "pr ready 7 --repo o/r --undo"
}

test_finish_bodyWithShellMetacharacters_isLiteral() {
    setup
    # shellcheck disable=SC2016  # literal metacharacters are the point
    local evil='$(touch pwned) `touch pwned2`'
    PR_BODY="$evil" bash "$FINISH_SH" >/dev/null
    assert_contains "$(cat "$FAKE_GH_LOG.body")" "$evil"
    assert_no_file pwned
    assert_no_file pwned2
}

test_finish_emptyPrBody_stopped_pointsAtLedger() {
    setup
    PR_BODY="" STATUS=stopped:blocked bash "$FINISH_SH" >/dev/null
    assert_contains "$(cat "$FAKE_GH_LOG.body")" ".superpowers/ledger/plan/progress.md"
}

test_finish_emptyPrBody_done_embedsLedger() {
    setup
    PR_BODY="" bash "$FINISH_SH" >/dev/null
    local body
    body="$(cat "$FAKE_GH_LOG.body")"
    assert_contains "$body" "<details><summary>Ledger</summary>"
    assert_contains "$body" "- Task 1: complete (abc)"
    assert_contains "$body" "</details>"
}

test_finish_planWithoutH1_usesSlugAsTitle() {
    setup
    printf '### Task 1: a\n' >docs/plan.md
    git add docs/plan.md
    git commit -q -m "no h1"
    git fetch -q origin
    bash "$FINISH_SH" >/dev/null
    assert_contains "$(cat "$FAKE_GH_LOG")" "--title plan "
}

test_finish_done_ghFails_keepsLedger() {
    setup
    if FAKE_GH_FAIL_CREATE=1 bash "$FINISH_SH" >/dev/null 2>&1; then
        echo "finish.sh should have failed" >&2
        return 1
    fi
    assert_eq ".superpowers/ledger/plan/progress.md" "$(git ls-tree -r --name-only HEAD .superpowers/ledger/plan)"
}

run_tests
