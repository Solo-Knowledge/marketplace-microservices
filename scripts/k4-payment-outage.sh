#!/usr/bin/env bash
# K4: a payment survives an outage of the payment service or of the wallet, and the buyer is charged once.
# (a) payment is stopped before the buyer pays; the order stays PAYING past the 30 s deadline (a payment
#     in progress does not expire); when payment starts again the order reaches PAID within 120 s,
#     the balance drops by the order total once, and the wallet stores one debit.
# (b) the Toxiproxy proxy in front of the wallet is cut; payment keeps retrying with the same merchantTxnId
#     (tries >= 3); when the proxy is enabled again the order reaches PAID within 60 s, charged once.
# (c) k3d only: payment is killed right after the pay request is accepted; the new pod finishes the payment
#     within 120 s, charged once.
# Usage: scripts/k4-payment-outage.sh   (needs the stack running; uses user buyer20; STACK=k3d for the cluster)
# On exit: Compose gets `docker compose up -d order payment gateway` (default settings, no Toxiproxy in
# between); k3d rolls the release back to its revision before the script. The `wallet` proxy is enabled again.
set -euo pipefail

cd "$(dirname "$0")/.."
BASE_URL="${BASE_URL:-http://localhost:8080}"
KEYCLOAK_URL="${KEYCLOAK_URL:-http://localhost:8180}"
ORDER_URL="${ORDER_URL:-http://localhost:8084}"
PAYMENT_URL="${PAYMENT_URL:-http://localhost:8083}"
FAIL_PREFIX="K4 FAILED"
source scripts/lib.sh

restore() {
    (toxic_proxy_enabled wallet true) || true
    if on_k3d; then
        k3d_restore
    else
        docker compose up -d order payment gateway
    fi
}
trap 'restore; rm -f "$BODY"' EXIT

if on_k3d; then
    chaos_up --set apps.order.env.ORDER_PAYMENT_DEADLINE=30s
else
    ORDER_PAYMENT_DEADLINE=30s chaos_up
fi
wait_healthy "$ORDER_URL" 180
wait_healthy "$PAYMENT_URL" 180
toxic_proxy_enabled wallet true

seller=$(token seller1) || fail "no token for seller1"
buyer=$(token buyer20) || fail "no token for buyer20"
buyer_sub=$(sub_of "$buyer")
wait_order_routed "$buyer"
wait_order_query_routed "$buyer"

run="k4-$(date +%s)"
request 201 POST /api/shops "$seller" "{\"name\":\"K4 shop\",\"slug\":\"$run\"}"
shop=$(jq -r .id "$BODY")

request 200 GET /api/cart "$buyer"
for leftover in $(jq -r '.items[].productId' "$BODY"); do
    request 204 DELETE "/api/cart/items/$leftover" "$buyer"
done

# reserved_order LABEL PRICE: new product and a RESERVED order of one unit; sets ORDER_ID
reserved_order() {
    request 201 POST /api/products "$seller" "{\"shopId\":\"$shop\",\"name\":\"K4 $1\",\"price\":$2}"
    local product
    product=$(jq -r .id "$BODY")
    set_stock "$seller" "$product" 5
    request 200 PUT "/api/cart/items/$product" "$buyer" '{"quantity":1}'
    request 200 POST /api/checkout "$buyer"
    ORDER_ID=$(jq -r '.orders[0].orderId' "$BODY")
    wait_status "$ORDER_ID" RESERVED "$buyer"
    wait_cart_empty_of "$product" "$buyer"
}

# order_total ORDER_ID
order_total() {
    request 200 GET "/api/orders/$1" "$buyer"
    jq -r .total "$BODY"
}

# attempt_tries ORDER_ID: payment_attempts.tries of the order (0 when there is no row yet)
attempt_tries() {
    local tries
    tries=$(sql payment "SELECT coalesce(max(tries), 0) FROM payment_attempts WHERE order_id = '$1'")
    echo "${tries:-0}"
}

# check_charged_once ORDER_ID TOTAL BALANCE_BEFORE_TOPUP DEBITS_BEFORE_PAY: balance went down by the total, one new debit
check_charged_once() {
    local balance debits
    balance=$(wallet_balance "$buyer_sub")
    amount_eq "$balance" "$3" || fail "balance after paying: expected $3, got $balance"
    debits=$(debits_of "$buyer_sub")
    ((debits == $4 + 1)) || fail "expected 1 new debit, got $((debits - $4))"
}

echo "(a) payment is down when the buyer pays"
reserved_order a 12.00
order_a=$ORDER_ID
total=$(order_total "$order_a")
before=$(wallet_balance "$buyer_sub")
top_up "$buyer_sub" "$total" >/dev/null
debits_before=$(debits_of "$buyer_sub")
stack_stop payment
request 202 POST "/api/orders/$order_a/pay" "$buyer"
expect '.status == "PAYING"'
echo "Sleeping 40 s, past the 30 s deadline"
sleep 40
wait_status "$order_a" PAYING "$buyer"
stack_start payment
started=$SECONDS
wait_status "$order_a" PAID "$buyer" 120
echo "recovered $((SECONDS - started)) s after payment started"
check_charged_once "$order_a" "$total" "$before" "$debits_before"

echo "(b) the wallet is unreachable"
reserved_order b 13.00
order_b=$ORDER_ID
total=$(order_total "$order_b")
before=$(wallet_balance "$buyer_sub")
top_up "$buyer_sub" "$total" >/dev/null
debits_before=$(debits_of "$buyer_sub")
toxic_proxy_enabled wallet false
request 202 POST "/api/orders/$order_b/pay" "$buyer"
deadline=$((SECONDS + 120))
until (($(attempt_tries "$order_b") >= 3)); do
    ((SECONDS < deadline)) || fail "payment of $order_b did not reach 3 tries"
    sleep 1
done
tries=$(attempt_tries "$order_b")
wait_status "$order_b" PAYING "$buyer"
toxic_proxy_enabled wallet true
back=$SECONDS
wait_status "$order_b" PAID "$buyer" 60
echo "tries before the wallet came back: $tries"
echo "recovered $((SECONDS - back)) s after the wallet came back"
check_charged_once "$order_b" "$total" "$before" "$debits_before"
if on_k3d; then
    echo "(c) payment is killed right after the buyer pays"
    reserved_order c 14.00
    order_c=$ORDER_ID
    total=$(order_total "$order_c")
    before=$(wallet_balance "$buyer_sub")
    top_up "$buyer_sub" "$total" >/dev/null
    debits_before=$(debits_of "$buyer_sub")
    request 202 POST "/api/orders/$order_c/pay" "$buyer"
    stack_kill payment
    killed=$SECONDS
    wait_status "$order_c" PAID "$buyer" 120
    echo "recovered $((SECONDS - killed)) s after the pod was deleted"
    check_charged_once "$order_c" "$total" "$before" "$debits_before"
fi
echo "K4 OK"
