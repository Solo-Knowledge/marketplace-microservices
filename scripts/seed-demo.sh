#!/usr/bin/env bash
# Demo data for the web UI: two shops with three products each, 20 in stock.
# Usage: scripts/seed-demo.sh [base_url] [keycloak_url] [monolith_url]
# Safe to run again: a shop whose slug already exists is skipped with its products.
set -euo pipefail

BASE_URL="${1:-http://localhost:8080}"
KEYCLOAK_URL="${2:-http://localhost:8180}"
# The gateway is up before the services behind it.
MONOLITH_URL="${3:-http://localhost:8090}"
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

seed_shop seller1 "Nhà Trà" nha-tra \
    "Trà Shan tuyết 100g|Trà xanh vùng cao Hà Giang|12.50" \
    "Ấm đất Bát Tràng|Ấm men lam, dung tích 300 ml|35.00" \
    "Bộ chén sứ 6 chiếc|Chén nhỏ uống trà|18.90"

# The last product costs more than the fake wallet limit (phase 4a, 10000.00): paying for it is declined.
seed_shop seller2 "Góc Sách" goc-sach \
    "Sổ tay giấy dó|Khổ A5, 120 trang|6.50" \
    "Tuyển tập truyện ngắn|Bìa mềm|9.80" \
    "Bộ sách sưu tầm bìa da|Giá cao để demo thanh toán bị từ chối|12000.00"

echo "SEED OK"
