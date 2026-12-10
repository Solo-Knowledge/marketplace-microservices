#!/usr/bin/env bash
# Tests for checkout-branch.sh, checkpoint.sh and push_branch. Plan is docs/plan.md (slug "plan").
set -euo pipefail

# shellcheck disable=SC1091  # resolved at run time
source "$(dirname "${BASH_SOURCE[0]}")/testlib.sh"
# shellcheck disable=SC1091  # resolved at run time
source "$SCRIPTS_DIR/plan-run/lib.sh"
CHECKOUT_SH="$SCRIPTS_DIR/plan-run/checkout-branch.sh"
CHECKPOINT_SH="$SCRIPTS_DIR/plan-run/checkpoint.sh"

# origin_with_plan: new_origin plus docs/plan.md pushed on main
origin_with_plan() {
    new_origin
    mkdir -p docs
    echo "### Task 1: a" >docs/plan.md
    git add docs/plan.md
    git commit -q -m "plan"
    git push -q origin main
}

# on_branch: check out feature/x from origin/main with a workspace ledger
on_branch() {
    origin_with_plan
    bash "$CHECKOUT_SH" docs/plan.md feature/x main >/dev/null
    mkdir -p .superpowers/sdd/plan
    echo "- Task 1: complete (abc)" >.superpowers/sdd/plan/progress.md
}

test_checkout_newBranch_createdFromBase() {
    origin_with_plan
    out="$(bash "$CHECKOUT_SH" docs/plan.md feature/x main)"
    assert_eq created "$out"
    assert_eq "$(git rev-parse origin/main)" "$(git rev-parse HEAD)"
    assert_eq feature/x "$(git branch --show-current)"
}

test_checkout_existingRemoteBranch_isCheckedOut() {
    origin_with_plan
    git checkout -q -b feature/x
    echo more >more.txt
    git add more.txt
    git commit -q -m more
    git push -q origin feature/x
    want="$(git rev-parse HEAD)"
    git checkout -q main
    git branch -q -D feature/x
    out="$(bash "$CHECKOUT_SH" docs/plan.md feature/x main)"
    assert_eq existing "$out"
    assert_eq "$want" "$(git rev-parse HEAD)"
}

test_checkout_refusesBaseAndMain() {
    origin_with_plan
    rc=0
    bash "$CHECKOUT_SH" docs/plan.md main main 2>/dev/null || rc=$?
    [[ "$rc" -ne 0 ]]
    rc=0
    bash "$CHECKOUT_SH" docs/plan.md dev dev 2>/dev/null || rc=$?
    [[ "$rc" -ne 0 ]]
    rc=0
    bash "$CHECKOUT_SH" docs/plan.md "" main 2>/dev/null || rc=$?
    [[ "$rc" -ne 0 ]]
    rc=0
    bash "$CHECKOUT_SH" docs/plan.md "bad..name" main 2>/dev/null || rc=$?
    [[ "$rc" -ne 0 ]]
    assert_eq main "$(git branch --show-current)"
}

test_checkout_missingPlan_fails() {
    origin_with_plan
    before="$(git rev-parse HEAD)"
    rc=0
    err="$(bash "$CHECKOUT_SH" docs/nope.md feature/x main 2>&1 >/dev/null)" || rc=$?
    [[ "$rc" -ne 0 ]]
    assert_contains "$err" docs/nope.md
    assert_eq "$before" "$(git rev-parse HEAD)"
    assert_eq main "$(git branch --show-current)"
    ! git show-ref --verify --quiet refs/heads/feature/x
}

test_checkpoint_discardsWipAndNotesLedger() {
    on_branch
    echo changed >>README.md
    echo wip >wip.txt
    out="$(bash "$CHECKPOINT_SH" docs/plan.md feature/x 1 failure)"
    assert_contains "$out" "discarded=yes"
    assert_eq "" "$(git status --porcelain)"
    last="$(tail -n 1 .superpowers/sdd/plan/progress.md)"
    re='^- [0-9TZ:-]+: vòng 1 kết thúc \(claude: failure\); thay đổi chưa commit đã bị bỏ$'
    [[ "$last" =~ $re ]] || { echo "bad note: $last" >&2; return 1; }
    assert_eq "chore(sdd): ledger checkpoint (vòng 1)" "$(git log -1 --format=%s)"
    assert_contains "$(git show HEAD:.superpowers/ledger/plan/progress.md)" "thay đổi chưa commit đã bị bỏ"
}

test_checkpoint_returnsToBranchWhenClaudeLeftIt() {
    on_branch
    git checkout -q -b other
    bash "$CHECKPOINT_SH" docs/plan.md feature/x 1 success >/dev/null
    assert_eq feature/x "$(git branch --show-current)"
}

test_checkpoint_nothingChanged_makesNoCommit() {
    on_branch
    bash "$CHECKPOINT_SH" docs/plan.md feature/x 1 success >/dev/null
    head1="$(git rev-parse HEAD)"
    out="$(bash "$CHECKPOINT_SH" docs/plan.md feature/x 2 success)"
    assert_contains "$out" "committed=no"
    assert_eq "$head1" "$(git rev-parse HEAD)"
}

test_checkpoint_keepsIgnoredWorkspace() {
    on_branch
    echo brief >.superpowers/sdd/plan/task-1-brief.md
    echo wip >wip.txt
    bash "$CHECKPOINT_SH" docs/plan.md feature/x 1 failure >/dev/null
    assert_file .superpowers/sdd/plan/task-1-brief.md
}

test_push_fastForwards() {
    on_branch
    echo x >x.txt
    git add x.txt
    git commit -q -m x
    PLAN_RUN_PUSH_URL="$ORIGIN" push_branch feature/x
    assert_eq "$(git rev-parse HEAD)" "$(git --git-dir="$ORIGIN" rev-parse refs/heads/feature/x)"
}

test_push_rejectsNonFastForward_withoutForcing() {
    on_branch
    PLAN_RUN_PUSH_URL="$ORIGIN" push_branch feature/x
    git clone -q "$ORIGIN" "$PWD/../other" 2>/dev/null
    (
        cd "$PWD/../other"
        git config user.name o
        git config user.email o@example.com
        git checkout -q feature/x
        echo o >o.txt
        git add o.txt
        git commit -q -m other
        git push -q origin feature/x
    )
    remote="$(git --git-dir="$ORIGIN" rev-parse refs/heads/feature/x)"
    echo y >y.txt
    git add y.txt
    git commit -q -m y
    rc=0
    PLAN_RUN_PUSH_URL="$ORIGIN" push_branch feature/x 2>/dev/null || rc=$?
    [[ "$rc" -ne 0 ]]
    assert_eq "$remote" "$(git --git-dir="$ORIGIN" rev-parse refs/heads/feature/x)"
}

run_tests
