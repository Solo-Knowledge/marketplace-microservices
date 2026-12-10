#!/usr/bin/env bash
# Render the prompt template to stdout. Usage: render-prompt.sh TEMPLATE
# Reads PLAN, BRANCH and STOP_AFTER_EPOCH from the environment; derives STOP_AFTER_UTC.
set -euo pipefail

template="${1:?usage: render-prompt.sh TEMPLATE}"
: "${PLAN:?PLAN is required}" "${BRANCH:?BRANCH is required}" "${STOP_AFTER_EPOCH:?STOP_AFTER_EPOCH is required}"

STOP_AFTER_UTC="$(date -u -d "@$STOP_AFTER_EPOCH" +%Y-%m-%dT%H:%M:%SZ)"
export PLAN BRANCH STOP_AFTER_EPOCH STOP_AFTER_UTC

# Single quotes are intentional: envsubst takes the variable names literally
# shellcheck disable=SC2016
envsubst '${PLAN} ${BRANCH} ${STOP_AFTER_EPOCH} ${STOP_AFTER_UTC}' <"$template"
