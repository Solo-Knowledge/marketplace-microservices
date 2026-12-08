#!/usr/bin/env bash
# K5 ladder: the same load against a slow inventory service, one protection level at a time.
# Usage: scripts/k5-slow-inventory.sh <1|2|3|4|virtual-no-resilience|virtual-no-timeout>
#   1  platform threads, no timeout (1h), no breaker/bulkhead/retry
#   2  platform threads, 2 s timeouts, no breaker
#   3  platform threads, 2 s timeouts, breakers, bulkhead and retry
#   4  virtual threads, 2 s timeouts, breakers, bulkhead and retry
#   virtual-no-resilience  virtual threads, 2 s timeouts, no breaker
#   virtual-no-timeout     virtual threads, no timeout (1h), no breaker: level 1 on virtual threads
# Load: RATE (requests/s, default 50), PRE_VUS (100), MAX_VUS (1000).
# Result: scripts/k6/results/k5-level-<level>.json, with the breaker states sampled every 5 s.
set -euo pipefail

cd "$(dirname "$0")/.."
LEVEL="${1:?usage: $0 <1|2|3|4|virtual-no-resilience|virtual-no-timeout>}"
BASE_URL="${BASE_URL:-http://localhost:8080}"
KEYCLOAK_URL="${KEYCLOAK_URL:-http://localhost:8180}"
MONOLITH_URL="${MONOLITH_URL:-http://localhost:8090}"
FAIL_PREFIX="K5 FAILED"
source scripts/lib.sh

case $LEVEL in
    1) virtual=false timeout=1h resilience=false ;;
    2) virtual=false timeout=2s resilience=false ;;
    3) virtual=false timeout=2s resilience=true ;;
    4) virtual=true timeout=2s resilience=true ;;
    virtual-no-resilience) virtual=true timeout=2s resilience=false ;;
    virtual-no-timeout) virtual=true timeout=1h resilience=false ;;
    *) fail "unknown level $LEVEL" ;;
esac
echo "Level $LEVEL: virtual threads $virtual, inventory timeout $timeout, resilience $resilience"

export VIRTUAL_THREADS=$virtual
export INVENTORY_READ_TIMEOUT=$timeout GATEWAY_INVENTORY_TIMEOUT=$timeout
export MARKETPLACE_RESILIENCE_ENABLED=$resilience GATEWAY_BREAKER_ENABLED=$resilience
chaos_up
# Recreated with this level's settings; restarted so no earlier run's threads or breakers linger.
docker compose restart monolith gateway
wait_healthy "$BASE_URL" 180
wait_healthy "$MONOLITH_URL" 180
bash scripts/seed-demo.sh "$BASE_URL" "$KEYCLOAK_URL" "$MONOLITH_URL" >/dev/null

results="$PWD/scripts/k6/results"
log="$results/k5-level-$LEVEL.log"
mkdir -p "$results"
docker run --rm --network host --user "$(id -u):$(id -g)" \
    -e BASE_URL="$BASE_URL" -e KEYCLOAK_URL="$KEYCLOAK_URL" -e MONOLITH_URL="$MONOLITH_URL" \
    -e TOXIPROXY_URL="$TOXIPROXY_URL" -e LEVEL="$LEVEL" \
    -e RATE="${RATE:-50}" -e PRE_VUS="${PRE_VUS:-100}" -e MAX_VUS="${MAX_VUS:-1000}" \
    -v "$PWD/scripts/k6:/scripts:ro" -v "$results:/results" \
    grafana/k6:2.4.0 run --quiet /scripts/k5-slow-inventory.js 2>"$log"

# Breaker states, one sample every 5 s, into the result file.
result="$results/k5-level-$LEVEL.json"
sed -n 's/.*BREAKERS \({.*}\).*/\1/p' "$log" | sed 's/\\"/"/g' | jq -s 'sort_by(.second)' >"$results/breakers.tmp"
jq --slurpfile b "$results/breakers.tmp" '. + {breakers: $b[0]}' "$result" >"$result.tmp"
mv "$result.tmp" "$result"
rm -f "$results/breakers.tmp"
echo "Saved $result (k6 log: $log)"
