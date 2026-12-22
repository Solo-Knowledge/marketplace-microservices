#!/usr/bin/env bash
# M1 (phase 3): the payment timed out and the order was cancelled although the money was taken.
# Since phase 4b: same merchantTxnId resent, charged once, order PAID.
# Scenario: the wallet answers 5 s late (Toxiproxy latency on the downstream direction only), so it debits
# at once but payment gives up waiting after 2 s and tries again with the same merchantTxnId. While the wallet
# is still slow the script checks that the buyer was charged once and the order is still PAYING; then the
# latency is removed, the order reaches PAID and nothing is charged again.
# Usage: scripts/demo-payment-timeout.sh   (needs the stack running; uses user buyer20)
# On exit: `docker compose up -d order payment gateway` puts order, payment and the gateway back on their
# default settings (no Toxiproxy in between),
# and the wallet toxics are removed.
set -euo pipefail

cd "$(dirname "$0")/.."
BASE_URL="${BASE_URL:-http://localhost:8080}"
KEYCLOAK_URL="${KEYCLOAK_URL:-http://localhost:8180}"
ORDER_URL="${ORDER_URL:-http://localhost:8084}"
PAYMENT_URL="${PAYMENT_URL:-http://localhost:8083}"
FAIL_PREFIX="M1 FAILED"
source scripts/lib.sh
require_compose

restore() {
    (toxic_clear wallet) || true
    docker compose up -d order payment gateway
}
trap 'restore; rm -f "$BODY"' EXIT

chaos_up
wait_healthy "$ORDER_URL" 180
wait_healthy "$PAYMENT_URL" 180
toxic_clear wallet

seller=$(token seller1) || fail "no token for seller1"
buyer=$(token buyer20) || fail "no token for buyer20"
buyer_sub=$(sub_of "$buyer")
wait_order_routed "$buyer"
wait_order_query_routed "$buyer"

run="m1-$(date +%s)"
request 201 POST /api/shops "$seller" "{\"name\":\"M1 shop\",\"slug\":\"$run\"}"
shop=$(jq -r .id "$BODY")
request 201 POST /api/products "$seller" "{\"shopId\":\"$shop\",\"name\":\"M1 item\",\"price\":14.00}"
product=$(jq -r .id "$BODY")
set_stock "$seller" "$product" 5

request 200 GET /api/cart "$buyer"
for leftover in $(jq -r '.items[].productId' "$BODY"); do
    request 204 DELETE "/api/cart/items/$leftover" "$buyer"
done
request 200 PUT "/api/cart/items/$product" "$buyer" '{"quantity":1}'
request 200 POST /api/checkout "$buyer"
order=$(jq -r '.orders[0].orderId' "$BODY")
wait_status "$order" RESERVED "$buyer"
wait_cart_empty_of "$product" "$buyer"
request 200 GET "/api/orders/$order" "$buyer"
total=$(jq -r .total "$BODY")

before=$(wallet_balance "$buyer_sub")
top_up "$buyer_sub" "$total" >/dev/null
debits_before=$(debits_of "$buyer_sub")
expected=$before

toxic_latency wallet 5000 downstream
request 202 POST "/api/orders/$order/pay" "$buyer"

tries_of() {
    docker compose exec -T postgres psql -U payment -d payment -tA \
        -c "SELECT coalesce(max(tries), 0) FROM payment_attempts WHERE order_id = '$order'"
}
deadline=$((SECONDS + 90))
until (($(tries_of) >= 2)); do
    ((SECONDS < deadline)) || fail "payment did not reach 2 tries"
    sleep 1
done
tries=$(tries_of)
wait_status "$order" PAYING "$buyer"
debits=$(debits_of "$buyer_sub")
((debits == debits_before + 1)) || fail "expected 1 new debit while the wallet is slow, got $((debits - debits_before))"
balance=$(wallet_balance "$buyer_sub")
amount_eq "$balance" "$expected" || fail "balance while slow: expected $expected, got $balance"
echo "wallet debited once, payment still waiting: tries=$tries"

toxic_clear wallet
wait_status "$order" PAID "$buyer" 60
balance=$(wallet_balance "$buyer_sub")
amount_eq "$balance" "$expected" || fail "balance after PAID: expected $expected, got $balance"
debits=$(debits_of "$buyer_sub")
((debits == debits_before + 1)) || fail "debits changed after the latency was removed: $((debits - debits_before))"
echo "M1 OK"
