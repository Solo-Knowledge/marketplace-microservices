#!/usr/bin/env bash
# Decide the status of one iteration. Reads CLAUDE_OUTCOME, CLAUDE_OUTPUT, BEFORE, AFTER, TOTAL,
# ITERATION and MAX_ITERATIONS from the environment; prints "status=<status>" and "reason=<line>".
set -euo pipefail

outcome="${CLAUDE_OUTCOME:-}"
output="${CLAUDE_OUTPUT:-}"
before="${BEFORE:?BEFORE is required}"
after="${AFTER:?AFTER is required}"
total="${TOTAL:?TOTAL is required}"
iteration="${ITERATION:?ITERATION is required}"
max_iterations="${MAX_ITERATIONS:?MAX_ITERATIONS is required}"

# emit STATUS REASON: print the result with newlines in the reason replaced by spaces
emit() {
    local reason="${2//$'\n'/ }"
    printf 'status=%s\nreason=%s\n' "$1" "$reason"
    exit 0
}

if [[ -z "$outcome" || "$outcome" == "skipped" ]]; then
    emit stopped:error "Claude không chạy vì một bước chuẩn bị bị lỗi"
fi

# Broken JSON leaves these empty instead of failing
claude_status="$(jq -r '.status // empty' <<<"$output" 2>/dev/null || true)"
claude_reason="$(jq -r '.reason // empty' <<<"$output" 2>/dev/null || true)"

if [[ "$claude_status" == "blocked" ]]; then
    emit stopped:blocked "${claude_reason:-Claude báo bị chặn}"
fi

if [[ "$claude_status" == "done" && "$after" -eq "$total" ]]; then
    emit "done" "Xong $total/$total task"
fi

if [[ "$after" -gt "$before" ]]; then
    if [[ "$iteration" -ge "$max_iterations" ]]; then
        emit stopped:cap "Đã chạy hết $max_iterations vòng; còn $((total - after))/$total task"
    fi
    emit continue "Xong $after/$total task"
fi

emit stopped:no-progress "Vòng $iteration không hoàn thành thêm task nào (claude: $outcome)"
