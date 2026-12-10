# shellcheck shell=bash
# Minimal test harness for the plan-run scripts. Source it, define test_* functions, call run_tests.

TESTS_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
# shellcheck disable=SC2034  # used by the files that source this one
SCRIPTS_DIR="$(cd "$TESTS_DIR/../.." && pwd)"

assert_eq() {
    if [[ "$1" != "$2" ]]; then
        echo "assert_eq failed${3:+ ($3)}: expected [$1] but got [$2]" >&2
        return 1
    fi
}

assert_contains() {
    if [[ "$1" != *"$2"* ]]; then
        echo "assert_contains failed: [$2] not found in [$1]" >&2
        return 1
    fi
}

assert_not_contains() {
    if [[ "$1" == *"$2"* ]]; then
        echo "assert_not_contains failed: [$2] found in [$1]" >&2
        return 1
    fi
}

assert_file() {
    if [[ ! -f "$1" ]]; then
        echo "assert_file failed: $1 does not exist" >&2
        return 1
    fi
}

assert_no_file() {
    if [[ -e "$1" ]]; then
        echo "assert_no_file failed: $1 exists" >&2
        return 1
    fi
}

# new_origin [--no-gitignore]: bare origin plus a clone with one pushed commit on main.
# By default the commit has a root .gitignore ignoring .superpowers/, like the real repo.
# Sets ORIGIN and WORK, then cd's into WORK.
new_origin() {
    local gitignore=true
    [[ "${1:-}" == "--no-gitignore" ]] && gitignore=false
    ORIGIN="$PWD/origin.git"
    WORK="$PWD/work"
    git init -q --bare -b main "$ORIGIN"
    git clone -q "$ORIGIN" "$WORK" 2>/dev/null
    cd "$WORK"
    git config user.name tester
    git config user.email tester@example.com
    git checkout -q -b main 2>/dev/null || true
    echo readme >README.md
    if $gitignore; then
        echo '.superpowers/' >.gitignore
    fi
    git add -A
    git commit -q -m "initial"
    git push -q origin main
}

# read_output KEY FILE: value of KEY in a GITHUB_OUTPUT style file (key=value or key<<DELIM blocks)
read_output() {
    local key="$1" file="$2" line delim="" value="" found=false
    while IFS= read -r line || [[ -n "$line" ]]; do
        if [[ -n "$delim" ]]; then
            if [[ "$line" == "$delim" ]]; then
                delim=""
                $found && { printf '%s' "$value"; return 0; }
            elif $found; then
                value+="${value:+$'\n'}$line"
            fi
        elif [[ "$line" == "$key="* ]]; then
            printf '%s' "${line#"$key="}"
            return 0
        elif [[ "$line" == "$key<<"* ]]; then
            delim="${line#"$key<<"}"
            found=true
        elif [[ "$line" == *"<<"* ]]; then
            delim="${line#*<<}"
        fi
    done <"$file"
    return 0
}

# run_tests: run every test_* function in its own subshell and temp dir; non-zero exit on failure
run_tests() {
    local failed=0 name tmp rc
    for name in $(declare -F | awk '{print $3}' | grep '^test_' || true); do
        tmp="$(mktemp -d)"
        # Standalone subshell with errexit off around it: bash ignores set -e inside a subshell
        # used as an operand of || or in an if, which would let early failed asserts slip through
        set +e
        (cd "$tmp" && set -e && "$name")
        rc=$?
        set -e
        if [[ "$rc" -eq 0 ]]; then
            echo "PASS $name"
        else
            echo "FAIL $name"
            failed=1
        fi
        rm -rf "$tmp"
    done
    return "$failed"
}
