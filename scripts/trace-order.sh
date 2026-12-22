#!/usr/bin/env bash
# Checks that one order, from checkout to delivery, is a single trace in Tempo that crosses every service.
# Without ORDER_ID it places, pays and confirms a new order first and waits for its delivery; start the
# stack with short SHIPPING_DISPATCH_DELAY and SHIPPING_DELIVERY_DELAY or this waits up to 2 minutes.
# Needs the stack with telemetry on: TELEMETRY_ENABLED=true docker compose --profile observability up -d
# On k3d (STACK=k3d) telemetry is on already; a new order runs with a 2 s shipping delay, put back on exit.
# Usage: scripts/trace-order.sh [ORDER_ID]
set -euo pipefail

BASE_URL="${BASE_URL:-http://localhost:8080}"
KEYCLOAK_URL="${KEYCLOAK_URL:-http://localhost:8180}"
FAIL_PREFIX="TRACE FAILED"
TRACE_TIMEOUT=60
EXPECTED_SERVICES=(gateway order-service inventory-service payment-service wallet-provider shipping-service
    cart-service notification-service order-query-service)
source "$(dirname "$0")/lib.sh"

place_order() {
    local seller buyer buyer_sub run shop product price order balance
    seller=$(token seller1) || fail "no token for seller1"
    buyer=$(token buyer16) || fail "no token for buyer16"
    buyer_sub=$(sub_of "$buyer")
    run="trace-$(date +%s)"
    price=12.34
    request 201 POST /api/shops "$seller" "{\"name\":\"Trace shop $run\",\"slug\":\"$run\"}"
    shop=$(jq -r .id "$BODY")
    request 201 POST /api/products "$seller" "{\"shopId\":\"$shop\",\"name\":\"Traced\",\"price\":$price}"
    product=$(jq -r .id "$BODY")
    set_stock "$seller" "$product" 5

    request 200 GET /api/cart "$buyer"
    for leftover in $(jq -r '.items[].productId' "$BODY"); do
        request 204 DELETE "/api/cart/items/$leftover" "$buyer"
    done
    request 200 PUT "/api/cart/items/$product" "$buyer" '{"quantity":1}'
    request 200 POST /api/checkout "$buyer"
    order=$(jq -r '.orders[0].orderId' "$BODY")
    echo "Order $order placed" >&2
    wait_status "$order" RESERVED "$buyer"

    balance=$(wallet_balance "$buyer_sub")
    if [[ $(jq -n "$balance < $price") == true ]]; then
        top_up "$buyer_sub" "$price" >/dev/null
    fi
    request 202 POST "/api/orders/$order/pay" "$buyer"
    wait_status "$order" PAID "$buyer"
    request 200 POST "/api/orders/$order/confirm" "$seller"
    wait_status "$order" DELIVERED "$buyer" 120
    echo "Order $order delivered" >&2
    echo "$order"
}

trace_file="$(mktemp)"
order_id=${1:-}
if on_k3d; then
    observability_up
fi
if [[ -z $order_id ]]; then
    if on_k3d; then
        # the one EXIT trap of this script, installed only when there is something to restore
        trap 'rm -f "$BODY" "$trace_file"; k3d_restore' EXIT
        k3d_upgrade --set apps.shipping.env.SHIPPING_DISPATCH_DELAY=2s --set apps.shipping.env.SHIPPING_DELIVERY_DELAY=2s
        wait_healthy "http://localhost:8086"
    fi
    order_id=$(place_order)
fi
trace_id=$(trace_id_of "$order_id")
echo "Order $order_id is trace $trace_id"

if [[ -z $(trap -p EXIT | grep k3d_restore) ]]; then
    trap 'rm -f "$BODY" "$trace_file"' EXIT
fi
# Tempo has answered with "batches" and with "resourceSpans" over the versions; read both.
spans='(.batches // .resourceSpans // .trace.resourceSpans // [])[]
    | (.resource.attributes[]? | select(.key == "service.name") | .value.stringValue) as $service
    | (.scopeSpans // .instrumentationLibrarySpans // [])[] | .spans[] | . + {service: $service}'
deadline=$((SECONDS + TRACE_TIMEOUT))
while :; do
    missing=()
    if curl -fsS --max-time 10 -o "$trace_file" "$TEMPO_URL/api/traces/$trace_id" 2>/dev/null; then
        found=$(jq -r "[$spans | .service] | unique | .[]" "$trace_file")
    else
        found=""
    fi
    for service in "${EXPECTED_SERVICES[@]}"; do
        grep -qxF -- "$service" <<<"$found" || missing+=("$service")
    done
    ((${#missing[@]} == 0)) && break
    if ((SECONDS >= deadline)); then
        fail "trace $trace_id lacks ${missing[*]} after ${TRACE_TIMEOUT}s (found: $(paste -sd' ' <<<"$found"))"
    fi
    sleep 2
done

span_count=$(jq "[$spans] | length" "$trace_file")
# An outbox span starts when the row was written and ends when Kafka took it: its length is the wait.
outbox_wait=$(jq -r "[$spans | select(.name | startswith(\"outbox \"))
    | ((.endTimeUnixNano | tonumber) - (.startTimeUnixNano | tonumber)) / 1e6]
    | if length == 0 then \"none\" else (max | floor | tostring) + \" ms\" end" "$trace_file")
explore=$(jq -rn --arg id "$trace_id" \
    '{datasource: "tempo", queries: [{refId: "A", queryType: "traceql", query: $id}]} | tojson | @uri')
echo "Services: ${EXPECTED_SERVICES[*]}"
echo "Spans: $span_count"
echo "Longest outbox wait: $outbox_wait"
echo "Grafana: $GRAFANA_URL/explore?left=$explore"
echo "TRACE OK"
