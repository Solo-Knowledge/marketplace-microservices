#!/usr/bin/env bash
# M1 demo: payment succeeds but answers after the monolith's 2 s read timeout.
# The order is cancelled as PAYMENT_UNAVAILABLE while the payment service has recorded the charge:
# the inconsistency phase 3 accepts and phase 4 resolves. Leaves chaos mode on (no toxics).
# Usage: scripts/demo-payment-timeout.sh   (needs the stack built: docker compose up -d --build)
set -euo pipefail

cd "$(dirname "$0")/.."
BASE_URL="${BASE_URL:-http://localhost:8080}"
KEYCLOAK_URL="${KEYCLOAK_URL:-http://localhost:8180}"
MONOLITH_URL="${MONOLITH_URL:-http://localhost:8090}"
FAIL_PREFIX="DEMO FAILED"
source scripts/lib.sh

echo "Chaos mode on: the monolith reaches payment through Toxiproxy"
chaos_up
wait_healthy "$BASE_URL"
wait_healthy "$MONOLITH_URL"
bash scripts/seed-demo.sh "$BASE_URL" "$KEYCLOAK_URL" "$MONOLITH_URL" >/dev/null

# A plain product from the seed: seller2's notebook.
seller=$(token seller2) || fail "no token for seller2"
request 200 GET "/api/seller/shops?size=100" "$seller"
shop_id=$(jq -er '.content[] | select(.slug == "goc-sach") | .id' "$BODY") || fail "seed shop goc-sach not found"
request 200 GET "/api/products?shopId=$shop_id&size=100"
product_id=$(jq -er '.content[] | select(.name == "Sổ tay giấy dó") | .id' "$BODY") || fail "seed product not found"

buyer=$(token buyer1) || fail "no token for buyer1"
request 200 GET /api/cart "$buyer"
for leftover in $(jq -r '.items[].productId' "$BODY"); do
    request 204 DELETE "/api/cart/items/$leftover" "$buyer"
done
request 200 PUT "/api/cart/items/$product_id" "$buyer" '{"quantity":1}'

# Only the answer is late: the request reaches payment at once and the charge goes through.
echo "Payment answers 5 s late"
toxic_clear payment
toxic_latency payment 5000 downstream
trap 'toxic_clear payment; rm -f "$BODY"' EXIT

echo "buyer1 checks out"
request 200 POST /api/checkout "$buyer"
order_id=$(jq -er '.orders[0].orderId' "$BODY")
# The payment service finishes its side before the toxic delivers the answer.
sleep 6

request 200 GET "/api/orders/$order_id" "$buyer"
echo "Order $order_id: $(jq -r '"\(.status) / \(.cancelReason)"' "$BODY")"
echo "Payment row in the payment service:"
docker compose exec -T postgres psql -U payment -d payment \
    -c "SELECT order_id, amount, status FROM payments WHERE order_id = '$order_id'"

expect '.status == "CANCELLED" and .cancelReason == "PAYMENT_UNAVAILABLE"'
payment_status=$(docker compose exec -T postgres psql -U payment -d payment -tA \
    -c "SELECT status FROM payments WHERE order_id = '$order_id'")
[[ $payment_status == SUCCEEDED ]] || fail "expected the payment SUCCEEDED, got '$payment_status'"
echo "DEMO OK: order CANCELLED / PAYMENT_UNAVAILABLE, payment SUCCEEDED"
echo "Back to normal mode: docker compose up -d   (the toxiproxy container can stay)"
