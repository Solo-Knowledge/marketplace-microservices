#!/usr/bin/env bash
# K5 in phase 4a: the same mixed load against a slow inventory service (5 s each way, Toxiproxy).
# Only the phase 3 "level 3" setup remains: 2 s timeouts, breakers, bulkhead and retry, platform threads.
# Checkout now goes to the order service, which does not call inventory synchronously: the finding
# to record is that checkout stays fast and answers PENDING while inventory is slow.
# Usage: scripts/k5-slow-inventory.sh [3]
# Load: RATE (requests/s, default 50), PRE_VUS (100), MAX_VUS (1000).
# Toxiproxy's host port is TOXIPROXY_API_PORT (default 8474); set it when 8474 is taken.
# Breaker states: gateway and order service (inventory has no breaker, so it exposes none).
# Result: scripts/k6/results/k5-level-3-phase-4.json at the default 50 req/s, k5-level-3-phase-4-rate-<RATE>.json
# at any other rate (so a run at 80 req/s does not overwrite the 50 req/s reference), with the breaker states
# sampled every 5 s. RESULT overrides the file name (without .json), e.g. RESULT=k5-level-3-phase-6.
set -euo pipefail

cd "$(dirname "$0")/.."
LEVEL="${1:-3}"
BASE_URL="${BASE_URL:-http://localhost:8080}"
KEYCLOAK_URL="${KEYCLOAK_URL:-http://localhost:8180}"
CATALOG_URL="${CATALOG_URL:-http://localhost:8089}"
ORDER_URL="${ORDER_URL:-http://localhost:8084}"
FAIL_PREFIX="K5 FAILED"
source scripts/lib.sh
require_compose

[[ $LEVEL == 3 ]] || fail "only level 3 remains in phase 4a (got $LEVEL)"
echo "Level 3: platform threads, inventory timeout 2s, breakers, bulkhead and retry"

export VIRTUAL_THREADS=false
export GATEWAY_INVENTORY_TIMEOUT=2s GATEWAY_BREAKER_ENABLED=true
chaos_up
# Recreated with the chaos settings; restarted so no earlier run's threads or breakers linger.
docker compose restart gateway
wait_healthy "$BASE_URL" 180
wait_healthy "$CATALOG_URL" 180
wait_healthy "$ORDER_URL" 180
bash scripts/seed-demo.sh "$BASE_URL" "$KEYCLOAK_URL" "$CATALOG_URL" >/dev/null

RATE="${RATE:-50}"
if [[ -n ${RESULT:-} ]]; then
    name="$RESULT"
else
    name="k5-level-3-phase-4"
    [[ $RATE == 50 ]] || name="$name-rate-$RATE"
fi
results="$PWD/scripts/k6/results"
result="$results/$name.json"
log="$results/$name.log"
mkdir -p "$results"
docker run --rm --network host --user "$(id -u):$(id -g)" \
    -e BASE_URL="$BASE_URL" -e KEYCLOAK_URL="$KEYCLOAK_URL" -e CATALOG_URL="$CATALOG_URL" \
    -e ORDER_URL="$ORDER_URL" -e TOXIPROXY_URL="$TOXIPROXY_URL" -e LEVEL=3 \
    -e RESULT="/results/$name.json" \
    -e RATE="$RATE" -e PRE_VUS="${PRE_VUS:-100}" -e MAX_VUS="${MAX_VUS:-1000}" \
    -v "$PWD/scripts/k6:/scripts:ro" -v "$results:/results" \
    grafana/k6:2.4.0 run --quiet /scripts/k5-slow-inventory.js 2>"$log"

# Breaker states, one sample every 5 s, into the result file.
sed -n 's/.*BREAKERS \({.*}\).*/\1/p' "$log" | sed 's/\\"/"/g' | jq -s 'sort_by(.second)' >"$results/breakers.tmp"
jq --slurpfile b "$results/breakers.tmp" '. + {breakers: $b[0]}' "$result" >"$result.tmp"
mv "$result.tmp" "$result"
rm -f "$results/breakers.tmp"
echo "Saved $result (k6 log: $log)"
echo "Back to normal mode: docker compose up -d --force-recreate gateway payment   (without GATEWAY_INVENTORY_URL and PAYMENT_WALLET_URL)"
