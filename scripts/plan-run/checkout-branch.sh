#!/usr/bin/env bash
# Checks out BRANCH for the plan run. Prints "created" (new from origin/BASE) or "existing"
# (from origin/BRANCH). Fails without touching HEAD or creating a branch on bad input.
#
# Usage: checkout-branch.sh PLAN BRANCH BASE
set -euo pipefail

# shellcheck disable=SC1091  # sourced relative to this file; lint runs without -x
source "$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)/lib.sh"

cd "$(git rev-parse --show-toplevel)"

plan="${1:-}"
branch="${2:-}"
base="${3:-}"
[[ -n "$plan" && -n "$base" ]] || die "usage: checkout-branch.sh PLAN BRANCH BASE"
[[ -n "$branch" ]] || die "branch is empty"
git check-ref-format --branch "$branch" >/dev/null 2>&1 || die "invalid branch name: $branch"
[[ "$branch" != "$base" ]] || die "branch must differ from base ($base)"
[[ "$branch" != "main" ]] || die "refusing to run on main"
git rev-parse --verify -q "refs/remotes/origin/$base" >/dev/null || die "origin/$base does not exist"

if git rev-parse --verify -q "refs/remotes/origin/$branch" >/dev/null; then
    src="origin/$branch"
    result=existing
else
    src="origin/$base"
    result=created
fi

# Check the plan before checkout so a wrong path does not create a branch
git cat-file -e "$src:$plan" 2>/dev/null || die "plan $plan not found in $src"

git checkout -q -B "$branch" "$src"
echo "$result"
