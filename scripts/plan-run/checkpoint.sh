#!/usr/bin/env bash
# End-of-iteration checkpoint: drop uncommitted work, note it in the ledger, commit the ledger.
# Prints "discarded=yes|no" and "committed=yes|no".
#
# Usage: checkpoint.sh PLAN BRANCH ITERATION CLAUDE_OUTCOME
set -euo pipefail

script_dir="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
# shellcheck disable=SC1091  # sourced relative to this file; lint runs without -x
source "$script_dir/lib.sh"

cd "$(git rev-parse --show-toplevel)"

plan="${1:-}"
branch="${2:-}"
iteration="${3:-}"
outcome="${4:-}"
[[ -n "$plan" && -n "$branch" && -n "$iteration" && -n "$outcome" ]] \
    || die "usage: checkpoint.sh PLAN BRANCH ITERATION CLAUDE_OUTCOME"

if [[ "$(git branch --show-current)" != "$branch" ]]; then
    git checkout -q -f "$branch"
fi

discarded=no
if [[ -n "$(git status --porcelain)" ]]; then
    discarded=yes
    git reset --hard -q HEAD
    # No -x: ignored files such as the SDD working copy must survive
    git clean -fdq
    progress="$(work_dir "$plan")/progress.md"
    if [[ -f "$progress" ]]; then
        echo "- $(date -u +%Y-%m-%dT%H:%M:%SZ): vòng $iteration kết thúc (claude: $outcome); thay đổi chưa commit đã bị bỏ" >>"$progress"
    fi
fi

committed=no
bash "$script_dir/../sdd-ledger.sh" export "$plan"
if ! git diff --cached --quiet; then
    wf_git commit -q -m "chore(sdd): ledger checkpoint (vòng $iteration)"
    committed=yes
fi

echo "discarded=$discarded"
echo "committed=$committed"
