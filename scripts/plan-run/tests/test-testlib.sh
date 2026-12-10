#!/usr/bin/env bash
# Self-tests for testlib.sh: a failing assert must fail its test even when later asserts pass.
set -euo pipefail

# shellcheck disable=SC1091  # resolved at run time
source "$(dirname "${BASH_SOURCE[0]}")/testlib.sh"

# run_scratch BODY: run a scratch test file with one test through run_tests in a child bash
run_scratch() {
    cat >scratch.sh <<SCRATCH
set -euo pipefail
source "$TESTS_DIR/testlib.sh"
test_x() {
$1
}
run_tests
SCRATCH
    SCRATCH_RC=0
    SCRATCH_OUT="$(bash scratch.sh 2>/dev/null)" || SCRATCH_RC=$?
}

test_failingAssertFollowedByPassingOne_isReportedAsFail() {
    run_scratch '    assert_eq 1 2
    assert_eq 3 3'
    assert_contains "$SCRATCH_OUT" "FAIL test_x"
    assert_not_contains "$SCRATCH_OUT" "PASS test_x"
    assert_eq 1 "$SCRATCH_RC"
}

test_passingTest_isReportedAsPass() {
    run_scratch '    assert_eq 3 3'
    assert_contains "$SCRATCH_OUT" "PASS test_x"
    assert_eq 0 "$SCRATCH_RC"
}

run_tests
