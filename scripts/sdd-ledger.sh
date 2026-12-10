#!/usr/bin/env bash
# Moves the SDD ledger between the untracked working copy (.superpowers/sdd/<slug>/)
# and the copy committed in the branch (.superpowers/ledger/<slug>/).
#
# Usage:
#   sdd-ledger.sh import [--force] PLAN   committed copy -> working copy
#   sdd-ledger.sh export PLAN             working copy -> committed copy (staged, not committed)
set -euo pipefail

# shellcheck disable=SC1091  # sourced relative to this file; lint runs without -x
source "$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)/plan-run/lib.sh"

cd "$(git rev-parse --show-toplevel)"

import_ledger() {
    local force=false
    if [[ "${1:-}" == "--force" ]]; then
        force=true
        shift
    fi
    local plan="${1:-}"
    [[ -n "$plan" ]] || die "usage: sdd-ledger.sh import [--force] PLAN"
    local work ledger
    work="$(work_dir "$plan")"
    ledger="$(ledger_dir "$plan")"

    mkdir -p .superpowers/sdd
    [[ -f .superpowers/sdd/.gitignore ]] || echo '*' >.superpowers/sdd/.gitignore

    [[ -d "$ledger" ]] || return 0
    if [[ -f "$work/progress.md" && -f "$ledger/progress.md" ]] \
        && ! cmp -s "$work/progress.md" "$ledger/progress.md" && ! $force; then
        die "$work/progress.md differs from $ledger/progress.md; use --force to overwrite"
    fi
    mkdir -p "$work"
    cp -a "$ledger/." "$work/"
}

export_ledger() {
    local plan="${1:-}"
    [[ -n "$plan" ]] || die "usage: sdd-ledger.sh export PLAN"
    local work ledger
    work="$(work_dir "$plan")"
    ledger="$(ledger_dir "$plan")"

    [[ -f "$work/progress.md" ]] || return 0
    rm -rf "$ledger"
    mkdir -p "$ledger"
    tar -C "$work" --exclude='*.diff' -cf - . | tar -C "$ledger" -xf -
    # -f: the repo's .gitignore ignores .superpowers/
    git add -f -A -- "$ledger"
}

case "${1:-}" in
    import) shift; import_ledger "$@" ;;
    export) shift; export_ledger "$@" ;;
    *) die "usage: sdd-ledger.sh import [--force] PLAN | export PLAN" ;;
esac
