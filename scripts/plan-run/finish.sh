#!/usr/bin/env bash
# Conclude an iteration: on done remove the ledger, then create or update the pull request.
# Reads STATUS, REASON, PR_BODY, PLAN, BRANCH, BASE, ITERATION, SUPERPOWERS_VERSION, RUN_URL,
# GITHUB_REPOSITORY and GH_TOKEN from the environment. Prints "pr=<number>" or "pr=none".
set -euo pipefail

script_dir="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
# shellcheck disable=SC1091  # sourced relative to this file; lint runs without -x
source "$script_dir/lib.sh"

cd "$(git rev-parse --show-toplevel)"

status="${STATUS:?STATUS is required}"
plan="${PLAN:?PLAN is required}"
branch="${BRANCH:?BRANCH is required}"
base="${BASE:?BASE is required}"
repo="${GITHUB_REPOSITORY:?GITHUB_REPOSITORY is required}"

if [[ "$status" == "continue" ]]; then
    echo "pr=none"
    exit 0
fi

if [[ "$(git rev-list --count "origin/$base..HEAD")" -eq 0 ]]; then
    echo "pr=none"
    exit 0
fi

ledger="$(ledger_dir "$plan")"
if [[ "$status" == "done" && -n "$(git ls-files -- "$ledger")" ]]; then
    git rm -r -q -- "$ledger"
    wf_git commit -q -m "chore(sdd): remove execution ledger"
    push_branch "$branch"
fi

# Title: first "# " heading of the plan without the " Implementation Plan" suffix
title="$(grep -m1 '^# ' "$plan" || true)"
title="${title#\# }"
title="${title% Implementation Plan}"

body_file="$(mktemp)"
trap 'rm -f "$body_file"' EXIT
{
    if [[ "$status" == stopped:* ]]; then
        printf '> **Dừng (%s):** %s\n' "$status" "${REASON:-}"
        # shellcheck disable=SC2016  # backticks are literal markdown
        printf '> Vòng %s · [lần chạy](%s) · làm tiếp: chạy lại workflow "Execute plan" với `branch=%s`.\n\n' \
            "${ITERATION:-}" "${RUN_URL:-}" "$branch"
    fi
    if [[ -n "${PR_BODY:-}" ]]; then
        printf '%s\n' "$PR_BODY"
    else
        printf 'Claude không soạn nội dung PR. Tiến độ xem ở %s/progress.md.\n' "$ledger"
    fi
    printf '\n---\n'
    # shellcheck disable=SC2016  # backticks are literal markdown
    printf 'Plan: `%s` · superpowers %s · [lần chạy](%s)\n' \
        "$plan" "${SUPERPOWERS_VERSION:-}" "${RUN_URL:-}"
    printf '🤖 Generated with [Claude Code](https://claude.com/claude-code)\n'
} >"$body_file"

existing="$(gh pr list --repo "$repo" --head "$branch" --base "$base" --state open --json number,isDraft)"
number="$(jq -r '.[0].number // empty' <<<"$existing")"

if [[ -z "$number" ]]; then
    args=(--repo "$repo" --base "$base" --head "$branch" --title "$title" --body-file "$body_file")
    [[ "$status" == stopped:* ]] && args+=(--draft)
    url="$(gh pr create "${args[@]}")"
    number="${url##*/}"
else
    is_draft="$(jq -r '.[0].isDraft' <<<"$existing")"
    gh pr edit "$number" --repo "$repo" --body-file "$body_file"
    if [[ "$status" == "done" && "$is_draft" == "true" ]]; then
        gh pr ready "$number" --repo "$repo"
    elif [[ "$status" == stopped:* && "$is_draft" != "true" ]]; then
        gh pr ready "$number" --repo "$repo" --undo
    fi
fi

echo "pr=$number"
