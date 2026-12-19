#!/usr/bin/env bash
# Runs every query of the Grafana dashboards against Prometheus and fails on the first one that errors or
# returns no series, so a renamed metric shows up here instead of as an empty panel.
# Run it after some traffic (scripts/smoke.sh), on the stack with telemetry on:
#   TELEMETRY_ENABLED=true docker compose --profile observability up -d
# Usage: scripts/check-dashboards.sh
set -euo pipefail

FAIL_PREFIX="DASHBOARDS FAILED"
source "$(dirname "$0")/lib.sh"
DASHBOARDS=("$(dirname "$0")/../observability/dashboards/orders.json"
    "$(dirname "$0")/../observability/dashboards/services.json")

count=0
for file in "${DASHBOARDS[@]}"; do
    jq empty "$file" || fail "$file is missing or not valid JSON"
    # Panels inside a collapsed row sit in the row's own "panels" array: recurse into every level.
    while IFS=$'\t' read -r title expr; do
        expr=${expr//\$__rate_interval/1m}
        expr=${expr//\$__interval/1m}
        expr=${expr//\$service/.*}
        curl -sS --max-time 10 -o "$BODY" --get --data-urlencode "query=$expr" "$PROMETHEUS_URL/api/v1/query" ||
            fail "$(basename "$file") / $title: Prometheus ($PROMETHEUS_URL) did not answer"
        jq -e '.status == "success"' "$BODY" >/dev/null 2>&1 ||
            fail "$(basename "$file") / $title: query rejected: $expr: $(jq -r '.error // empty' "$BODY" 2>/dev/null)"
        jq -e '.data.result | length > 0' "$BODY" >/dev/null ||
            fail "$(basename "$file") / $title: no series for $expr"
        count=$((count + 1))
    done < <(jq -r '.. | objects | select(has("targets")) | .title as $t | .targets[] | select(.expr)
        | [$t, (.expr | gsub("\\s+"; " "))] | @tsv' "$file")
done

((count > 0)) || fail "no queries found"
echo "DASHBOARDS OK: $count queries"
