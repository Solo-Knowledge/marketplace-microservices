#!/usr/bin/env bash
# Demo data for the web UI: two shops with three products each, 20 in stock.
# Each buyer1 and buyer2 starts with 1000.00 in the wallet provider (topped up to it when below).
# Usage: scripts/seed-demo.sh [base_url] [keycloak_url] [monolith_url] [wallet_url]
# Safe to run again: a shop whose slug already exists is skipped with its products.
set -euo pipefail

BASE_URL="${1:-http://localhost:8080}"
KEYCLOAK_URL="${2:-http://localhost:8180}"
# The gateway is up before the services behind it.
MONOLITH_URL="${3:-http://localhost:8090}"
WALLET_URL="${4:-http://localhost:8085}"
FAIL_PREFIX="SEED FAILED"
STOCK=20
source "$(dirname "$0")/lib.sh"

# seed_shop SELLER NAME SLUG then "name|description|price" per product
seed_shop() {
    local seller=$1 name=$2 slug=$3
    shift 3
    local bearer status shop_id
    bearer=$(token "$seller") || fail "no token for $seller"
    status=$(call POST /api/shops "$bearer" "$(jq -nc --arg n "$name" --arg s "$slug" '{name: $n, slug: $s}')")
    if [[ $status == 409 ]]; then
        echo "Shop '$name' ($slug) already exists, skipped"
        return
    fi
    [[ $status == 201 ]] || fail "POST /api/shops: expected 201, got $status: $(cat "$BODY")"
    shop_id=$(jq -r .id "$BODY")
    echo "Shop '$name' created for $seller"

    local product product_name description price product_id
    for product in "$@"; do
        IFS='|' read -r product_name description price <<<"$product"
        request 201 POST /api/products "$bearer" "$(jq -nc --arg s "$shop_id" --arg n "$product_name" \
            --arg d "$description" --argjson p "$price" '{shopId: $s, name: $n, description: $d, price: $p}')"
        product_id=$(jq -r .id "$BODY")
        set_stock "$bearer" "$product_id" "$STOCK"
        echo "  $product_name ($price), stock $STOCK"
    done
}

wait_healthy "$BASE_URL"
wait_healthy "$MONOLITH_URL"
wait_healthy "$WALLET_URL"

# fund_buyer USER: tops the wallet up to 1000.00, so running the script again changes nothing
fund_buyer() {
    local bearer sub balance missing
    bearer=$(token "$1") || fail "no token for $1"
    sub=$(sub_of "$bearer")
    balance=$(wallet_balance "$sub")
    missing=$(jq -n "(((1000.00 - $balance) * 100) | round) / 100")
    if [[ $(jq -n "$missing > 0") == true ]]; then
        balance=$(top_up "$sub" "$missing")
    fi
    echo "Wallet of $1: $balance"
}
fund_buyer buyer1
fund_buyer buyer2

seed_shop seller1 "Nhà Trà" nha-tra \
    "Trà Shan tuyết 100g|Trà xanh vùng cao Hà Giang|12.50" \
    "Ấm đất Bát Tràng|Ấm men lam, dung tích 300 ml|35.00" \
    "Bộ chén sứ 6 chiếc|Chén nhỏ uống trà|18.90"

# The last product costs more than the 1000.00 the seed gives each buyer: paying is declined until `scripts/top-up.sh buyer1 12000`.
seed_shop seller2 "Góc Sách" goc-sach \
    "Sổ tay giấy dó|Khổ A5, 120 trang|6.50" \
    "Tuyển tập truyện ngắn|Bìa mềm|9.80" \
    "Bộ sách sưu tầm bìa da|Giá cao để demo thanh toán bị từ chối|12000.00"

echo "SEED OK"
