#!/usr/bin/env bash
# Checks the CPU settings the chart renders by default and with the two benchmark layer files.
# Usage: bash scripts/bench/tests/chart_test.sh
set -euo pipefail

cd "$(dirname "$0")/../../.."
export PATH="$HOME/.local/bin:$PATH"
CHART=deploy/helm/marketplace

if command -v helm >/dev/null; then
    helm() { command helm "$@"; }
else
    helm() { docker run --rm -v "$PWD:/w" -w /w alpine/helm:3.17.3 "$@"; }
fi
if command -v yq >/dev/null; then
    yq() { command yq "$@"; }
else
    yq() { docker run --rm -i mikefarah/yq:4 "$@"; }
fi

checks=0
fail=0
expect() { # description, expected, actual
    checks=$((checks + 1))
    if [[ $2 != "$3" ]]; then
        echo "FAIL: $1: expected '$2', got '$3'"
        fail=1
    fi
}

# render <helm args>: all documents as JSON, one per line
render() { helm template marketplace "$CHART" "$@" | yq -o=json -I=0 '.'; }
# q <json lines> <jq filter>
q() { jq -r -s "$2" <<<"$1"; }

dep() { echo "map(select(.kind == \"Deployment\" and .metadata.name == \"$1\")) | .[0] | $2"; }

out=$(render)
expect "default inventory request" 200m "$(q "$out" "$(dep inventory '.spec.template.spec.containers[0].resources.requests.cpu')")"
expect "default inventory has no cpu limit" null "$(q "$out" "$(dep inventory '.spec.template.spec.containers[0].resources.limits.cpu')")"

for layer in 1 2; do
    out=$(render -f "$CHART/values-bench-layer$layer.yaml")
    apps=$(q "$out" '[.[] | select(.kind == "Deployment" and (.spec.template.spec.containers[0].image | startswith("marketplace/"))) | .metadata.name] | join(" ")')
    expect "layer$layer app count" 11 "$(wc -w <<<"$apps")"
    for app in $apps; do
        c='.spec.template.spec.containers[0]'
        expect "layer$layer $app request" 500m "$(q "$out" "$(dep "$app" "$c.resources.requests.cpu")")"
        expect "layer$layer $app limit" 1000m "$(q "$out" "$(dep "$app" "$c.resources.limits.cpu")")"
        expect "layer$layer $app sampling" 0.1 "$(q "$out" "$(dep "$app" "$c.env | map(select(.name == \"TRACING_SAMPLING\")) | .[0].value")")"
    done
done

out=$(render -f "$CHART/values-bench-layer1.yaml")
expect "layer1 has no HPA" 0 "$(q "$out" '[.[] | select(.kind == "HorizontalPodAutoscaler")] | length')"
expect "layer1 inventory replicas" 1 "$(q "$out" "$(dep inventory '.spec.replicas')")"

out=$(render -f "$CHART/values-bench-layer2.yaml")
expect "layer2 HPA count" inventory "$(q "$out" '[.[] | select(.kind == "HorizontalPodAutoscaler") | .metadata.name] | join(",")')"
hpa='map(select(.kind == "HorizontalPodAutoscaler")) | .[0]'
expect "layer2 maxReplicas" 3 "$(q "$out" "$hpa | .spec.maxReplicas")"
expect "layer2 utilization" 70 "$(q "$out" "$hpa | .spec.metrics[0].resource.target.averageUtilization")"
expect "layer2 inventory has no replicas" null "$(q "$out" "$(dep inventory '.spec.replicas')")"

out=$(render --set apps.cart.resources.cpu=300m)
expect "override cart request" 300m "$(q "$out" "$(dep cart '.spec.template.spec.containers[0].resources.requests.cpu')")"
expect "override only cart" cart "$(q "$out" '[.[] | select(.kind == "Deployment" and .spec.template.spec.containers[0].resources.requests.cpu == "300m") | .metadata.name] | join(",")')"

[[ $fail -eq 0 ]] || exit 1
echo "CHART TESTS OK: $checks checks"
