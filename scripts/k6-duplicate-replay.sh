#!/usr/bin/env bash
# K6: every consumer sees all its messages a second time (offsets reset to the beginning) and nothing changes.
# 1. Runs 3 orders to DELIVERED (the carrier runs with 2 s delays during the script), 1 to CANCELLED (buyer) and 1 to CANCELLED (out of stock).
# 2. Snapshots those orders (id, status, version), the stock, the payment attempts, the outbox rows, the
#    shipments, the number of emails in Mailpit per order, the wallet balance of buyer1 and the wallet debits of this run (matched by merchant_txn_id): a replayed
#    payment message must not debit the wallet again.
# 3. Stops order, inventory, payment, cart, shipping and notification, resets every consumer group to the earliest offset.
# 4. Starts them again, waits until the lag is 0 and snapshots again: the two snapshots must be identical.
# The snapshots are limited to the orders of this run, so unrelated activity (payment deadlines of older
# orders) cannot change them. Whatever the script stops it starts again.
# Usage: scripts/k6-duplicate-replay.sh
set -euo pipefail

cd "$(dirname "$0")/.."
BASE_URL="${BASE_URL:-http://localhost:8080}"
KEYCLOAK_URL="${KEYCLOAK_URL:-http://localhost:8180}"
CART_URL="${CART_URL:-http://localhost:8088}"
INVENTORY_URL="${INVENTORY_URL:-http://localhost:8082}"
PAYMENT_URL="${PAYMENT_URL:-http://localhost:8083}"
ORDER_URL="${ORDER_URL:-http://localhost:8084}"
SHIPPING_URL="${SHIPPING_URL:-http://localhost:8086}"
NOTIFICATION_URL="${NOTIFICATION_URL:-http://localhost:8087}"
FAIL_PREFIX="K6 FAILED"
source scripts/lib.sh

KAFKA_BIN=/opt/kafka/bin
# group -> topics it reads
declare -A GROUP_TOPICS=(
    [order-service]="inventory-events payment-events shipping-events"
    [inventory-service]="inventory-commands"
    [payment-service]="payment-commands"
    [cart-service]="order-events"
    [shipping-service]="order-events"
    [notification-service]="order-events"
)

restore() {
    rm -f "$BODY"
    docker compose start cart inventory payment order notification >/dev/null 2>&1 || true
    # Back to the default delays (this recreates the container only if the delays were changed).
    docker compose up -d shipping >/dev/null 2>&1 || true
}
trap restore EXIT

# psql DATABASE SQL: unaligned, no headers
sql() {
    docker compose exec -T postgres psql -U "$1" -d "$1" -tA -c "$2"
}

clear_cart() {
    request 200 GET /api/cart "$buyer"
    local leftover
    for leftover in $(jq -r '.items[].productId' "$BODY"); do
        request 204 DELETE "/api/cart/items/$leftover" "$buyer"
    done
}

# new_product SHOP STOCK: prints the id; the stock row appears shortly after the product
new_product() {
    local product deadline
    request 201 POST /api/products "$seller" "{\"shopId\":\"$1\",\"name\":\"Replay product\",\"price\":10.00}"
    product=$(jq -r .id "$BODY")
    deadline=$((SECONDS + 30))
    until [[ $(call PUT "/api/inventory/$product" "$seller" "{\"available\":$2}") == 200 ]]; do
        ((SECONDS < deadline)) || fail "no stock row for product $product: $(cat "$BODY")"
        sleep 0.5
    done
    echo "$product"
}

# checkout_one PRODUCT: sets ORDER_ID
checkout_one() {
    clear_cart
    request 200 PUT "/api/cart/items/$1" "$buyer" '{"quantity":1}'
    request 200 POST /api/checkout "$buyer"
    ORDER_ID=$(jq -r '.orders[0].orderId' "$BODY")
}

# snapshot FILE: the state that a replay must not change, for this run's orders and products
snapshot() {
    local ids products attempt_ids
    ids=$(printf "'%s'," "${ORDERS[@]}")
    ids=${ids%,}
    products="'$PRODUCT_OK','$PRODUCT_OOS'"
    {
        echo "# orders (id, status, cancel_reason, version)"
        sql orders "SELECT id, status, coalesce(cancel_reason, '-'), version FROM orders WHERE id IN ($ids) ORDER BY id"
        echo "# cart of buyer1"
        request 200 GET /api/cart "$buyer"
        jq -c '[.items[] | {productId, quantity}]' "$BODY"
        echo "# stock (product, available, reserved, version)"
        sql inventory "SELECT product_id, available, reserved, version FROM stock_items WHERE product_id IN ($products) ORDER BY product_id"
        echo "# reservations (order, status)"
        sql inventory "SELECT order_id, status FROM reservations WHERE order_id IN ($ids) ORDER BY order_id, product_id"
        echo "# payment_attempts (order, status)"
        sql payment "SELECT order_id, status FROM payment_attempts WHERE order_id IN ($ids) ORDER BY order_id, created_at"
        echo "# wallet (balance of buyer1, debits of this run)"
        echo "balance: $(wallet_balance "$(sub_of "$buyer")")"
        attempt_ids=$(sql payment "SELECT id FROM payment_attempts WHERE order_id IN ($ids) ORDER BY id" | sed "s/.*/'&'/" | paste -sd, -)
        echo "debits: $(sql wallet "SELECT count(*) FROM debits WHERE merchant_txn_id IN (${attempt_ids:-''})")"
        echo "# shipments (order, status, tracking code)"
        sql shipping "SELECT order_id, status, coalesce(tracking_code, '-') FROM shipments WHERE order_id IN ($ids) ORDER BY order_id"
        echo "# emails in Mailpit per order"
        local order
        for order in "${ORDERS[@]}"; do
            echo "$order: $(mail_subjects "$order" | wc -l)"
        done
        echo "# outbox rows per service"
        echo "orders: $(sql orders "SELECT count(*) FROM outbox WHERE aggregateid IN ($ids)")"
        echo "inventory: $(sql inventory "SELECT count(*) FROM outbox WHERE aggregateid IN ($ids)")"
        echo "payment: $(sql payment "SELECT count(*) FROM outbox WHERE aggregateid IN ($ids)")"
        echo "shipping: $(sql shipping "SELECT count(*) FROM outbox WHERE aggregateid IN ($ids)")"
    } >"$1"
}

# total_lag GROUP: the summed LAG of the group, or "none" while it has no partitions assigned yet
# (an empty partition without a committed offset counts as lag 0)
total_lag() {
    docker compose exec -T kafka "$KAFKA_BIN/kafka-consumer-groups.sh" --bootstrap-server localhost:9092 \
        --describe --group "$1" 2>/dev/null |
        awk -v g="$1" '$1 == g { if ($4 == "-" && $5 == "0") { rows++ } else if ($6 ~ /^[0-9]+$/) { lag += $6; rows++ } else { bad = 1 } }
            END { if (rows == 0 || bad) print "none"; else print lag }'
}

# offsets GROUP: "<sum of CURRENT-OFFSET> <sum of LOG-END-OFFSET> <sum of LAG>" over the group's partitions;
# "none" while the group has no committed offsets (a "-" counts as unknown, except on a partition that is empty)
offsets() {
    docker compose exec -T kafka "$KAFKA_BIN/kafka-consumer-groups.sh" --bootstrap-server localhost:9092 \
        --describe --group "$1" 2>/dev/null |
        awk -v g="$1" '$1 == g { if ($4 == "-" && $5 == "0") { rows++ } else if ($4 ~ /^[0-9]+$/ && $5 ~ /^[0-9]+$/ && $6 ~ /^[0-9]+$/) { c += $4; e += $5; l += $6; rows++ } else { bad = 1 } }
            END { if (rows == 0 || bad) print "none"; else print c, e, l }'
}

seller=$(token seller1) || fail "no token for seller1"
buyer=$(token buyer1) || fail "no token for buyer1"
WALLET_URL="${WALLET_URL:-http://localhost:8085}"
for url in "$BASE_URL" "$CART_URL" "$INVENTORY_URL" "$PAYMENT_URL" "$ORDER_URL" "$WALLET_URL" "$SHIPPING_URL" "$NOTIFICATION_URL"; do
    wait_healthy "$url"
done

# Short carrier delays for this script; restore puts the defaults back.
SHIPPING_DISPATCH_DELAY=2s SHIPPING_DELIVERY_DELAY=2s docker compose up -d shipping >/dev/null
wait_healthy "$SHIPPING_URL" 120

# The three paid orders cost 10.00 each; the wallet provider is a separate system, so fund it first.
top_up "$(sub_of "$buyer")" 30.00 >/dev/null

echo "Setting up: 3 orders DELIVERED, 1 cancelled by the buyer, 1 out of stock"
request 201 POST /api/shops "$seller" "{\"name\":\"Replay\",\"slug\":\"replay-$(date +%s)\"}"
shop=$(jq -r .id "$BODY")
PRODUCT_OK=$(new_product "$shop" 50)
PRODUCT_OOS=$(new_product "$shop" 0)
ORDERS=()
for _ in 1 2 3; do
    checkout_one "$PRODUCT_OK"
    ORDERS+=("$ORDER_ID")
    wait_status "$ORDER_ID" RESERVED "$buyer"
    request 202 POST "/api/orders/$ORDER_ID/pay" "$buyer"
    wait_status "$ORDER_ID" PAID "$buyer"
    request 200 POST "/api/orders/$ORDER_ID/confirm" "$seller"
    expect '.status == "SELLER_CONFIRMED"'
    wait_status "$ORDER_ID" DELIVERED "$buyer" 120
    wait_mail "$ORDER_ID" "buyer1@example.test" "Đơn ${ORDER_ID:0:8} đã giao thành công" 60
done
checkout_one "$PRODUCT_OK"
ORDERS+=("$ORDER_ID")
wait_status "$ORDER_ID" RESERVED "$buyer"
request 200 POST "/api/orders/$ORDER_ID/cancel" "$buyer"
expect '.status == "CANCELLED" and .cancelReason == "BUYER_CANCELLED"'
checkout_one "$PRODUCT_OOS"
ORDERS+=("$ORDER_ID")
wait_status "$ORDER_ID" CANCELLED "$buyer"
expect '.cancelReason == "OUT_OF_STOCK"'
# Leave one line in the cart: every older OrderPlaced for this product carries an older cart version, so the
# replay must not remove it.
clear_cart
request 200 PUT "/api/cart/items/$PRODUCT_OK" "$buyer" '{"quantity":1}'

# Let the messages of the last orders (releases, cart cleanup) settle before the first snapshot.
for group in "${!GROUP_TOPICS[@]}"; do
    deadline=$((SECONDS + 60))
    until [[ $(total_lag "$group") == 0 ]]; do
        ((SECONDS < deadline)) || fail "group $group still has lag before the snapshot"
        sleep 1
    done
done
sleep 3
before=$(mktemp) && after=$(mktemp)
trap 'rm -f "$before" "$after"; restore' EXIT
snapshot "$before"
echo "Snapshot before the replay:"
cat "$before"
grep -q '^[0-9a-f-]* DELIVERED' <(grep -v '^#' "$before" | tr '|' ' ') || fail "no DELIVERED order in the snapshot"

# Proof for later: where each group stands before the rewind (everything consumed: current == log end).
declare -A END_BEFORE
for group in "${!GROUP_TOPICS[@]}"; do
    read -r current end lag <<<"$(offsets "$group")"
    [[ ${current:-none} != none && $lag == 0 && $end -gt 0 ]] ||
        fail "group $group is not fully consumed before the rewind (current=$current end=$end lag=$lag)"
    END_BEFORE[$group]=$end
    echo "Before the reset: $group at offset $current of $end (lag 0)"
done

echo "Stopping order, inventory, payment, cart, shipping and notification"
docker compose stop order inventory payment cart shipping notification >/dev/null
for group in "${!GROUP_TOPICS[@]}"; do
    topics=()
    for topic in ${GROUP_TOPICS[$group]}; do
        topics+=(--topic "$topic")
    done
    docker compose exec -T kafka "$KAFKA_BIN/kafka-consumer-groups.sh" --bootstrap-server localhost:9092 \
        --group "$group" "${topics[@]}" --reset-offsets --to-earliest --execute ||
        fail "could not reset the offsets of group $group (is it still active?)"
    # The rewind must be real: committed offsets back at 0, everything ahead of the group again.
    read -r current end lag <<<"$(offsets "$group")"
    [[ ${current:-none} != none && $current == 0 && $lag -gt 0 && $lag == "${END_BEFORE[$group]}" ]] ||
        fail "group $group was not rewound (current=${current:-none} end=${end:-} lag=${lag:-})"
    echo "After the reset: $group at offset $current, $lag messages to read again"
done

started=$SECONDS
docker compose start order inventory payment cart shipping notification >/dev/null
for url in "$CART_URL" "$INVENTORY_URL" "$PAYMENT_URL" "$ORDER_URL" "$SHIPPING_URL" "$NOTIFICATION_URL"; do
    wait_healthy "$url" 120
done
for group in "${!GROUP_TOPICS[@]}"; do
    deadline=$((SECONDS + 180))
    until [[ $(total_lag "$group") == 0 ]]; do
        ((SECONDS < deadline)) || fail "group $group did not reach lag 0 (lag: $(total_lag "$group"))"
        sleep 2
    done
    read -r current end lag <<<"$(offsets "$group")"
    # Every message of the group was read a second time: the committed offset is back at the end.
    [[ ${current:-none} != none && $lag == 0 && $current -ge ${END_BEFORE[$group]} ]] ||
        fail "group $group did not re-read everything (current=${current:-none} end=${end:-} expected at least ${END_BEFORE[$group]})"
    echo "Group $group replayed everything: offset $current of $end, lag 0 (was at ${END_BEFORE[$group]} before the reset)"
done
# A late side effect of a replayed message would show up within a few seconds.
sleep 10
echo "Replay finished ${SECONDS}s into the script, $((SECONDS - started))s after the start"

snapshot "$after"
if ! diff -u "$before" "$after"; then
    fail "the replay changed the state (diff above)"
fi
echo "Snapshots are identical"
echo "K6 OK"
