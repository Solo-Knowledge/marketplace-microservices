# shellcheck shell=bash
# Helpers shared by the plan-run scripts. Source it; it does not change shell options.
# Needs git and grep. Paths are relative to the current directory (the repo root).

die() {
    echo "ERROR: $*" >&2
    exit 1
}

# plan_slug PLAN: file name without directory and .md suffix
plan_slug() {
    local name
    name="$(basename "$1")"
    echo "${name%.md}"
}

# work_dir PLAN: untracked working copy of the SDD ledger
work_dir() {
    echo ".superpowers/sdd/$(plan_slug "$1")"
}

# ledger_dir PLAN: committed copy of the SDD ledger
ledger_dir() {
    echo ".superpowers/ledger/$(plan_slug "$1")"
}

# count_total PLAN: number of "### Task N:" headings in the plan
count_total() {
    grep -cE '^### Task [0-9]+:' "$1" || true
}

# count_complete PLAN: distinct task numbers marked complete in progress.md (0 when there is none)
count_complete() {
    local progress
    progress="$(work_dir "$1")/progress.md"
    if [[ ! -f "$progress" ]]; then
        echo 0
        return 0
    fi
    { grep -oE '^- Task [0-9]+: complete' "$progress" || true; } | sort -u | wc -l | tr -d ' '
}

# wf_git ARGS...: git as the github-actions bot
wf_git() {
    git -c user.name='github-actions[bot]' \
        -c user.email='41898282+github-actions[bot]@users.noreply.github.com' "$@"
}
