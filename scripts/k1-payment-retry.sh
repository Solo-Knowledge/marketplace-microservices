#!/usr/bin/env bash
# K1: a payment declined for lack of funds can be retried, and an unpaid order expires.
# Part 1: the buyer pays an order that costs 10.00 more than the wallet holds; the wallet declines
#   (INSUFFICIENT_FUNDS), the order goes back to RESERVED; after a 10.00 top-up the second payment
#   succeeds. The wallet stores exactly two debits (one failed, one succeeded, two merchantTxnIds).
# Part 2: a second order is left unpaid; with a 30 s payment deadline it must reach CANCELLED with
#   cancelReason PAYMENT_EXPIRED within 60 s, and its stock must come back within 30 s.
# Usage: scripts/k1-payment-retry.sh   (needs the stack running; uses user buyer19)
# On exit: `docker compose up -d order payment` puts order and payment back on their default settings
# (15 minute deadline, payment calls wallet-provider directly).
set -euo pipefail

cd "$(dirname "$0")/.."
BASE_URL="${BASE_URL:-http://localhost:8080}"
KEYCLOAK_URL="${KEYCLOAK_URL:-http://localhost:8180}"
ORDER_URL="${ORDER_URL:-http://localhost:8084}"
FAIL_PREFIX="K1 FAILED"
source scripts/lib.sh
require_compose

restore() {
    docker compose up -d order payment
}
trap 'restore; rm -f "$BODY"' EXIT

ORDER_PAYMENT_DEADLINE=30s docker compose up -d order
wait_healthy "$ORDER_URL" 180

seller=$(token seller1) || fail "no token for seller1"
buyer=$(token buyer19) || fail "no token for buyer19"
buyer_sub=$(sub_of "$buyer")
wait_order_routed "$buyer"
wait_order_query_routed "$buyer"

run="k1-$(date +%s)"
request 201 POST /api/shops "$seller" "{\"name\":\"K1 shop\",\"slug\":\"$run\"}"
shop=$(jq -r .id "$BODY")

# Earlier runs leave items in the cart.
request 200 GET /api/cart "$buyer"
for leftover in $(jq -r '.items[].productId' "$BODY"); do
    request 204 DELETE "/api/cart/items/$leftover" "$buyer"
done

# checkout_of PRODUCT_ID: puts one unit in the cart, checks out; sets ORDER_ID
checkout_of() {
    request 200 PUT "/api/cart/items/$1" "$buyer" '{"quantity":1}'
    request 200 POST /api/checkout "$buyer"
    ORDER_ID=$(jq -r '.orders[0].orderId' "$BODY")
    wait_status "$ORDER_ID" RESERVED "$buyer"
    wait_cart_empty_of "$1" "$buyer"
}

echo "Part 1: decline, top-up, retry"
b0=$(wallet_balance "$buyer_sub")
price=$(jq -n "(($b0 + 10.00) * 100 | round) / 100")
request 201 POST /api/products "$seller" "{\"shopId\":\"$shop\",\"name\":\"K1 pricey\",\"price\":$price}"
product_1=$(jq -r .id "$BODY")
set_stock "$seller" "$product_1" 5
checkout_of "$product_1"
order_1=$ORDER_ID
request 200 GET "/api/orders/$order_1" "$buyer"
total=$(jq -r .total "$BODY")

debits_before=$(debits_of "$buyer_sub")
request 202 POST "/api/orders/$order_1/pay" "$buyer"
deadline=$((SECONDS + 30))
until request 200 GET "/api/orders/$order_1" "$buyer" && jq -e '.status == "RESERVED" and .paymentFailure == "INSUFFICIENT_FUNDS"' "$BODY" >/dev/null; do
    ((SECONDS < deadline)) || fail "order $order_1 was not declined with INSUFFICIENT_FUNDS: $(cat "$BODY")"
    sleep 0.5
done
echo "declined: balance $b0, order $total"

top_up "$buyer_sub" 10.00 >/dev/null
request 202 POST "/api/orders/$order_1/pay" "$buyer"
wait_status "$order_1" PAID "$buyer" 60
balance=$(wallet_balance "$buyer_sub")
amount_eq "$balance" 0 || fail "balance after the retry: expected 0, got $balance"
debits_after=$(debits_of "$buyer_sub")
((debits_after == debits_before + 2)) || fail "expected 2 new debits, got $((debits_after - debits_before))"
echo "retry paid: balance $balance, debits +2"

echo "Part 2: an unpaid order expires"
request 201 POST /api/products "$seller" "{\"shopId\":\"$shop\",\"name\":\"K1 cheap\",\"price\":5.00}"
product_2=$(jq -r .id "$BODY")
set_stock "$seller" "$product_2" 5
checkout_of "$product_2"
order_2=$ORDER_ID
reserved_at=$SECONDS
wait_status "$order_2" CANCELLED "$buyer" 60
cancelled_after=$((SECONDS - reserved_at))
expect '.cancelReason == "PAYMENT_EXPIRED"'
deadline=$((SECONDS + 30))
until [[ $(call GET "/api/inventory/$product_2") == 200 ]] && jq -e '.available == 5' "$BODY" >/dev/null; do
    ((SECONDS < deadline)) || fail "stock of $product_2 did not return to 5: $(cat "$BODY")"
    sleep 0.5
done
echo "expired: RESERVED to CANCELLED in $cancelled_after s, stock back to 5"
echo "K1 OK"
