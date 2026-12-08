#!/usr/bin/env bash
# End-to-end check against a running stack. Usage: scripts/smoke.sh [base_url]
set -euo pipefail

BASE_URL="${1:-http://localhost:8080}"
TIMEOUT_SECONDS=90
BODY="$(mktemp)"
trap 'rm -f "$BODY"' EXIT

fail() {
    echo "SMOKE FAILED: $*" >&2
    exit 1
}

# request EXPECTED_STATUS METHOD PATH [JSON]; leaves the response body in $BODY
request() {
    local expected=$1 method=$2 path=$3 data=${4:-}
    local args=(-sS --max-time 10 -o "$BODY" -w '%{http_code}' -X "$method")
    if [[ -n $data ]]; then
        args+=(-H 'Content-Type: application/json' -d "$data")
    fi
    local status
    status=$(curl "${args[@]}" "$BASE_URL$path") || fail "$method $path: no response"
    [[ $status == "$expected" ]] || fail "$method $path: expected $expected, got $status: $(cat "$BODY")"
}

echo "Waiting for $BASE_URL/actuator/health"
deadline=$((SECONDS + TIMEOUT_SECONDS))
until curl -fsS --max-time 5 "$BASE_URL/actuator/health" 2>/dev/null | jq -e '.status == "UP"' >/dev/null 2>&1; do
    ((SECONDS < deadline)) || fail "health is not UP after ${TIMEOUT_SECONDS}s"
    sleep 2
done

slug="smoke-$(date +%s)"
request 201 POST /api/shops "{\"name\":\"Smoke shop\",\"slug\":\"$slug\"}"
shop_id=$(jq -r .id "$BODY")

request 201 POST /api/products "{\"shopId\":\"$shop_id\",\"name\":\"Smoke product\",\"price\":19.99}"

request 200 GET "/api/products?shopId=$shop_id"
jq -e '.totalElements == 1' "$BODY" >/dev/null || fail "expected exactly 1 product: $(cat "$BODY")"

request 404 GET "/api/shops/$(cat /proc/sys/kernel/random/uuid)"

echo "SMOKE OK"
