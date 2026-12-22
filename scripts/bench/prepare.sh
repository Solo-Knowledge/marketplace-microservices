#!/usr/bin/env bash
# Puts the k3d system back to a known empty state and seeds it for a benchmark run (plan 8b-1, section 8.4).
# 1. Reinstalls release `marketplace` for the layer (values-bench-LAYER.yaml) and deletes every PVC of the
#    namespace, so Kafka, PostgreSQL, Redis and Keycloak start empty. Release `monitor` is not touched.
#    `helm uninstall` rather than `helm upgrade`: an upgrade keeps the PVCs of the StatefulSets.
# 2. Waits for the gateway, the order route and the order-query route.
# 3. Creates buyers bench-buyer-00001 ... BUYERS (password = user name) with 1000000.00 in the wallet.
# 4. Creates a shop of seller1 with 200 products (price 10.00, stock 1000000 each).
# 5. Takes a token per buyer and one for the seller from the long-lived client marketplace-bench.
# Writes into WORKDIR (outside the repo, it holds tokens): tokens.json, products.json, seller-token, state.json.
# Usage: STACK=k3d [BENCH_CPU_REQUEST=100m] [BENCH_HELM_ARGS=...] scripts/bench/prepare.sh layer1|layer2 BUYERS WORKDIR
# Prints "PREPARE OK: <seconds> s" or "PREPARE FAILED: ..." (exit 1).
set -euo pipefail

cd "$(dirname "$0")/../.."
STACK="${STACK:-k3d}"
BASE_URL="${BASE_URL:-http://localhost:8080}"
KEYCLOAK_URL="${KEYCLOAK_URL:-http://localhost:8180}"
KEYCLOAK_ADMIN_PASSWORD="${KEYCLOAK_ADMIN_PASSWORD:-admin}"
FAIL_PREFIX="PREPARE FAILED"
source scripts/lib.sh
on_k3d || fail "prepare.sh runs on k3d only (STACK=k3d)"

layer=${1:-}
buyers=${2:-}
workdir=${3:-}
[[ $layer == layer1 || $layer == layer2 ]] || fail "usage: prepare.sh layer1|layer2 BUYERS WORKDIR"
[[ $buyers =~ ^[1-9][0-9]*$ ]] || fail "BUYERS must be a positive integer, got '$buyers'"
[[ -n $workdir ]] || fail "usage: prepare.sh layer1|layer2 BUYERS WORKDIR"
values="deploy/helm/marketplace/values-bench-$layer.yaml"
[[ -f $values ]] || fail "$values does not exist"

PRODUCTS=200
STOCK=1000000
BALANCE=1000000.00
started=$SECONDS
mkdir -p "$workdir"
chmod 700 "$workdir"
rm -rf "$workdir/tokens.d"
rm -f "$workdir"/{tokens.json,products.json,seller-token,state.json}

if [[ -n ${BENCH_CPU_REQUEST:-} ]]; then
    BENCH_HELM_ARGS="${BENCH_HELM_ARGS:-} --set appCpuRequest=$BENCH_CPU_REQUEST"
fi

echo "Reinstalling release marketplace for $layer"
if helm status marketplace -n marketplace >/dev/null 2>&1; then
    helm uninstall marketplace -n marketplace --wait || fail "helm uninstall failed"
fi
# On a first run there is no cluster yet (k3d-up.sh creates it) and no namespace to clean.
if kubectl get namespace marketplace >/dev/null 2>&1; then
    kubectl delete pvc --all -n marketplace --wait || fail "could not delete the PVCs of namespace marketplace"
fi
HELM_EXTRA_ARGS="-f $values ${BENCH_HELM_ARGS:-}" scripts/k3d-up.sh || fail "k3d-up.sh failed"

wait_healthy "$BASE_URL"
# Keycloak imports the realm on a fresh database; the first token waits for that.
deadline=$((SECONDS + 180))
until probe=$(token buyer1 2>/dev/null); do
    ((SECONDS < deadline)) || fail "Keycloak gives no token for buyer1 after 180 s"
    sleep 2
done
wait_order_routed "$probe" 300 # fresh JVMs under a CPU limit start slowly
wait_order_query_routed "$probe" 300

# bench_token USER: a token of the benchmark client (4 hours)
bench_token() {
    curl -fsS --max-time 10 "$KEYCLOAK_URL/realms/marketplace/protocol/openid-connect/token" \
        -d grant_type=password -d client_id=marketplace-bench -d "username=$1" -d "password=$1" |
        jq -er .access_token
}
export -f bench_token
export KEYCLOAK_URL

echo "Making sure $buyers buyers exist with at least $BALANCE in the wallet"
ensure_buyers bench-buyer- 1 "$buyers" "$BALANCE"

# The gateway limits each user to 5 requests/s (burst 10), and the seller makes about 2 x $PRODUCTS calls:
# a 429 is waited out, as is a 404/5xx while a new product or the gateway route is still propagating.
seller=$(bench_token seller1) || fail "no token for seller1"
# retry_request EXPECTED METHOD PATH JSON [SECONDS=60]
retry_request() {
    local deadline=$((SECONDS + ${5:-60})) status
    while :; do
        status=$(call "$2" "$3" "$seller" "$4")
        [[ $status == "$1" ]] && return 0
        ((SECONDS < deadline)) || fail "$2 $3: expected $1, got $status: $(cat "$BODY")"
        sleep 0.5
    done
}

echo "Seller creates the shop and $PRODUCTS products"
retry_request 201 POST /api/shops "{\"name\":\"Bench\",\"slug\":\"bench-$(date +%s)\"}"
shop=$(jq -r .id "$BODY")
product_ids=()
for n in $(seq 1 "$PRODUCTS"); do
    retry_request 201 POST /api/products "{\"shopId\":\"$shop\",\"name\":\"Bench product $n\",\"price\":10.00}"
    product=$(jq -r .id "$BODY")
    # The stock row exists only after catalog's event reached inventory.
    retry_request 200 PUT "/api/inventory/$product" "{\"available\":$STOCK}" 90
    product_ids+=("$product")
done
printf '%s\n' "${product_ids[@]}" | jq -R . | jq -s . >"$workdir/products.json"

echo "Taking a token for each of the $buyers buyers"
mkdir -p "$workdir/tokens.d"
seq 1 "$buyers" | xargs -P 16 -I{} bash -c \
    'n=$(printf "bench-buyer-%05d" {}); bench_token "$n" >"$1/$(printf %05d {})"' _ "$workdir/tokens.d" ||
    fail "could not get the tokens of the buyers"
for n in $(seq 1 "$buyers"); do
    cat "$workdir/tokens.d/$(printf %05d "$n")"
done | jq -R . | jq -s . >"$workdir/tokens.json"
rm -rf "$workdir/tokens.d"
printf '%s\n' "$seller" >"$workdir/seller-token"
chmod 600 "$workdir/tokens.json" "$workdir/seller-token"

[[ $(jq length "$workdir/tokens.json") == "$buyers" ]] || fail "tokens.json does not hold $buyers tokens"
[[ $(jq length "$workdir/products.json") == "$PRODUCTS" ]] || fail "products.json does not hold $PRODUCTS products"
jq -n --argjson products "$PRODUCTS" --argjson stock "$STOCK" --argjson buyers "$buyers" \
    --argjson rev "$(helm history marketplace -n marketplace --max 1 -o json | jq '.[0].revision')" \
    --arg tag "$(helm get values marketplace -n marketplace -o json | jq -r '.imageTag // ""')" \
    '{products: $products, stockPerProduct: $stock, buyers: $buyers, orders: 0, helmRevision: $rev, imageTag: $tag}' \
    >"$workdir/state.json"

echo "PREPARE OK: $((SECONDS - started)) s"
