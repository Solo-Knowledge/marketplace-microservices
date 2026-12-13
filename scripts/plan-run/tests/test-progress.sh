#!/usr/bin/env bash
# Tests for the counting helpers in scripts/plan-run/lib.sh.
set -euo pipefail

# shellcheck disable=SC1091  # resolved at run time
source "$(dirname "${BASH_SOURCE[0]}")/testlib.sh"
# shellcheck disable=SC1091  # resolved at run time
source "$SCRIPTS_DIR/plan-run/lib.sh"

test_countTotal_countsTaskHeadings() {
    cat >plan.md <<'PLAN'
### Task 1: a
### Task 2: b
### Task 10: c
## Task 3: not counted
#### Task 4: not counted
PLAN
    assert_eq 3 "$(count_total plan.md)"
}

test_countComplete_countsDistinctCompletedTasks() {
    mkdir -p .superpowers/sdd/plan
    cat >.superpowers/sdd/plan/progress.md <<'PROGRESS'
- Task 1: complete (a)
- Task 1: complete (b)
- Task 2: implementer DONE
- Task 3: complete
PROGRESS
    assert_eq 2 "$(count_complete docs/plan.md)"
}

# SDD writes the line with or without the list dash (phase 5a had it, phase 5b did not).
test_countComplete_acceptsLinesWithoutTheDash() {
    mkdir -p .superpowers/sdd/plan
    cat >.superpowers/sdd/plan/progress.md <<'PROGRESS'
Task 1: complete (commits a..b, review clean)
- Task 1: complete (again, with the dash)
Task 2: complete (commits b..c, review clean)
Ruling: Task 3: complete is only quoted here
Task 4: implementer DONE
PROGRESS
    assert_eq 2 "$(count_complete docs/plan.md)"
}

test_countComplete_missingLedger_isZero() {
    assert_eq 0 "$(count_complete docs/plan.md)"
}

run_tests
