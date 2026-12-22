#!/usr/bin/env bash
# Runs every query of the Grafana dashboards against Prometheus and fails on the first one that errors or
# returns no series, so a renamed metric shows up here instead of as an empty panel.
# Run it after some traffic (scripts/smoke.sh), on the stack with telemetry on:
#   TELEMETRY_ENABLED=true docker compose --profile observability up -d
# On k3d (STACK=k3d) it also checks the "Hệ thống" dashboard of the cluster.
# With RUN_ID=<k6 run id> (k3d only) it also checks the "Benchmark" dashboard for that run. Add
# CHECK_AT=<epoch seconds> to evaluate every query at that moment (a run that has finished is out of the
# instant window of "now"), for example the middle of a step taken from the run's meta.json.
# Usage: [RUN_ID=... [CHECK_AT=...]] scripts/check-dashboards.sh
set -euo pipefail

FAIL_PREFIX="DASHBOARDS FAILED"
source "$(dirname "$0")/lib.sh"
DASHBOARDS=("$(dirname "$0")/../observability/dashboards/orders.json"
    "$(dirname "$0")/../observability/dashboards/services.json")
if on_k3d; then
    DASHBOARDS+=("$(dirname "$0")/../observability/dashboards-k8s/system.json")
    if [[ -n ${RUN_ID:-} ]]; then
        DASHBOARDS+=("$(dirname "$0")/../observability/dashboards-k8s/benchmark.json")
    fi
fi
RUN_ID="${RUN_ID:-}"
CHECK_AT="${CHECK_AT:-}"
[[ -z $CHECK_AT || $CHECK_AT =~ ^[0-9]+(\.[0-9]+)?$ ]] || fail "CHECK_AT must be epoch seconds, got '$CHECK_AT'"

# Panels of system.json that stay empty until something has happened, so "no series" is not a failure
# for them: kube-state-metrics exports a terminated reason only after a container has died, and an HPA
# exists only when hpa.enabled is on. They must still be accepted by Prometheus (a typo is rejected).
declare -A EMPTY_OK=(["system.json|OOM kill gần đây"]=1 ["system.json|HPA: replica hiện có / mong muốn"]=1
    ["benchmark.json|HPA: replica hiện có / mong muốn"]=1)
# Panels of benchmark.json that belong to one scenario: S2 has no browse or checkout journey (it buys with
# buy-now, so order-service sees no /api/checkout), S1 has no flash-sale waves. The scenario is read from the run id (<stamp>-s1-..., probe-s2).
if [[ $RUN_ID == *s2* ]]; then
    EMPTY_OK["benchmark.json|Xem dưới 250 ms"]=1
    EMPTY_OK["benchmark.json|Checkout dưới 250 ms (phía k6)"]=1
    EMPTY_OK["benchmark.json|p95 checkout của order-service"]=1
else
    EMPTY_OK["benchmark.json|p95 người thắng / thua (S2)"]=1
fi

count=0
for file in "${DASHBOARDS[@]}"; do
    jq empty "$file" || fail "$file is missing or not valid JSON"
    # Panels inside a collapsed row sit in the row's own "panels" array: recurse into every level.
    while IFS=$'\t' read -r title expr; do
        expr=${expr//\$__rate_interval/1m}
        expr=${expr//\$__interval/1m}
        expr=${expr//\$service/.*}
        expr=${expr//\$run_id/$RUN_ID}
        at=()
        [[ -n $CHECK_AT ]] && at=(--data-urlencode "time=$CHECK_AT")
        curl -sS --max-time 10 -o "$BODY" --get --data-urlencode "query=$expr" "${at[@]}" "$PROMETHEUS_URL/api/v1/query" ||
            fail "$(basename "$file") / $title: Prometheus ($PROMETHEUS_URL) did not answer"
        jq -e '.status == "success"' "$BODY" >/dev/null 2>&1 ||
            fail "$(basename "$file") / $title: query rejected: $expr: $(jq -r '.error // empty' "$BODY" 2>/dev/null)"
        if ! jq -e '.data.result | length > 0' "$BODY" >/dev/null; then
            [[ -n ${EMPTY_OK["$(basename "$file")|$title"]:-} ]] && { count=$((count + 1)); continue; }
            fail "$(basename "$file") / $title: no series for $expr"
        fi
        count=$((count + 1))
    done < <(jq -r '.. | objects | select(has("targets")) | .title as $t | .targets[] | select(.expr)
        | [$t, (.expr | gsub("\\s+"; " "))] | @tsv' "$file")
done

((count > 0)) || fail "no queries found"
echo "DASHBOARDS OK: $count queries"
