#!/usr/bin/env bash
# End of an iteration, after the Claude step: checkpoint the ledger, push, decide the status and
# open or update the pull request. Writes status and reason to $GITHUB_OUTPUT (and a summary
# line to $GITHUB_STEP_SUMMARY when set). Exits 0 once the outputs are written.
# Reads PLAN, BRANCH, BASE, ITERATION, MAX_ITERATIONS, BEFORE, TOTAL, CLAUDE_OUTCOME, CLAUDE_OUTPUT,
# TOOLS, RUN_URL, GITHUB_REPOSITORY, GH_TOKEN, SUPERPOWERS_VERSION and the push variables.
set -euo pipefail

script_dir="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
# shellcheck disable=SC1091  # sourced relative to this file; lint runs without -x
source "$script_dir/lib.sh"

cd "$(git rev-parse --show-toplevel)"

plan="${PLAN:?PLAN is required}"
branch="${BRANCH:?BRANCH is required}"
base="${BASE:-main}"
iteration="${ITERATION:?ITERATION is required}"
max_iterations="${MAX_ITERATIONS:-1}"
before="${BEFORE:-}"
before="${before:-0}"
total="${TOTAL:-}"
total="${total:-0}"
outcome="${CLAUDE_OUTCOME:-}"
claude_output="${CLAUDE_OUTPUT:-}"
tools="${TOOLS:?TOOLS is required}"
output="${GITHUB_OUTPUT:?GITHUB_OUTPUT is required}"

# Newest installed superpowers version when none was given
version="${SUPERPOWERS_VERSION:-}"
if [[ -z "$version" ]]; then
    cache="$HOME/.claude/plugins/cache/claude-plugins-official/superpowers"
    if [[ -d "$cache" ]]; then
        version="$(find "$cache" -mindepth 1 -maxdepth 1 -type d -printf '%f\n' | sort -V | tail -n1)"
    fi
    version="${version:-không rõ}"
fi

status=""
reason=""
pr_failed=false

if ! git rev-parse --verify -q "refs/heads/$branch" >/dev/null; then
    status="stopped:error"
    reason="Claude không chạy vì một bước chuẩn bị bị lỗi"
fi

if [[ -z "$status" ]]; then
    if ! bash "$tools/scripts/plan-run/checkpoint.sh" "$plan" "$branch" "$iteration" "${outcome:-unknown}" >/dev/null; then
        status="stopped:error"
        reason="không lưu được ledger của vòng $iteration"
    fi
fi

if [[ -z "$status" ]] && ! push_branch "$branch"; then
    status="stopped:error"
    reason="push bị từ chối — xem log của bước post"
fi

# The last step of SDD deletes its workspace. Without the working ledger the tasks count as 0,
# which would read as "no progress" even when every task is done.
if [[ -z "$status" && ! -f "$(work_dir "$plan")/progress.md" ]] \
    && { git cat-file -e "HEAD:$(ledger_dir "$plan")/progress.md" 2>/dev/null \
        || [[ "$(jq -r '.status // empty' <<<"$claude_output" 2>/dev/null || true)" == "done" ]]; }; then
    status="stopped:error"
    reason="Claude đã xoá ledger đang làm việc ($(work_dir "$plan")) nên không đếm được task; commit đã được push, ledger đã commit có thể đã cũ"
fi

if [[ -z "$status" ]]; then
    if ! after="$(count_complete "$plan")" \
        || ! result="$(CLAUDE_OUTCOME="$outcome" CLAUDE_OUTPUT="$claude_output" BEFORE="$before" \
            AFTER="$after" TOTAL="$total" ITERATION="$iteration" MAX_ITERATIONS="$max_iterations" \
            bash "$tools/scripts/plan-run/resolve-status.sh" 2>/dev/null)"; then
        status="stopped:error"
        reason="không xác định được trạng thái của vòng $iteration"
    fi
fi

if [[ -z "$status" ]]; then
    status="$(sed -n 's/^status=//p' <<<"$result")"
    reason="$(sed -n 's/^reason=//p' <<<"$result")"

    # Broken JSON leaves the body empty
    pr_body="$(jq -r '.pr_body // empty' <<<"$claude_output" 2>/dev/null || true)"
    if ! STATUS="$status" REASON="$reason" PR_BODY="$pr_body" PLAN="$plan" BRANCH="$branch" \
        BASE="$base" ITERATION="$iteration" SUPERPOWERS_VERSION="$version" \
        bash "$tools/scripts/plan-run/finish.sh" >/dev/null; then
        # The iteration's work is already pushed; only the pull request step failed
        reason="$reason (không tạo/cập nhật được PR)"
        pr_failed=true
    fi
fi

{
    echo "status=$status"
    echo "reason=$reason"
    echo "pr_failed=$pr_failed"
} >>"$output"
if [[ -n "${GITHUB_STEP_SUMMARY:-}" ]]; then
    echo "$status — $reason" >>"$GITHUB_STEP_SUMMARY"
fi
exit 0
