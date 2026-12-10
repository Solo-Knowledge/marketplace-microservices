#!/usr/bin/env bash
# Tests for resolve-status.sh.
set -euo pipefail

# shellcheck disable=SC1091  # resolved at run time
source "$(dirname "${BASH_SOURCE[0]}")/testlib.sh"
RESOLVE_SH="$SCRIPTS_DIR/plan-run/resolve-status.sh"

# resolve ENV...: run resolve-status.sh with defaults overridden by the given VAR=value pairs
resolve() {
    env CLAUDE_OUTCOME=success CLAUDE_OUTPUT= BEFORE=0 AFTER=0 TOTAL=5 ITERATION=1 MAX_ITERATIONS=4 \
        "$@" bash "$RESOLVE_SH"
}

test_resolve_skipped_isError() {
    local out
    out="$(resolve CLAUDE_OUTCOME=skipped)"
    assert_contains "$out" "status=stopped:error"
}

test_resolve_blocked_usesClaudeReason() {
    local out
    out="$(resolve 'CLAUDE_OUTPUT={"status":"blocked","reason":"thiếu\nspec"}')"
    assert_eq "status=stopped:blocked
reason=thiếu spec" "$out"
}

test_resolve_doneAndAllComplete_isDone() {
    local out
    out="$(resolve 'CLAUDE_OUTPUT={"status":"done"}' BEFORE=1 AFTER=3 TOTAL=3)"
    assert_eq "status=done
reason=Xong 3/3 task" "$out"
}

test_resolve_doneButTasksMissing_isJudgedByProgress() {
    local out
    out="$(resolve 'CLAUDE_OUTPUT={"status":"done"}' BEFORE=1 AFTER=2 TOTAL=3)"
    assert_contains "$out" "status=continue"
}

test_resolve_progress_continues() {
    local out
    out="$(resolve AFTER=2)"
    assert_eq "status=continue
reason=Xong 2/5 task" "$out"
}

test_resolve_progressOnLastIteration_isCap() {
    local out
    out="$(resolve AFTER=4 ITERATION=4)"
    assert_contains "$out" "status=stopped:cap"
    assert_contains "$out" "còn 1/5 task"
}

test_resolve_noProgress_stops() {
    local out
    out="$(resolve CLAUDE_OUTCOME=failure BEFORE=2 AFTER=2)"
    assert_contains "$out" "status=stopped:no-progress"
    assert_contains "$out" "claude: failure"
}

test_resolve_invalidJson_treatedAsNoStatus() {
    local out
    out="$(resolve 'CLAUDE_OUTPUT={oops' AFTER=1)"
    assert_contains "$out" "status=continue"
}

run_tests
