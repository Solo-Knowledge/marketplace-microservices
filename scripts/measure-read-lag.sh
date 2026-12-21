#!/usr/bin/env bash
# Read lag of order-query: from the moment POST /api/checkout answers to the first GET /api/orders/{id} that
# returns 200 (the read model has the order). GET runs back to back, so the resolution is the time of one GET,
# which is printed too. Idle system: one checkout at a time.
# Usage: scripts/measure-read-lag.sh [N]    N checkouts (default 50)
set -euo pipefail

cd "$(dirname "$0")/.."
BASE_URL="${BASE_URL:-http://localhost:8080}"
KEYCLOAK_URL="${KEYCLOAK_URL:-http://localhost:8180}"
FAIL_PREFIX="MEASURE FAILED"
source scripts/lib.sh

count=${1:-50}
seller=$(token seller1) || fail "no token for seller1"
buyer=$(token buyer2) || fail "no token for buyer2"

shop="Lag $(date +%s)"
request 201 POST /api/shops "$seller" "{\"name\":\"$shop\",\"slug\":\"lag-$(date +%s)\"}"
shop_id=$(jq -r .id "$BODY")
request 201 POST /api/products "$seller" "{\"shopId\":\"$shop_id\",\"name\":\"Lag probe\",\"price\":1.00}"
product=$(jq -r .id "$BODY")
set_stock "$seller" "$product" $((count + 10))

request 200 GET /api/cart "$buyer"
for leftover in $(jq -r '.items[].productId' "$BODY"); do
    request 204 DELETE "/api/cart/items/$leftover" "$buyer"
done

# now_us: microseconds since the epoch ($EPOCHREALTIME uses the locale's decimal separator)
now_us() {
    local t=$EPOCHREALTIME
    echo "${t/[.,]/}"
}

echo "$count checkouts one after the other in shop '$shop' (buyer2)"
lags=() gets=()
for ((i = 1; i <= count; i++)); do
    request 200 PUT "/api/cart/items/$product" "$buyer" '{"quantity":1}'
    request 200 POST /api/checkout "$buyer"
    start=$(now_us)
    order_id=$(jq -r '.orders[0].orderId' "$BODY")
    deadline=$((start + 10000000))
    while :; do
        read -r status seconds < <(curl -sS --max-time 10 -o /dev/null -w '%{http_code} %{time_total}\n' \
            -H "Authorization: Bearer $buyer" "$BASE_URL/api/orders/$order_id")
        now=$(now_us)
        [[ $status == 200 ]] && break
        ((now < deadline)) || fail "order $order_id not readable 10 s after checkout (last status $status)"
    done
    lags+=("$(((now - start) / 1000))")
    gets+=("$seconds")
    wait_cart_empty_of "$product" "$buyer"
    sleep 0.5
done

percentile() { # P < sorted numbers on stdin
    awk -v p="$1" '{ v[NR] = $1 } END { i = int(NR * p + 0.999999); if (i < 1) i = 1; print v[i] }'
}
sorted=$(printf '%s\n' "${lags[@]}" | sort -n)
p50=$(percentile 0.5 <<<"$sorted")
p95=$(percentile 0.95 <<<"$sorted")
max=$(tail -n 1 <<<"$sorted")
get_ms=$(printf '%s\n' "${gets[@]}" | sort -n | awk '{ v[NR] = $1 * 1000 } END { printf "%.0f", v[int((NR + 1) / 2)] }')
echo "One successful GET takes a median of ${get_ms} ms (resolution of the figures below)"
echo "READ LAG: n=$count p50=${p50}ms p95=${p95}ms max=${max}ms"
