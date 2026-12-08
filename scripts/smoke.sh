#!/usr/bin/env bash
# End-to-end check against a running stack. Usage: scripts/smoke.sh [base_url] [keycloak_url]
set -euo pipefail

BASE_URL="${1:-http://localhost:8080}"
KEYCLOAK_URL="${2:-http://localhost:8180}"
TIMEOUT_SECONDS=90
BODY="$(mktemp)"
trap 'rm -f "$BODY"' EXIT

fail() {
    echo "SMOKE FAILED: $*" >&2
    exit 1
}

# token USER: demo users have their user name as password (see keycloak/marketplace-realm.json)
token() {
    curl -fsS --max-time 10 "$KEYCLOAK_URL/realms/marketplace/protocol/openid-connect/token" \
        -d grant_type=password -d client_id=marketplace-cli -d "username=$1" -d "password=$1" |
        jq -er .access_token
}

# request EXPECTED_STATUS METHOD PATH [TOKEN] [JSON]; leaves the response body in $BODY
request() {
    local expected=$1 method=$2 path=$3 bearer=${4:-} data=${5:-}
    local args=(-sS --max-time 10 -o "$BODY" -w '%{http_code}' -X "$method")
    if [[ -n $bearer ]]; then
        args+=(-H "Authorization: Bearer $bearer")
    fi
    if [[ -n $data ]]; then
        args+=(-H 'Content-Type: application/json' -d "$data")
    fi
    local status
    status=$(curl "${args[@]}" "$BASE_URL$path") || fail "$method $path: no response"
    [[ $status == "$expected" ]] || fail "$method $path: expected $expected, got $status: $(cat "$BODY")"
}

# expect JQ_FILTER: the last response body must satisfy it
expect() {
    jq -e "$1" "$BODY" >/dev/null || fail "expected $1, got: $(cat "$BODY")"
}

# set_stock TOKEN PRODUCT_ID QUANTITY: the stock item appears shortly after the product does
set_stock() {
    local deadline=$((SECONDS + 15))
    until curl -fsS --max-time 5 -o /dev/null "$BASE_URL/api/inventory/$2" 2>/dev/null; do
        ((SECONDS < deadline)) || fail "no stock item for product $2"
        sleep 1
    done
    request 200 PUT "/api/inventory/$2" "$1" "{\"available\":$3}"
}

echo "Waiting for $BASE_URL/actuator/health"
deadline=$((SECONDS + TIMEOUT_SECONDS))
until curl -fsS --max-time 5 "$BASE_URL/actuator/health" 2>/dev/null | jq -e '.status == "UP"' >/dev/null 2>&1; do
    ((SECONDS < deadline)) || fail "health is not UP after ${TIMEOUT_SECONDS}s"
    sleep 2
done

seller=$(token seller1) || fail "no token for seller1"
buyer=$(token buyer1) || fail "no token for buyer1"

echo "Anonymous and wrong-role requests are rejected"
request 401 POST /api/shops "" '{"name":"No token","slug":"no-token"}'
request 403 POST /api/shops "$buyer" '{"name":"Buyer","slug":"buyer-shop"}'

echo "Seller creates two shops with one product each"
run="smoke-$(date +%s)"
request 201 POST /api/shops "$seller" "{\"name\":\"Cheap shop\",\"slug\":\"$run-a\"}"
shop_a=$(jq -r .id "$BODY")
request 201 POST /api/shops "$seller" "{\"name\":\"Pricey shop\",\"slug\":\"$run-b\"}"
shop_b=$(jq -r .id "$BODY")
request 201 POST /api/products "$seller" "{\"shopId\":\"$shop_a\",\"name\":\"Cheap\",\"price\":19.99}"
product_a=$(jq -r .id "$BODY")
# Above the fake card limit, so paying for it is declined.
request 201 POST /api/products "$seller" "{\"shopId\":\"$shop_b\",\"name\":\"Pricey\",\"price\":20000.00}"
product_b=$(jq -r .id "$BODY")
set_stock "$seller" "$product_a" 5
set_stock "$seller" "$product_b" 5

echo "Buyer checks out a cart spanning both shops"
# Earlier runs leave declined items behind.
request 200 GET /api/cart "$buyer"
for leftover in $(jq -r '.items[].productId' "$BODY"); do
    request 204 DELETE "/api/cart/items/$leftover" "$buyer"
done
request 200 PUT "/api/cart/items/$product_a" "$buyer" '{"quantity":2}'
request 200 PUT "/api/cart/items/$product_b" "$buyer" '{"quantity":1}'
request 200 POST /api/checkout "$buyer"
expect '.checkoutId != null and (.orders | length) == 2'
expect ".orders[] | select(.shopId == \"$shop_a\") | .status == \"PAID\""
expect ".orders[] | select(.shopId == \"$shop_b\") | .status == \"CANCELLED\" and .cancelReason == \"PAYMENT_DECLINED\""
checkout_id=$(jq -r .checkoutId "$BODY")
paid_order=$(jq -r ".orders[] | select(.shopId == \"$shop_a\") | .orderId" "$BODY")

request 200 GET "/api/orders/$paid_order" "$buyer"
expect ".checkoutId == \"$checkout_id\""
request 200 GET "/api/inventory/$product_a"
expect '.available == 3'
request 200 GET "/api/inventory/$product_b"
expect '.available == 5'
request 200 GET /api/cart "$buyer"
expect "[.items[].productId] == [\"$product_b\"]"

echo "Seller confirms the paid order"
request 200 POST "/api/orders/$paid_order/confirm" "$seller"
expect '.status == "SELLER_CONFIRMED"'

echo "SMOKE OK"
