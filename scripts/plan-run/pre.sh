#!/usr/bin/env bash
# Start of an iteration, before the Claude step: check out the branch, restore the ledger,
# install rules, and write total, before, claude_args and prompt to $GITHUB_OUTPUT.
# Reads PLAN, BRANCH, BASE, STOP_AFTER_MINUTES, TOOLS, RUNNER_TEMP, GITHUB_OUTPUT, HOME and
# optionally CONTEXT7_API_KEY from the environment. Runs in the repo to work on.
set -euo pipefail

script_dir="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
# shellcheck disable=SC1091  # sourced relative to this file; lint runs without -x
source "$script_dir/lib.sh"

cd "$(git rev-parse --show-toplevel)"

plan="${PLAN:?PLAN is required}"
branch="${BRANCH:?BRANCH is required}"
base="${BASE:?BASE is required}"
minutes="${STOP_AFTER_MINUTES:?STOP_AFTER_MINUTES is required}"
tools="${TOOLS:?TOOLS is required}"
runner_temp="${RUNNER_TEMP:?RUNNER_TEMP is required}"
output="${GITHUB_OUTPUT:?GITHUB_OUTPUT is required}"

# The Claude step has a hard timeout of 330 minutes; the soft stop must come before it
[[ "$minutes" =~ ^[0-9]+$ && "$minutes" -lt 330 ]] || die "stop_after_minutes phải là số nguyên từ 0 đến 329: $minutes"

bash "$tools/scripts/plan-run/checkout-branch.sh" "$plan" "$branch" "$base" >/dev/null

total="$(count_total "$plan")"
[[ "$total" -gt 0 ]] || die "plan không có task nào: $plan"

bash "$tools/scripts/sdd-ledger.sh" import "$plan"
before="$(count_complete "$plan")"

# Rules go to the runner's home so no file lands in the working tree
if [[ -d "$tools/.claude/rules" ]]; then
    mkdir -p "$HOME/.claude/rules"
    cp "$tools"/.claude/rules/*.md "$HOME/.claude/rules/"
fi

stop_after_epoch=$(($(date +%s) + minutes * 60))
prompt="$(PLAN="$plan" BRANCH="$branch" STOP_AFTER_EPOCH="$stop_after_epoch" \
    bash "$tools/scripts/plan-run/render-prompt.sh" "$tools/.github/plan-runner/prompt.md")"
claude_args="$(bash "$tools/scripts/plan-run/claude-args.sh" "$tools/.github/plan-runner" "$runner_temp/plan-run")"

# Random delimiter that cannot occur in the prompt
delim="PROMPT_$(od -An -N12 -tx1 /dev/urandom | tr -d ' \n')"
while [[ "$prompt" == *"$delim"* ]]; do
    delim="${delim}_x"
done

{
    echo "total=$total"
    echo "before=$before"
    echo "claude_args=$claude_args"
    echo "prompt<<$delim"
    echo "$prompt"
    echo "$delim"
} >>"$output"
