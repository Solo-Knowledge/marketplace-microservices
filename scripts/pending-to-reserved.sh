#!/usr/bin/env bash
# Time from PENDING to RESERVED (two trips through the outbox: ReserveStock out, StockReserved back).
# Taken from the order service's OrderReserved messages: updatedAt (moment of the reservation) - createdAt.
# Those messages are the order service's outbox rows (kept 24 h after sending), so SQL reads them directly.
# Usage:
#   scripts/pending-to-reserved.sh [N]                  idle: N checkouts one after the other (default 50), then the figures
#   scripts/pending-to-reserved.sh --shop NAME [MIN]    figures for the orders of shop NAME placed in the last MIN minutes
#                                                       (default 30), e.g. --shop 'Load test' right after run-baseline.sh
set -euo pipefail

cd "$(dirname "$0")/.."
BASE_URL="${BASE_URL:-http://localhost:8080}"
KEYCLOAK_URL="${KEYCLOAK_URL:-http://localhost:8180}"
FAIL_PREFIX="MEASURE FAILED"
source scripts/lib.sh
require_compose

report() {
    local shop=$1 minutes=$2
    docker compose exec -T postgres psql -U orders -d orders -v shop="$shop" -v minutes="$minutes" -f - <<'SQL'
SELECT count(*) AS n,
       round((percentile_cont(0.5)  WITHIN GROUP (ORDER BY ms))::numeric, 1) AS p50_ms,
       round((percentile_cont(0.95) WITHIN GROUP (ORDER BY ms))::numeric, 1) AS p95_ms,
       round((percentile_cont(0.99) WITHIN GROUP (ORDER BY ms))::numeric, 1) AS p99_ms,
       round(min(ms)::numeric, 1) AS min_ms,
       round(max(ms)::numeric, 1) AS max_ms
FROM (SELECT EXTRACT(EPOCH FROM ((payload->>'updatedAt')::timestamptz - (payload->>'createdAt')::timestamptz)) * 1000 AS ms
      FROM outbox
      WHERE type = 'OrderReserved' AND payload->>'shopName' = :'shop'
        AND (payload->>'createdAt')::timestamptz > now() - make_interval(mins => :minutes)) t;
SQL
}

if [[ ${1:-} == --shop ]]; then
    [[ -n ${2:-} ]] || fail "--shop needs a shop name"
    report "$2" "${3:-30}"
    exit 0
fi

count=${1:-50}
seller=$(token seller1) || fail "no token for seller1"
buyer=$(token buyer2) || fail "no token for buyer2"

shop="Idle $(date +%s)"
request 201 POST /api/shops "$seller" "{\"name\":\"$shop\",\"slug\":\"idle-$(date +%s)\"}"
shop_id=$(jq -r .id "$BODY")
request 201 POST /api/products "$seller" "{\"shopId\":\"$shop_id\",\"name\":\"Idle probe\",\"price\":1.00}"
product=$(jq -r .id "$BODY")
set_stock "$seller" "$product" $((count + 10))

request 200 GET /api/cart "$buyer"
for leftover in $(jq -r '.items[].productId' "$BODY"); do
    request 204 DELETE "/api/cart/items/$leftover" "$buyer"
done

echo "$count checkouts one after the other in shop '$shop' (buyer2)"
for ((i = 1; i <= count; i++)); do
    request 200 PUT "/api/cart/items/$product" "$buyer" '{"quantity":1}'
    request 200 POST /api/checkout "$buyer"
    order_id=$(jq -r '.orders[0].orderId' "$BODY")
    wait_status "$order_id" RESERVED "$buyer"
    wait_cart_empty_of "$product" "$buyer"
    sleep 0.5
done

report "$shop" 60
