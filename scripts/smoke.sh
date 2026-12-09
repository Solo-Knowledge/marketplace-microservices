#!/usr/bin/env bash
# End-to-end check against a running stack, through the gateway.
# Usage: scripts/smoke.sh [base_url] [keycloak_url] [web_url] [inventory_url] [payment_url] [monolith_url] [order_url]
set -euo pipefail

BASE_URL="${1:-http://localhost:8080}"
KEYCLOAK_URL="${2:-http://localhost:8180}"
WEB_URL="${3:-http://localhost:8081}"
INVENTORY_URL="${4:-http://localhost:8082}"
PAYMENT_URL="${5:-http://localhost:8083}"
MONOLITH_URL="${6:-http://localhost:8090}"
ORDER_URL="${7:-http://localhost:8084}"
TIMEOUT_SECONDS=90
FAIL_PREFIX="SMOKE FAILED"
source "$(dirname "$0")/lib.sh"

wait_healthy "$BASE_URL" "$TIMEOUT_SECONDS"
wait_healthy "$MONOLITH_URL" "$TIMEOUT_SECONDS"
wait_healthy "$INVENTORY_URL" "$TIMEOUT_SECONDS"
wait_healthy "$PAYMENT_URL" "$TIMEOUT_SECONDS"
wait_healthy "$ORDER_URL" "$TIMEOUT_SECONDS"
wait_healthy "$WEB_URL" "$TIMEOUT_SECONDS"

seller=$(token seller1) || fail "no token for seller1"
buyer=$(token buyer1) || fail "no token for buyer1"

echo "Anonymous and wrong-role requests are rejected"
request 401 POST /api/shops "" '{"name":"No token","slug":"no-token"}'
request 403 POST /api/shops "$buyer" '{"name":"Buyer","slug":"buyer-shop"}'

echo "Internal endpoints: absent behind the gateway, closed to user tokens on the service itself"
request 404 GET /internal/carts/x "$buyer"
status=$(curl -sS --max-time 10 -o "$BODY" -w '%{http_code}' -H "Authorization: Bearer $buyer" \
    "$MONOLITH_URL/internal/carts/x") || fail "GET $MONOLITH_URL/internal/carts/x: no response"
[[ $status == 403 ]] || fail "GET $MONOLITH_URL/internal/carts/x as buyer: expected 403, got $status"

echo "Seller creates two shops with one product each"
run="smoke-$(date +%s)"
request 201 POST /api/shops "$seller" "{\"name\":\"Cheap shop\",\"slug\":\"$run-a\"}"
shop_a=$(jq -r .id "$BODY")
request 201 POST /api/shops "$seller" "{\"name\":\"Pricey shop\",\"slug\":\"$run-b\"}"
shop_b=$(jq -r .id "$BODY")
request 201 POST /api/products "$seller" "{\"shopId\":\"$shop_a\",\"name\":\"Cheap\",\"price\":19.99}"
product_a=$(jq -r .id "$BODY")
# Above the fake wallet limit (phase 4a), so paying for it is declined.
request 201 POST /api/products "$seller" "{\"shopId\":\"$shop_b\",\"name\":\"Pricey\",\"price\":20000.00}"
product_b=$(jq -r .id "$BODY")
set_stock "$seller" "$product_a" 5
set_stock "$seller" "$product_b" 5

echo "Buyer checks out a cart spanning both shops; stock is reserved asynchronously"
# Earlier runs leave items behind.
request 200 GET /api/cart "$buyer"
for leftover in $(jq -r '.items[].productId' "$BODY"); do
    request 204 DELETE "/api/cart/items/$leftover" "$buyer"
done
request 200 PUT "/api/cart/items/$product_a" "$buyer" '{"quantity":2}'
request 200 PUT "/api/cart/items/$product_b" "$buyer" '{"quantity":1}'
request 200 POST /api/checkout "$buyer"
expect '.checkoutId != null and (.orders | length) == 2'
expect '[.orders[].status] == ["PENDING", "PENDING"]'
expect ".orders[] | select(.shopId == \"$shop_a\") | .status == \"PENDING\""
expect ".orders[] | select(.shopId == \"$shop_b\") | .status == \"PENDING\""
checkout_id=$(jq -r .checkoutId "$BODY")
order_a=$(jq -r ".orders[] | select(.shopId == \"$shop_a\") | .orderId" "$BODY")
order_b=$(jq -r ".orders[] | select(.shopId == \"$shop_b\") | .orderId" "$BODY")

wait_status "$order_a" RESERVED "$buyer"
wait_status "$order_b" RESERVED "$buyer"
request 200 GET "/api/orders/$order_a" "$buyer"
expect ".checkoutId == \"$checkout_id\""
request 200 GET "/api/orders/$order_b" "$buyer"
expect ".checkoutId == \"$checkout_id\""
wait_cart_empty_of "$product_a" "$buyer"
wait_cart_empty_of "$product_b" "$buyer"

echo "Buyer pays order A"
request 202 POST "/api/orders/$order_a/pay" "$buyer"
wait_status "$order_a" PAID "$buyer"
request 200 GET "/api/inventory/$product_a"
expect '.available == 3'

echo "Paying order B is declined and the order goes back to RESERVED"
request 202 POST "/api/orders/$order_b/pay" "$buyer"
wait_status "$order_b" RESERVED "$buyer" 30
# The status can read RESERVED before the attempt is made, so wait for the failure to show.
deadline=$((SECONDS + 30))
until request 200 GET "/api/orders/$order_b" "$buyer" && jq -e '.status == "RESERVED" and .paymentFailure == "INSUFFICIENT_FUNDS"' "$BODY" >/dev/null; do
    ((SECONDS < deadline)) || fail "order B has no INSUFFICIENT_FUNDS failure: $(cat "$BODY")"
    sleep 0.5
done

echo "Buyer cancels order B and the stock comes back"
request 200 POST "/api/orders/$order_b/cancel" "$buyer"
expect '.status == "CANCELLED" and .cancelReason == "BUYER_CANCELLED"'
deadline=$((SECONDS + 30))
until [[ $(call GET "/api/inventory/$product_b") == 200 ]] && jq -e '.available == 5' "$BODY" >/dev/null; do
    ((SECONDS < deadline)) || fail "stock of product B did not return to 5: $(cat "$BODY")"
    sleep 0.5
done

echo "Seller confirms the paid order"
request 200 POST "/api/orders/$order_a/confirm" "$seller"
expect '.status == "SELLER_CONFIRMED"'

echo "SMOKE OK"
