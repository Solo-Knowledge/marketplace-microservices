#!/usr/bin/env bash
# Tests for scripts/sdd-ledger.sh. Plan is docs/plan.md, so the slug is "plan".
set -euo pipefail

# shellcheck disable=SC1091  # resolved at run time
source "$(dirname "${BASH_SOURCE[0]}")/testlib.sh"
LEDGER_SH="$SCRIPTS_DIR/sdd-ledger.sh"

# commit_ledger: commit .superpowers/ledger/plan/{progress.md,plan-path} on main
commit_ledger() {
    mkdir -p .superpowers/ledger/plan
    echo "- Task 1: complete (abc)" >.superpowers/ledger/plan/progress.md
    echo "docs/plan.md" >.superpowers/ledger/plan/plan-path
    git add -f -A -- .superpowers/ledger/plan
    git commit -q -m "ledger"
}

test_import_createsIgnoreFileWhenMissing() {
    new_origin
    bash "$LEDGER_SH" import docs/plan.md
    assert_eq "*" "$(cat .superpowers/sdd/.gitignore)"
}

test_import_copiesLedgerIntoWorkspace() {
    new_origin
    commit_ledger
    bash "$LEDGER_SH" import docs/plan.md
    assert_file .superpowers/sdd/plan/progress.md
    assert_file .superpowers/sdd/plan/plan-path
    assert_eq "docs/plan.md" "$(cat .superpowers/sdd/plan/plan-path)"
}

test_import_refusesToOverwriteDifferentLocalLedger_withoutForce() {
    new_origin
    commit_ledger
    mkdir -p .superpowers/sdd/plan
    echo "local work" >.superpowers/sdd/plan/progress.md
    if bash "$LEDGER_SH" import docs/plan.md 2>/dev/null; then
        echo "import should have failed" >&2
        return 1
    fi
    assert_eq "local work" "$(cat .superpowers/sdd/plan/progress.md)"
    bash "$LEDGER_SH" import --force docs/plan.md
    assert_eq "- Task 1: complete (abc)" "$(cat .superpowers/sdd/plan/progress.md)"
}

test_import_sameContent_isNoop() {
    new_origin
    commit_ledger
    bash "$LEDGER_SH" import docs/plan.md
    bash "$LEDGER_SH" import docs/plan.md
    assert_file .superpowers/sdd/plan/progress.md
}

test_export_copiesWorkspaceExceptDiffs_andStagesThem() {
    new_origin
    mkdir -p .superpowers/sdd/plan
    echo p >.superpowers/sdd/plan/progress.md
    echo b >.superpowers/sdd/plan/task-1-brief.md
    echo d >.superpowers/sdd/plan/review-a..b.diff
    bash "$LEDGER_SH" export docs/plan.md
    assert_eq $'.superpowers/ledger/plan/progress.md\n.superpowers/ledger/plan/task-1-brief.md' \
        "$(git diff --cached --name-only)"
}

test_export_removesFilesGoneFromWorkspace() {
    new_origin
    commit_ledger
    echo old >.superpowers/ledger/plan/old.md
    git add -f -A -- .superpowers/ledger/plan
    git commit -q -m "old"
    mkdir -p .superpowers/sdd/plan
    echo p >.superpowers/sdd/plan/progress.md
    bash "$LEDGER_SH" export docs/plan.md
    assert_contains "$(git diff --cached --name-status)" "D	.superpowers/ledger/plan/old.md"
    assert_contains "$(git diff --cached --name-status)" "D	.superpowers/ledger/plan/plan-path"
}

test_export_withoutWorkspaceLedger_doesNothing() {
    new_origin
    bash "$LEDGER_SH" export docs/plan.md
    assert_eq "" "$(git diff --cached --name-only)"
}

run_tests
