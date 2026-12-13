#!/usr/bin/env bash
# K2 (phase 5b): flash sale of 10 slots, 1,000 buyers, with one of the four claim strategies.
# 1. Recreates inventory, order and the gateway with FLASH_SALE_CLAIM_STRATEGY=$strategy and a 20 s payment deadline
#    for flash sale orders, so the orders of winners who never pay expire and their slots reopen during the sale.
# 2. Makes sure buyers k2-buyer-0001 ... k2-buyer-1000 exist in Keycloak (password = user name, realm role buyer),
#    through the Admin API; they are not in the realm file. Users that exist are skipped.
# 3. Tops up each wallet to at least 100.00.
# 4. Creates a product (price 59.00, stock 100) as seller1. Warms the services up first with a small throwaway sale
#    on another product (3 rounds of 20 buyers), then waits for the load average (1 minute) to drop below 3, so
#    the 2 s slow-call limit of the circuit breakers does not trip on cold JVMs and a machine still busy starting.
# 5. Runs scripts/k6/k2-flash-sale.js in Docker (it creates the sale: price 29.00, quota 10).
# 6. Waits for the sale to be ENDED and no order of the sale to be PENDING, RESERVED or PAYING (60 s at most).
# 7. Counts again in the databases: exactly 10 PAID orders, at most one order per buyer, remaining = 0,
#    available + reserved + sold = 100, and the counter (read by k6 before the end) = 0.
# Prints "K2 OK ..." or "K2 FAILED: ..." (exit 1).
# Usage: [VIRTUAL_THREADS=true] [RESULT=name] scripts/k2-flash-sale.sh [redis|pg-pessimistic|pg-optimistic|pg-atomic]
# Result: scripts/k6/results/$RESULT.json; RESULT defaults to k2-flash-sale-$strategy.
set -euo pipefail

cd "$(dirname "$0")/.."
BASE_URL="${BASE_URL:-http://localhost:8080}"
KEYCLOAK_URL="${KEYCLOAK_URL:-http://localhost:8180}"
KEYCLOAK_ADMIN_PASSWORD="${KEYCLOAK_ADMIN_PASSWORD:-admin}"
ORDER_URL="${ORDER_URL:-http://localhost:8084}"
INVENTORY_URL="${INVENTORY_URL:-http://localhost:8082}"
FAIL_PREFIX="K2 FAILED"
source scripts/lib.sh

strategy="${1:-redis}"
case $strategy in
    redis | pg-pessimistic | pg-optimistic | pg-atomic) ;;
    *) fail "unknown strategy '$strategy' (redis, pg-pessimistic, pg-optimistic or pg-atomic)" ;;
esac
RESULT="${RESULT:-k2-flash-sale-$strategy}"
BUYERS=1000
SLOTS=10
STOCK=100
REALM_URL="$KEYCLOAK_URL/admin/realms/marketplace"

sql() { # sql DATABASE QUERY
    docker compose exec -T postgres psql -U "$1" -d "$1" -tA -c "$2"
}

echo "Recreating inventory, order and gateway: strategy=$strategy virtual threads=${VIRTUAL_THREADS:-false}"
FLASH_SALE_CLAIM_STRATEGY="$strategy" ORDER_FLASH_SALE_PAYMENT_DEADLINE=20s VIRTUAL_THREADS="${VIRTUAL_THREADS:-false}" \
    docker compose up -d inventory order gateway
wait_healthy "$BASE_URL"
wait_healthy "$INVENTORY_URL"
wait_healthy "$ORDER_URL"
seller=$(token seller1) || fail "no token for seller1"
wait_order_routed "$(token buyer1)" # GET /api/orders is for buyers
echo "Load average: $(cut -d' ' -f1-3 /proc/loadavg)"

admin_token() {
    curl -fsS --max-time 10 "$KEYCLOAK_URL/realms/master/protocol/openid-connect/token" \
        -d grant_type=password -d client_id=admin-cli -d username=admin --data-urlencode "password=$KEYCLOAK_ADMIN_PASSWORD" |
        jq -er .access_token
}

# ensure_buyer N: creates the user when missing and tops up the wallet to 100.00; needs ADMIN_TOKEN
ensure_buyer() {
    local name id balance
    name=$(printf 'k2-buyer-%04d' "$1")
    id=$(curl -fsS --max-time 20 -H "Authorization: Bearer $ADMIN_TOKEN" \
        "$REALM_URL/users?username=$name&exact=true" | jq -r '.[0].id // empty') || { echo "lookup of $name failed" >&2; return 1; }
    if [[ -z $id ]]; then
        curl -fsS --max-time 30 -o /dev/null -H "Authorization: Bearer $ADMIN_TOKEN" -H 'Content-Type: application/json' \
            -X POST "$REALM_URL/users" -d "{\"username\":\"$name\",\"enabled\":true,\"email\":\"$name@example.test\",\"emailVerified\":true,\"firstName\":\"$name\",\"lastName\":\"K2\",\"credentials\":[{\"type\":\"password\",\"value\":\"$name\",\"temporary\":false}]}" ||
            { echo "creating $name failed" >&2; return 1; }
        id=$(curl -fsS --max-time 20 -H "Authorization: Bearer $ADMIN_TOKEN" \
            "$REALM_URL/users?username=$name&exact=true" | jq -er '.[0].id') || { echo "no id for $name" >&2; return 1; }
        curl -fsS --max-time 20 -o /dev/null -H "Authorization: Bearer $ADMIN_TOKEN" -H 'Content-Type: application/json' \
            -X POST "$REALM_URL/users/$id/role-mappings/realm" -d "$BUYER_ROLE" ||
            { echo "role of $name failed" >&2; return 1; }
    fi
    balance=$(curl -fsS --max-time 10 -H "X-Api-Key: $WALLET_API_KEY" "$WALLET_URL/wallets/$id" | jq -er .balance) ||
        { echo "balance of $name failed" >&2; return 1; }
    if [[ $(jq -n "$balance < 100") == true ]]; then
        curl -fsS --max-time 10 -o /dev/null -X POST -H "X-Api-Key: $WALLET_API_KEY" -H 'Content-Type: application/json' \
            -d "{\"amount\":$(jq -n "100 - $balance")}" "$WALLET_URL/wallets/$id/top-ups" ||
            { echo "top-up of $name failed" >&2; return 1; }
    fi
}
export -f ensure_buyer
export REALM_URL KEYCLOAK_URL WALLET_URL WALLET_API_KEY

echo "Making sure $BUYERS buyers exist and have at least 100.00"
# Admin tokens live 60 s, so ask for a new one every 100 buyers.
for first in $(seq 1 100 "$BUYERS"); do
    ADMIN_TOKEN=$(admin_token) || fail "no admin token from Keycloak"
    BUYER_ROLE="[$(curl -fsS --max-time 10 -H "Authorization: Bearer $ADMIN_TOKEN" "$REALM_URL/roles/buyer" | jq -c '{id, name}')]"
    export ADMIN_TOKEN BUYER_ROLE
    seq "$first" $((first + 99)) | xargs -P 16 -I{} bash -c 'ensure_buyer {}' || fail "could not prepare buyers $first-$((first + 99))"
done

echo "Seller creates the shop"
request 201 POST /api/shops "$seller" "{\"name\":\"K2\",\"slug\":\"k2-$(date +%s)\"}"
shop=$(jq -r .id "$BODY")

echo "Warm-up: a throwaway sale on another product, 3 rounds of 20 buyers"
request 201 POST /api/products "$seller" "{\"shopId\":\"$shop\",\"name\":\"K2 warm-up\",\"price\":59.00}"
warm_product=$(jq -r .id "$BODY")
deadline=$((SECONDS + 30))
until [[ $(call PUT "/api/inventory/$warm_product" "$seller" '{"available":10}') == 200 ]]; do
    ((SECONDS < deadline)) || fail "no stock row for product $warm_product: $(cat "$BODY")"
    sleep 0.5
done
request 201 POST /api/inventory/flash-sales "$seller" \
    "{\"productId\":\"$warm_product\",\"price\":29.00,\"quota\":3,\"startsAt\":\"$(date -u -d '+8 seconds' +%Y-%m-%dT%H:%M:%SZ)\",\"endsAt\":\"$(date -u -d '+10 minutes' +%Y-%m-%dT%H:%M:%SZ)\"}"
warm_sale=$(jq -r .id "$BODY")
deadline=$((SECONDS + 60))
until [[ $(call GET "/api/inventory/flash-sales/$warm_sale") == 200 ]] && jq -e '.status == "OPEN"' "$BODY" >/dev/null; do
    ((SECONDS < deadline)) || fail "the warm-up sale did not open: $(cat "$BODY")"
    sleep 0.5
done
warm_tokens=()
for n in $(seq 1 20); do
    warm_tokens+=("$(token "$(printf 'k2-buyer-%04d' "$n")")") || fail "no token for k2-buyer-$n"
done
for round in 1 2 3; do
    for bearer in "${warm_tokens[@]}"; do
        curl -sS --max-time 20 -o /dev/null -X POST -H "Authorization: Bearer $bearer" "$BASE_URL/api/flash-sales/$warm_sale/orders" &
    done
    wait
done

echo "Seller creates the product (price 59.00, stock $STOCK)"
request 201 POST /api/products "$seller" "{\"shopId\":\"$shop\",\"name\":\"K2 product\",\"price\":59.00}"
product=$(jq -r .id "$BODY")
deadline=$((SECONDS + 30))
until [[ $(call PUT "/api/inventory/$product" "$seller" "{\"available\":$STOCK}") == 200 ]]; do
    ((SECONDS < deadline)) || fail "no stock row for product $product: $(cat "$BODY")"
    sleep 0.5
done

deadline=$((SECONDS + 180))
until (($(cut -d. -f1 /proc/loadavg) < 3)); do
    ((SECONDS < deadline)) || { echo "Load is still $(cut -d' ' -f1-3 /proc/loadavg) after 180 s; going on"; break; }
    sleep 5
done
echo "Load average before k6: $(cut -d' ' -f1-3 /proc/loadavg)"
mkdir -p scripts/k6/results
rm -f "scripts/k6/results/$RESULT.json"
k6_status=0
docker run --rm --network host --user "$(id -u):$(id -g)" \
    -e BASE_URL="$BASE_URL" -e KEYCLOAK_URL="$KEYCLOAK_URL" -e PRODUCT_ID="$product" -e SELLER_TOKEN="$seller" \
    -e STRATEGY="$strategy" \
    -v "$PWD/scripts/k6:/scripts:ro" -v "$PWD/scripts/k6/results:/results" \
    grafana/k6:2.4.0 run --summary-export="/results/$RESULT.json" /scripts/k2-flash-sale.js || k6_status=$?
[[ -f scripts/k6/results/$RESULT.json ]] || fail "k6 produced no result (exit $k6_status)"

sale=$(sql inventory "SELECT id FROM flash_sales WHERE product_id = '$product'")
[[ -n $sale ]] || fail "no flash sale for product $product"

echo "Waiting for the sale to end and its orders to settle"
deadline=$((SECONDS + 60))
until [[ $(call GET "/api/inventory/flash-sales/$sale") == 200 ]] && jq -e '.status == "ENDED"' "$BODY" >/dev/null &&
    [[ $(sql orders "SELECT count(*) FROM orders WHERE flash_sale_id = '$sale' AND status IN ('PENDING','RESERVED','PAYING')") == 0 ]]; do
    ((SECONDS < deadline)) || fail "the sale or its orders did not settle in 60 s (sale $sale)"
    sleep 1
done
# The sale ending moves what is left back to available through the clock job; give a late ReleaseStock time too.
sleep 2

result=scripts/k6/results/$RESULT.json
paid=$(sql orders "SELECT count(*) FROM orders WHERE flash_sale_id = '$sale' AND status = 'PAID'")
duplicates=$(sql orders "SELECT count(*) - count(DISTINCT buyer_id) FROM orders WHERE flash_sale_id = '$sale'")
orders=$(sql orders "SELECT count(*) FROM orders WHERE flash_sale_id = '$sale'")
out_of_stock=$(sql orders "SELECT count(*) FROM orders WHERE flash_sale_id = '$sale' AND status = 'CANCELLED' AND cancel_reason = 'OUT_OF_STOCK'")
expired=$(sql orders "SELECT count(*) FROM orders WHERE flash_sale_id = '$sale' AND status = 'CANCELLED' AND cancel_reason = 'PAYMENT_EXPIRED'")
remaining=$(sql inventory "SELECT remaining FROM flash_sales WHERE id = '$sale'")
stock=$(sql inventory "SELECT available + reserved FROM stock_items WHERE product_id = '$product'")
sold=$(sql inventory "SELECT coalesce(sum(quantity), 0) FROM reservations WHERE product_id = '$product' AND status = 'COMMITTED'")
counter=$(jq -er '.metrics.remaining_before_end.value' "$result")
echo "Orders of the sale: $orders; PAID $paid; cancelled OUT_OF_STOCK $out_of_stock, PAYMENT_EXPIRED $expired"
echo "Stock: available+reserved $stock, sold $sold, remaining $remaining, counter before the end $counter"

((paid == SLOTS)) || fail "$paid orders are PAID, expected $SLOTS"
((duplicates == 0)) || fail "$duplicates buyers have more than one order of the sale"
((remaining == 0)) || fail "remaining is $remaining, expected 0"
((stock + sold == STOCK)) || fail "available + reserved + sold is $((stock + sold)), expected $STOCK"
((counter == 0)) || fail "the counter was $counter 3 s before the end, expected 0"
((k6_status == 0)) || fail "k6 exited with $k6_status (a threshold or a check failed); the counts above are right"

fiveXx=$(jq -er "(.metrics.buy_now_5xx.count // 0)" "$result")
first=$(jq -er '.metrics.buy_now_first_2s.count' "$result")
requests=$(jq -er '.metrics["http_reqs{name:buy_now}"].count' "$result")
printf 'K2 OK: strategy=%s virtual=%s paid=%s out_of_stock=%s payment_expired=%s buy_now_requests=%s first_2s_rps=%.0f 5xx=%s winner p50=%.1f p95=%.1f p99=%.1f ms loser p50=%.1f p95=%.1f p99=%.1f ms\n' \
    "$strategy" "${VIRTUAL_THREADS:-false}" "$paid" "$out_of_stock" "$expired" "$requests" "$(jq -n "$first / 2")" "$fiveXx" \
    "$(jq -er '.metrics.buy_now_winner.med' "$result")" "$(jq -er '.metrics.buy_now_winner["p(95)"]' "$result")" \
    "$(jq -er '.metrics.buy_now_winner["p(99)"]' "$result")" "$(jq -er '.metrics.buy_now_loser.med' "$result")" \
    "$(jq -er '.metrics.buy_now_loser["p(95)"]' "$result")" "$(jq -er '.metrics.buy_now_loser["p(99)"]' "$result")"
