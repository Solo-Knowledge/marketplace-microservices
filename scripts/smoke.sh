#!/usr/bin/env bash
# End-to-end check against a running stack, through the gateway.
# Usage: scripts/smoke.sh [base_url] [keycloak_url] [web_url] [inventory_url] [payment_url] [catalog_url] [order_url] [wallet_url] [shipping_url] [notification_url] [mailpit_url] [cart_url] [order_query_url]
set -euo pipefail

BASE_URL="${1:-http://localhost:8080}"
KEYCLOAK_URL="${2:-http://localhost:8180}"
WEB_URL="${3:-http://localhost:8081}"
INVENTORY_URL="${4:-http://localhost:8082}"
PAYMENT_URL="${5:-http://localhost:8083}"
CATALOG_URL="${6:-http://localhost:8089}"
ORDER_URL="${7:-http://localhost:8084}"
WALLET_URL="${8:-http://localhost:8085}"
SHIPPING_URL="${9:-http://localhost:8086}"
NOTIFICATION_URL="${10:-http://localhost:8087}"
MAILPIT_URL="${11:-http://localhost:8025}"
CART_URL="${12:-http://localhost:8088}"
ORDER_QUERY_URL="${13:-http://localhost:8090}"
# The first service waits while about eleven JVMs start at once; a 2-vCPU runner needs more than 90s.
TIMEOUT_SECONDS=180
FAIL_PREFIX="SMOKE FAILED"
source "$(dirname "$0")/lib.sh"

wait_healthy "$BASE_URL" "$TIMEOUT_SECONDS"
wait_healthy "$CATALOG_URL" "$TIMEOUT_SECONDS"
wait_healthy "$CART_URL" "$TIMEOUT_SECONDS"
wait_healthy "$INVENTORY_URL" "$TIMEOUT_SECONDS"
wait_healthy "$PAYMENT_URL" "$TIMEOUT_SECONDS"
wait_healthy "$ORDER_URL" "$TIMEOUT_SECONDS"
wait_healthy "$ORDER_QUERY_URL" "$TIMEOUT_SECONDS"
wait_healthy "$WALLET_URL" "$TIMEOUT_SECONDS"
wait_healthy "$SHIPPING_URL" "$TIMEOUT_SECONDS"
wait_healthy "$NOTIFICATION_URL" "$TIMEOUT_SECONDS"
wait_healthy "$WEB_URL" "$TIMEOUT_SECONDS"

seller=$(token seller1) || fail "no token for seller1"
buyer=$(token buyer18) || fail "no token for buyer18"
buyer_sub=$(sub_of "$buyer")

echo "Anonymous and wrong-role requests are rejected"
request 401 POST /api/shops "" '{"name":"No token","slug":"no-token"}'
request 403 POST /api/shops "$buyer" '{"name":"Buyer","slug":"buyer-shop"}'

echo "Internal endpoints: absent behind the gateway, closed to user tokens on the service itself"
request 404 GET /internal/carts/x "$buyer"
status=$(curl -sS --max-time 10 -o "$BODY" -w '%{http_code}' -H "Authorization: Bearer $buyer" \
    "$CART_URL/internal/carts/x") || fail "GET $CART_URL/internal/carts/x: no response"
[[ $status == 403 ]] || fail "GET $CART_URL/internal/carts/x as buyer: expected 403, got $status"
request 404 GET /api/nope "$buyer"
internal_products="/internal/products?ids=00000000-0000-4000-8000-000000000000"
status=$(curl -sS --max-time 10 -o "$BODY" -w '%{http_code}' -H "Authorization: Bearer $buyer" \
    "$CATALOG_URL$internal_products") || fail "GET $CATALOG_URL$internal_products: no response"
[[ $status == 403 ]] || fail "GET $CATALOG_URL$internal_products as buyer: expected 403, got $status"

echo "Seller creates two shops with one product each"
run="smoke-$(date +%s)"
request 201 POST /api/shops "$seller" "{\"name\":\"Cheap shop\",\"slug\":\"$run-a\"}"
shop_a=$(jq -r .id "$BODY")
request 201 POST /api/shops "$seller" "{\"name\":\"Pricey shop\",\"slug\":\"$run-b\"}"
shop_b=$(jq -r .id "$BODY")
request 201 POST /api/products "$seller" "{\"shopId\":\"$shop_a\",\"name\":\"Áo dài lụa\",\"price\":19.99}"
product_a=$(jq -r .id "$BODY")
# B costs 50.00 more than what the wallet holds now, so paying for it is declined until a top-up.
b0=$(wallet_balance "$buyer_sub")
price_b=$(jq -n "(($b0 + 50.00) * 100 | round) / 100")
request 201 POST /api/products "$seller" "{\"shopId\":\"$shop_b\",\"name\":\"Pricey\",\"price\":$price_b}"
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

echo "Buyer tops up 39.98 and pays order A"
top_up "$buyer_sub" 39.98 >/dev/null
request 202 POST "/api/orders/$order_a/pay" "$buyer"
wait_status "$order_a" PAID "$buyer"
request 200 GET "/api/inventory/$product_a"
expect '.available == 3'
amount_eq "$(wallet_balance "$buyer_sub")" "$b0" || fail "wallet after paying A: expected $b0, got $(wallet_balance "$buyer_sub")"

echo "Paying order B is declined and the order goes back to RESERVED"
request 202 POST "/api/orders/$order_b/pay" "$buyer"
wait_status "$order_b" RESERVED "$buyer" 30
# The status can read RESERVED before the attempt is made, so wait for the failure to show.
deadline=$((SECONDS + 30))
until request 200 GET "/api/orders/$order_b" "$buyer" && jq -e '.status == "RESERVED" and .paymentFailure == "INSUFFICIENT_FUNDS"' "$BODY" >/dev/null; do
    ((SECONDS < deadline)) || fail "order B has no INSUFFICIENT_FUNDS failure: $(cat "$BODY")"
    sleep 0.5
done

echo "Buyer tops up 50.00 and pays order B"
top_up "$buyer_sub" 50.00 >/dev/null
request 202 POST "/api/orders/$order_b/pay" "$buyer"
wait_status "$order_b" PAID "$buyer"
amount_eq "$(wallet_balance "$buyer_sub")" 0 || fail "wallet after paying B: expected 0, got $(wallet_balance "$buyer_sub")"
request 200 GET "/api/inventory/$product_b"
expect '.available == 4'

echo "Buyer cancels a new order of A and the stock comes back"
request 200 PUT "/api/cart/items/$product_a" "$buyer" '{"quantity":1}'
request 200 POST /api/checkout "$buyer"
order_c=$(jq -r '.orders[0].orderId' "$BODY")
wait_status "$order_c" RESERVED "$buyer"
wait_cart_empty_of "$product_a" "$buyer"
request 200 GET "/api/inventory/$product_a"
expect '.available == 2'
request 200 POST "/api/orders/$order_c/cancel" "$buyer"
expect '.status == "CANCELLED" and .cancelReason == "BUYER_CANCELLED"'
deadline=$((SECONDS + 30))
until [[ $(call GET "/api/inventory/$product_a") == 200 ]] && jq -e '.available == 3' "$BODY" >/dev/null; do
    ((SECONDS < deadline)) || fail "stock of product A did not return to 3: $(cat "$BODY")"
    sleep 0.5
done

echo "Seller confirms the paid order"
request 200 POST "/api/orders/$order_a/confirm" "$seller"
expect '.status == "SELLER_CONFIRMED"'

echo "The carrier ships and delivers it, and the emails arrive"
wait_status "$order_a" DELIVERED "$buyer" 120
expect '.trackingCode | test("^MP[0-9A-F]{10}$")'
wait_mail "$order_a" "buyer18@example.test" "Đơn ${order_a:0:8} đã được thanh toán"
wait_mail "$order_a" "seller1@example.test" "Shop Cheap shop có đơn mới đã thanh toán"
wait_mail "$order_a" "buyer18@example.test" "Đơn ${order_a:0:8} đã giao thành công"

echo "The buyer's list and the seller's list both show the delivered order, to no other seller"
request 200 GET "/api/orders?size=100" "$buyer"
expect "[.content[].id] | index(\"$order_a\") != null"
request 200 GET "/api/seller/shops/$shop_a/orders?status=DELIVERED" "$seller"
expect "[.content[].id] | index(\"$order_a\") != null"
other_seller=$(token seller2) || fail "no token for seller2"
request 200 GET "/api/seller/shops/$shop_a/orders?status=DELIVERED" "$other_seller"
expect '.totalElements == 0'

echo "The order's timeline, the seller's search and the shop overview come from the read model"
request 200 GET "/api/orders/$order_a" "$buyer"
expect '[.timeline[].type] == ["OrderPlaced", "OrderReserved", "OrderPaymentStarted", "OrderPaid", "OrderSellerConfirmed", "OrderShipped", "OrderDelivered"]'
request 200 GET "/api/seller/shops/$shop_a/orders?q=ao%20DAI&status=DELIVERED" "$seller"
expect "[.content[].id] | index(\"$order_a\") != null"
request 200 GET "/api/seller/shops/$shop_a/orders?q=khongco" "$seller"
expect '.totalElements == 0'
request 400 GET "/api/seller/shops/$shop_a/orders?from=2026-02-30" "$seller"
request 200 GET "/api/seller/shops/$shop_a/orders/summary" "$seller"
expect '.revenue.total == 39.98 and .revenue.paidOrders == 1 and (.revenue.byDay | length) == 30'
expect '.statusCounts.DELIVERED == 1 and .statusCounts.CANCELLED == 1 and .topProducts[0].quantity == 2'
request 200 GET "/api/seller/shops/$shop_a/orders/summary" "$other_seller"
expect '.revenue.total == 0'

echo "A replayed checkout returns the same orders"
# Last on purpose: the lines of the first checkout are gone from the cart by now.
wait_cart_empty_of "$product_a" "$buyer"
wait_cart_empty_of "$product_b" "$buyer"
request 201 POST /api/products "$seller" "{\"shopId\":\"$shop_a\",\"name\":\"Replay\",\"price\":5.00}"
product_r=$(jq -r .id "$BODY")
set_stock "$seller" "$product_r" 5
request 200 PUT "/api/cart/items/$product_r" "$buyer" '{"quantity":1}'
idem_key="smoke-$(date +%s%N)"
hdr1=$(mktemp) && hdr2=$(mktemp)
for hdr in "$hdr1" "$hdr2"; do
    status=$(curl -sS --max-time 20 -D "$hdr" -o "$BODY" -w '%{http_code}' -X POST -H "Authorization: Bearer $buyer" \
        -H "Idempotency-Key: $idem_key" "$BASE_URL/api/checkout") || fail "POST /api/checkout: no response"
    [[ $status == 200 ]] || fail "POST /api/checkout with key $idem_key: expected 200, got $status: $(cat "$BODY")"
    cp "$BODY" "$hdr.body"
done
first_id=$(jq -r .checkoutId "$hdr1.body")
second_id=$(jq -r .checkoutId "$hdr2.body")
[[ $first_id != null && $first_id == "$second_id" ]] || fail "replayed checkout has another id: $first_id vs $second_id"
grep -qi '^idempotent-replayed: true' "$hdr2" || fail "the second checkout lacks Idempotent-Replayed: true"
! grep -qi '^idempotent-replayed' "$hdr1" || fail "the first checkout claims to be a replay"
rm -f "$hdr1" "$hdr2" "$hdr1.body" "$hdr2.body"

echo "Rate limit: the 11th checkout in a burst is refused with 429"
burst_buyer=$(token buyer17) || fail "no token for buyer17"
request 200 GET /api/cart "$burst_buyer"
for leftover in $(jq -r '.items[].productId' "$BODY"); do
    request 204 DELETE "/api/cart/items/$leftover" "$burst_buyer"
done
# The bucket refills 5 tokens a second, so a sequential loop on a slow machine would earn tokens back:
# send all 11 at once. The burst allows 10; the one that finds the bucket empty is the 11th to arrive.
burst_dir=$(mktemp -d)
for n in $(seq 1 11); do
    curl -sS --max-time 10 -D "$burst_dir/$n.headers" -o /dev/null -w '%{http_code}' -X POST \
        -H "Authorization: Bearer $burst_buyer" "$BASE_URL/api/checkout" >"$burst_dir/$n.status" 2>/dev/null &
done
wait
refused=0
for n in $(seq 1 11); do
    status=$(<"$burst_dir/$n.status")
    [[ $status =~ ^[0-9]{3}$ ]] || fail "checkout $n of the burst: no response"
    if [[ $status == 429 ]]; then
        refused=$((refused + 1))
        grep -qi '^retry-after: [0-9]' "$burst_dir/$n.headers" || fail "the 429 has no Retry-After header"
    else
        [[ $status == 422 ]] || fail "checkout $n of the burst: expected 422 (empty cart), got $status"
    fi
done
rm -rf "$burst_dir"
((refused == 1)) || fail "expected exactly one of 11 checkouts in a burst to be refused with 429, got $refused"

echo "Flash sale: one slot, two buyers"
sale_buyer=$(token buyer19) || fail "no token for buyer19"
late_buyer=$(token buyer20) || fail "no token for buyer20"
sale_sub=$(sub_of "$sale_buyer")
request 201 POST /api/products "$seller" "{\"shopId\":\"$shop_a\",\"name\":\"Flash\",\"price\":19.99}"
product_f=$(jq -r .id "$BODY")
set_stock "$seller" "$product_f" 5
starts_at=$(date -u -d '+6 seconds' +%Y-%m-%dT%H:%M:%SZ)
ends_at=$(date -u -d '+10 minutes' +%Y-%m-%dT%H:%M:%SZ)
request 201 POST /api/inventory/flash-sales "$seller" \
    "{\"productId\":\"$product_f\",\"price\":9.90,\"quota\":1,\"startsAt\":\"$starts_at\",\"endsAt\":\"$ends_at\"}"
sale_id=$(jq -r .id "$BODY")
request 409 POST "/api/flash-sales/$sale_id/orders" "$sale_buyer"
expect '.code == "SALE_NOT_OPEN"'
deadline=$((SECONDS + 30))
until [[ $(call GET "/api/inventory/flash-sales/$sale_id") == 200 ]] && jq -e '.status == "OPEN"' "$BODY" >/dev/null; do
    ((SECONDS < deadline)) || fail "the flash sale did not open: $(cat "$BODY")"
    sleep 0.5
done
request 200 POST "/api/flash-sales/$sale_id/orders" "$sale_buyer"
expect ".status == \"PENDING\" and .flashSaleId == \"$sale_id\""
sale_order=$(jq -r .id "$BODY")
request 409 POST "/api/flash-sales/$sale_id/orders" "$late_buyer"
expect '.code == "SOLD_OUT"'
request 200 POST "/api/flash-sales/$sale_id/orders" "$sale_buyer"
expect ".id == \"$sale_order\""
wait_status "$sale_order" RESERVED "$sale_buyer"
request 200 GET "/api/orders/$sale_order" "$sale_buyer"
expect '.paymentDeadline != null and ((.paymentDeadline | sub("\\.[0-9]+Z$"; "Z") | fromdateiso8601) - now) <= 300'
if [[ $(jq -n "$(wallet_balance "$sale_sub") < 9.90") == true ]]; then
    top_up "$sale_sub" 9.90 >/dev/null
fi
request 202 POST "/api/orders/$sale_order/pay" "$sale_buyer"
wait_status "$sale_order" PAID "$sale_buyer"
request 200 GET "/api/inventory/$product_f"
expect '.available == 4'

echo "SMOKE OK"
