#!/usr/bin/env bash
# Phase 4a outage demo, four parts one after the other against a running stack (docker compose up -d):
#   1. Kafka down: checkout still answers 200 and the order stays PENDING in the order service, unknown to the
#      read model (GET answers 404); when Kafka is back it reaches RESERVED.
#   2. The order service is killed right after a checkout: after the restart the order reaches RESERVED.
#   3. The catalog is down: a RESERVED order is still paid and confirmed; checkout answers 503.
#   4. The order service is down: browsing the catalog, editing the cart and reading the orders still work.
# Run it from anywhere; it uses the Compose project of the repository root. Whatever it stops it starts again.
# Usage: scripts/demo-outage-recovery.sh
set -euo pipefail

cd "$(dirname "$0")/.."
BASE_URL="${BASE_URL:-http://localhost:8080}"
KEYCLOAK_URL="${KEYCLOAK_URL:-http://localhost:8180}"
CATALOG_URL="${CATALOG_URL:-http://localhost:8089}"
ORDER_URL="${ORDER_URL:-http://localhost:8084}"
ORDER_QUERY_URL="${ORDER_QUERY_URL:-http://localhost:8090}"
FAIL_PREFIX="DEMO FAILED"
source scripts/lib.sh
require_compose

# Whatever the demo stops is started again, also when a check fails half way.
restore() {
    rm -f "$BODY"
    docker compose start kafka catalog order >/dev/null 2>&1 || true
}
trap restore EXIT

# wait_kafka: until the broker's own health check passes
wait_kafka() {
    local deadline=$((SECONDS + 120))
    until docker compose exec -T kafka /opt/kafka/bin/kafka-broker-api-versions.sh \
        --bootstrap-server localhost:9092 >/dev/null 2>&1; do
        ((SECONDS < deadline)) || fail "Kafka is not back after 120s"
        sleep 2
    done
}

# elapsed_since START: whole seconds since START (a value of $SECONDS)
elapsed_since() { echo $((SECONDS - $1)); }

# new_product: a product of seller1 with plenty of stock; prints its id
new_product() {
    local shop product status deadline
    request 201 POST /api/shops "$seller" "{\"name\":\"Outage demo\",\"slug\":\"outage-$RANDOM$RANDOM-$(date +%s)\"}"
    shop=$(jq -r .id "$BODY")
    request 201 POST /api/products "$seller" "{\"shopId\":\"$shop\",\"name\":\"Outage product\",\"price\":10.00}"
    product=$(jq -r .id "$BODY")
    # The stock row appears shortly after the product; 404 until then is expected.
    deadline=$((SECONDS + 30))
    until [[ $(call PUT "/api/inventory/$product" "$seller" '{"available":1000}') == 200 ]]; do
        ((SECONDS < deadline)) || fail "no stock row for product $product: $(cat "$BODY")"
        sleep 0.5
    done
    echo "$product"
}

# clear_cart: removes whatever earlier runs left in buyer1's cart
clear_cart() {
    request 200 GET /api/cart "$buyer"
    local leftover
    for leftover in $(jq -r '.items[].productId' "$BODY"); do
        request 204 DELETE "/api/cart/items/$leftover" "$buyer"
    done
}

# checkout_one PRODUCT: puts one unit in the cart and checks out; sets ORDER_ID, expects PENDING
checkout_one() {
    request 200 PUT "/api/cart/items/$1" "$buyer" '{"quantity":1}'
    request 200 POST /api/checkout "$buyer"
    expect '(.orders | length) == 1 and .orders[0].status == "PENDING"'
    ORDER_ID=$(jq -r '.orders[0].orderId' "$BODY")
}

summary=()
seller=$(token seller1) || fail "no token for seller1"
buyer=$(token buyer1) || fail "no token for buyer1"
wait_healthy "$BASE_URL"
wait_healthy "$CATALOG_URL"
wait_healthy "$ORDER_URL"
wait_healthy "$ORDER_QUERY_URL"
wait_kafka
clear_cart
product=$(new_product)

echo "== Part 1: Kafka is down =="
docker compose stop kafka >/dev/null
checkout_one "$product"
echo "Checkout answered 200 with Kafka down; order $ORDER_ID is PENDING"
sleep 5
# Accepted by the order service, but OrderPlaced has not reached the read model: reads do not know the order yet.
request 404 GET "/api/orders/$ORDER_ID" "$buyer"
stored=$(sql orders "SELECT status FROM orders WHERE id = '$ORDER_ID'") || fail "could not read order $ORDER_ID"
[[ $stored == PENDING ]] || fail "order $ORDER_ID in the order service: expected PENDING, got '$stored'"
echo "Still PENDING in the order service after 5 s; GET answers 404 (the read model has not heard of it)"
started=$SECONDS
docker compose start kafka >/dev/null
wait_status "$ORDER_ID" RESERVED "$buyer" 120
t1=$(elapsed_since "$started")
topics=$(docker compose exec -T kafka /opt/kafka/bin/kafka-topics.sh --bootstrap-server localhost:9092 --list) ||
    fail "could not list the Kafka topics"
for topic in inventory-commands inventory-events payment-commands payment-events order-events; do
    grep -qx "$topic" <<<"$topics" || fail "topic $topic is gone after the Kafka restart"
done
echo "Part 1 OK: order RESERVED ${t1}s after Kafka start, topics still there"
summary+=("1 Kafka down: RESERVED ${t1}s after Kafka start")
wait_cart_empty_of "$product" "$buyer" 30

echo "== Part 2: the order service is killed right after checkout =="
buyer=$(token buyer1)
checkout_one "$product"
docker compose kill order >/dev/null
# kill returns before Compose sees the container as stopped; a start in between would do nothing.
until [[ -z $(docker compose ps --status running -q order) ]]; do sleep 0.2; done
echo "Order service killed right after checkout of $ORDER_ID"
started=$SECONDS
docker compose start order >/dev/null
wait_healthy "$ORDER_URL" 120
wait_status "$ORDER_ID" RESERVED "$buyer" 120
t2=$(elapsed_since "$started")
echo "Part 2 OK: order RESERVED ${t2}s after the order service start"
summary+=("2 order service killed: RESERVED ${t2}s after start")
wait_cart_empty_of "$product" "$buyer" 30

echo "== Part 3: the catalog is down =="
seller=$(token seller1)
buyer=$(token buyer1)
checkout_one "$product"
paid_order=$ORDER_ID
wait_status "$paid_order" RESERVED "$buyer"
wait_cart_empty_of "$product" "$buyer" 30
# The cart that checkout will fail on is filled while the catalog still runs.
request 200 PUT "/api/cart/items/$product" "$buyer" '{"quantity":1}'
docker compose stop catalog >/dev/null
echo "Catalog stopped"
request 200 GET /api/cart "$buyer"
expect '.detailsUnavailable == true and (.items | length) == 1'
echo "The cart still opens, without the product details"
top_up "$(sub_of "$buyer")" 10.00 >/dev/null
request 202 POST "/api/orders/$paid_order/pay" "$buyer"
wait_status "$paid_order" PAID "$buyer"
echo "RESERVED order $paid_order was paid to PAID"
request 200 POST "/api/orders/$paid_order/confirm" "$seller"
expect '.status == "SELLER_CONFIRMED"'
echo "Seller confirmed it: SELLER_CONFIRMED"
status=$(call POST /api/checkout "$buyer")
[[ $status == 503 ]] || fail "checkout with the catalog down: expected 503, got $status: $(cat "$BODY")"
echo "Checkout answered 503"
started=$SECONDS
docker compose start catalog >/dev/null
wait_healthy "$CATALOG_URL" 120
t3=$(elapsed_since "$started")
echo "Part 3 OK: catalog healthy ${t3}s after its start"
summary+=("3 catalog down: paid and confirmed, checkout 503, catalog healthy ${t3}s after start")

echo "== Part 4: the order service is down =="
buyer=$(token buyer1)
docker compose stop order >/dev/null
echo "Order service stopped"
request 200 GET "/api/products?page=0&size=5"
echo "GET /api/products answered 200"
# The first requests after the catalog's restart in part 3 may still fail (the cause is not
# known), so retry for up to 60 s.
deadline=$((SECONDS + 60))
until [[ $(call PUT "/api/cart/items/$product" "$buyer" '{"quantity":1}') == 200 ]]; do
    ((SECONDS < deadline)) || fail "PUT /api/cart/items with the order service down: still not 200: $(cat "$BODY")"
    sleep 1
done
echo "PUT /api/cart/items answered 200"
request 200 GET /api/orders "$buyer"
request 200 GET "/api/orders/$paid_order" "$buyer"
paid_shop=$(jq -r .shopId "$BODY")
request 200 GET "/api/seller/shops/$paid_shop/orders" "$seller"
expect "[.content[].id] | index(\"$paid_order\") != null"
echo "The buyer's list, order $paid_order and the seller's list answered 200 (order-query)"
started=$SECONDS
docker compose start order >/dev/null
wait_healthy "$ORDER_URL" 120
t4=$(elapsed_since "$started")
echo "Part 4 OK: order service healthy ${t4}s after its start"
summary+=("4 order service down: catalog, cart and order reads 200, order service healthy ${t4}s after start")
clear_cart

echo
echo "Recovery times:"
printf '  %s\n' "${summary[@]}"
echo "DEMO OK"
