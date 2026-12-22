#!/usr/bin/env bash
# Fails when an app's environment variable names differ between compose.yaml and the Helm chart.
# Only names are compared: values legitimately differ (OTLP_URL, TELEMETRY_ENABLED).
# Usage: scripts/check-chart-env.sh
set -euo pipefail

cd "$(dirname "$0")/.."
export PATH="$HOME/.local/bin:$PATH"

# Set by the chart only (Kubernetes needs them; Compose does not)
CHART_ONLY='POD_NAME|OTEL_RESOURCE_ATTRIBUTES|MANAGEMENT_ENDPOINT_HEALTH_PROBES_ENABLED'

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

work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT

# One "<app> <VAR>" per line. Only apps that Compose builds from source (they have a build section).
docker compose config --format json |
    jq -r '.services | to_entries[] | select(.value.build) | .key as $app | (.value.environment // {}) | keys[] | "\($app) \(.)"' |
    sort -u >"$work/compose"

# Main container of each Deployment, never the init containers.
helm template marketplace deploy/helm/marketplace | yq -o=json '.' |
    jq -s -r '.[] | select(.kind == "Deployment") | .metadata.name as $app | .spec.template.spec.containers[0].env[]?.name | "\($app) \(.)"' |
    grep -Ev " ($CHART_ONLY)\$" | sort -u >"$work/chart.all" || true

# Only the apps Compose builds are compared; the infrastructure Deployments are not.
apps=$(docker compose config --format json | jq -r '.services | to_entries[] | select(.value.build) | .key')
awk 'NR==FNR {a[$0]; next} ($1 in a)' <(echo "$apps") "$work/chart.all" >"$work/chart" || true
apps_in_chart=$(cut -d' ' -f1 "$work/chart" | sort -u)
fail=0
for app in $apps; do
    only_compose=$(comm -23 <(grep "^$app " "$work/compose" | cut -d' ' -f2) <(grep "^$app " "$work/chart" | cut -d' ' -f2) | paste -sd, - | sed 's/,/, /g')
    only_chart=$(comm -13 <(grep "^$app " "$work/compose" | cut -d' ' -f2) <(grep "^$app " "$work/chart" | cut -d' ' -f2) | paste -sd, - | sed 's/,/, /g')
    if [[ -n $only_compose || -n $only_chart ]]; then
        echo "$app: only in compose: ${only_compose:--} / only in chart: ${only_chart:--}"
        fail=1
    fi
done
[[ $fail -eq 0 ]] || exit 1
echo "CHART ENV OK: $(echo "$apps_in_chart" | grep -c .) apps"
