#!/usr/bin/env bash
# K3 (phase 5a): duplicate checkouts under load. 15 buyers x 20 rounds; each round fires 5 checkouts at once
# (two with one Idempotency-Key, three without), and must create exactly one checkout.
# 1. Creates a shop and a product (price 10.00, stock 1,000,000) as seller1.
# 2. Runs scripts/k6/k3-duplicate-checkout.js in Docker; k6 itself checks the answers of every round.
# 3. Checks the orders database: since the start, the 15 buyers have exactly one checkout per round and one
#    set of orders per checkout (count(*) = count(DISTINCT checkout_id) = rounds), and rows in `checkouts` = rounds.
# Prints "K3 OK ..." or "K3 FAILED: ..." (exit 1). Result: scripts/k6/results/$RESULT.json; RESULT defaults to
# k3-duplicate-checkout-phase-5a, so set it to keep a rerun from overwriting the committed result.
# Usage: [RESULT=name] scripts/k3-duplicate-checkout.sh
set -euo pipefail

cd "$(dirname "$0")/.."
BASE_URL="${BASE_URL:-http://localhost:8080}"
KEYCLOAK_URL="${KEYCLOAK_URL:-http://localhost:8180}"
FAIL_PREFIX="K3 FAILED"
source scripts/lib.sh
require_compose

RESULT="${RESULT:-k3-duplicate-checkout-phase-5a}"
BUYERS=15

sql() {
    docker compose exec -T postgres psql -U orders -d orders -tA -c "$1"
}

wait_healthy "$BASE_URL"
seller=$(token seller1) || fail "no token for seller1"
request 201 POST /api/shops "$seller" "{\"name\":\"K3\",\"slug\":\"k3-$(date +%s)\"}"
shop=$(jq -r .id "$BODY")
request 201 POST /api/products "$seller" "{\"shopId\":\"$shop\",\"name\":\"K3 product\",\"price\":10.00}"
product=$(jq -r .id "$BODY")
# The stock row appears shortly after the product.
deadline=$((SECONDS + 30))
until [[ $(call PUT "/api/inventory/$product" "$seller" '{"available":1000000}') == 200 ]]; do
    ((SECONDS < deadline)) || fail "no stock row for product $product: $(cat "$BODY")"
    sleep 0.5
done

subs=""
for n in $(seq 1 "$BUYERS"); do
    sub=$(sub_of "$(token "$(printf 'buyer%02d' "$n")")") || fail "no token for buyer$n"
    subs+="'$sub',"
done
subs=${subs%,}

started_at=$(date -u +%FT%TZ)
mkdir -p scripts/k6/results
k6_status=0
docker run --rm --network host --user "$(id -u):$(id -g)" \
    -e BASE_URL="$BASE_URL" -e KEYCLOAK_URL="$KEYCLOAK_URL" -e PRODUCT_ID="$product" \
    -v "$PWD/scripts/k6:/scripts:ro" -v "$PWD/scripts/k6/results:/results" \
    grafana/k6:2.4.0 run --summary-export="/results/$RESULT.json" /scripts/k3-duplicate-checkout.js || k6_status=$?
[[ -f scripts/k6/results/$RESULT.json ]] || fail "k6 produced no result (exit $k6_status)"
((k6_status == 0)) || fail "k6 exited with $k6_status (a threshold or a check failed)"

result=scripts/k6/results/$RESULT.json
rounds=$(jq -er '.metrics.iterations.count' "$result")
created=$(jq -er '.metrics.checkouts_created.count' "$result")
replayed=$(jq -er '.metrics.checkouts_replayed.count' "$result")
empty=$(jq -er '.metrics.checkouts_empty_cart.count' "$result")
p50=$(jq -er '.metrics["http_req_duration{name:checkout}"].med' "$result")
p95=$(jq -er '.metrics["http_req_duration{name:checkout}"]["p(95)"]' "$result")
p99=$(jq -er '.metrics["http_req_duration{name:checkout}"]["p(99)"]' "$result")

orders=$(sql "SELECT count(*) || ' ' || count(DISTINCT checkout_id) FROM orders WHERE buyer_id IN ($subs) AND created_at >= '$started_at'")
[[ $orders == "$rounds $rounds" ]] || fail "orders / distinct checkouts since $started_at: '$orders', expected '$rounds $rounds'"
checkouts=$(sql "SELECT count(*) FROM checkouts WHERE buyer_id IN ($subs) AND created_at >= '$started_at'")
[[ $checkouts == "$rounds" ]] || fail "checkouts rows since $started_at: $checkouts, expected $rounds"
((created == rounds)) || fail "checkouts_created is $created, expected $rounds"

printf 'K3 OK: rounds=%s checkouts_created=%s checkouts_replayed=%s checkouts_empty_cart=%s checkout p50=%.1f ms p95=%.1f ms p99=%.1f ms\n' \
    "$rounds" "$created" "$replayed" "$empty" "$p50" "$p95" "$p99"
