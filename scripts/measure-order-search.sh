#!/usr/bin/env bash
# Seller queries of order-query on generated data: order search (none, rare word, common word, no match, two
# words) and the shop overview (30 and 366 days), for the biggest shop and a small one, under three index sets.
# Data goes to its own database (order_query_bench), served by a throw-away container of the service with the
# listener off, so the real read model and its consumer group are untouched. Both are removed on exit.
# Shops: one with 10% of ORDERS (100,000 of a million) for seller1, one with 1,000 for seller2, the rest in
# shops of 1,000 orders of made-up sellers. The figures depend on the machine: record it with them.
# Index sets: V1 (nothing added), trigram (GIN on search_text), paid (seller_id, shop_id, paid_at) INCLUDE (total).
# Usage: scripts/measure-order-search.sh [ORDERS]    default 1000000
set -euo pipefail

cd "$(dirname "$0")/.."
KEYCLOAK_URL="${KEYCLOAK_URL:-http://localhost:8180}"
BENCH_URL="${BENCH_URL:-http://localhost:8091}"
FAIL_PREFIX="MEASURE FAILED"
BASE_URL="$BENCH_URL"
source scripts/lib.sh
require_compose

ORDERS=${1:-1000000}
WARMUP=5
RUNS=100
DB=order_query_bench
CONTAINER="${COMPOSE_PROJECT_NAME:-mp}-oq-bench"
work=$(mktemp -d)

psql_admin() { docker compose exec -T -e PGOPTIONS="-c client_min_messages=warning" postgres psql -U postgres -v ON_ERROR_STOP=1 "$@"; }

cleanup() {
    docker rm -f "$CONTAINER" >/dev/null 2>&1 || true
    psql_admin -d postgres -c "DROP DATABASE IF EXISTS $DB WITH (FORCE)" >/dev/null 2>&1 || true
    rm -rf "$work" "$BODY"
}
trap cleanup EXIT

big=$((ORDERS / 10))
small=1000
((big + small < ORDERS)) || fail "ORDERS=$ORDERS is too small (needs more than $((big + small)))"
seller1=$(sub_of "$(token seller1)")
seller2=$(sub_of "$(token seller2)")
[[ -n $seller1 && -n $seller2 ]] || fail "no seller token"

echo "Creating $DB and starting $CONTAINER (Flyway builds the schema)"
docker rm -f "$CONTAINER" >/dev/null 2>&1 || true
psql_admin -d postgres -c "DROP DATABASE IF EXISTS $DB WITH (FORCE)" >/dev/null
psql_admin -d postgres -c "CREATE DATABASE $DB OWNER order_query" >/dev/null
docker compose run -d --no-deps --name "$CONTAINER" -p 8091:8090 \
    -e SPRING_DATASOURCE_URL=jdbc:postgresql://postgres:5432/$DB \
    -e SPRING_KAFKA_LISTENER_AUTO_STARTUP=false order-query >/dev/null
wait_healthy "$BENCH_URL" 120

echo "Generating $ORDERS orders: shop of seller1 $big, shop of seller2 $small, the rest in shops of 1000"
started=$SECONDS
psql_admin -d $DB -v orders="$ORDERS" -v big="$big" -v small="$small" -v s1="$seller1" -v s2="$seller2" -f - >/dev/null <<'SQL'
SELECT setseed(0.42);
CREATE TEMP TABLE gen AS
SELECT i,
       CASE WHEN i <= :big THEN 0 WHEN i <= :big + :small THEN 1 ELSE 2 + (i - :big - :small - 1) / 1000 END AS shop_n
FROM generate_series(1, :orders) i;
CREATE INDEX ON gen (i);

CREATE TEMP TABLE gen_lines AS
SELECT g.i, p AS position, g.shop_n,
       (ARRAY['Áo thun', 'Áo khoác', 'Áo sơ mi', 'Quần jean', 'Giày thể thức', 'Túi xách', 'Mũ lưỡi trai',
              'Đồng hồ', 'Tai nghe', 'Bàn phím'])[1 + floor(random() * 10)::int] AS base,
       (random() * 30)::int AS variant,
       (1 + floor(random() * 5))::int AS quantity,
       (10 + floor(random() * 90))::numeric(14,2) AS unit_price
FROM gen g CROSS JOIN LATERAL generate_series(1, 1 + (abs(hashtext(g.i::text)) % 3)) p;

-- the rare word: exactly 10 orders of the big shop
UPDATE gen_lines SET base = base || ' hiem7731' WHERE position = 1 AND shop_n = 0 AND i IN (
    SELECT 1 + (k * (:big / 11)) FROM generate_series(0, 9) k);

INSERT INTO orders (order_id, buyer_id, shop_id, shop_name, seller_id, status, total, created_at, updated_at,
                    version, paid_at, search_text)
SELECT md5('order' || g.i)::uuid, 'buyer-' || (g.i % 5000), md5('shop' || g.shop_n)::uuid, 'Shop ' || g.shop_n,
       CASE g.shop_n WHEN 0 THEN :'s1' WHEN 1 THEN :'s2' ELSE 'seller-' || g.shop_n END,
       CASE WHEN g.i % 5 <> 0 THEN 'PAID' ELSE 'PENDING' END,
       l.total, c.created_at, c.created_at, 1,
       CASE WHEN g.i % 5 <> 0 THEN c.created_at + interval '5 minutes' END,
       l.names
FROM gen g
CROSS JOIN LATERAL (SELECT now() - interval '1 hour' - random() * interval '364 days' AS created_at) c
JOIN (SELECT i, sum(unit_price * quantity) AS total,
             lower(unaccent(normalize(string_agg(base || ' ' || variant, E'\n' ORDER BY position), NFC))) AS names
      FROM gen_lines GROUP BY i) l ON l.i = g.i;

INSERT INTO order_lines (order_id, position, product_id, product_name, unit_price, quantity)
SELECT md5('order' || i)::uuid, position - 1, md5('product' || shop_n || base)::uuid, base || ' ' || variant,
       unit_price, quantity
FROM gen_lines;
SQL
psql_admin -d $DB -c "VACUUM (ANALYZE)" >/dev/null
echo "Generated in $((SECONDS - started)) s"

big_shop=$(psql_admin -d $DB -tAc "SELECT md5('shop0')::uuid")
small_shop=$(psql_admin -d $DB -tAc "SELECT md5('shop1')::uuid")
for word in "áo" "hiem7731" "khongco"; do
    echo "  orders with '$word' in the big shop: $(psql_admin -d $DB -tAc "SELECT count(*) FROM orders WHERE shop_id = '$big_shop' AND search_text LIKE '%$(psql_admin -d $DB -tAc "SELECT lower(unaccent('$word'))")%'")"
done
echo "  table size: $(psql_admin -d $DB -tAc "SELECT pg_size_pretty(pg_total_relation_size('orders'))") (orders with indexes)"

today=$(TZ=Asia/Ho_Chi_Minh date +%F)
from30=$(TZ=Asia/Ho_Chi_Minh date -d "$today - 29 days" +%F)
from366=$(TZ=Asia/Ho_Chi_Minh date -d "$today - 365 days" +%F)

# measure LABEL SHOP_NAME SHOP_ID PATH QUERY("k=v&k=v") TOKEN: 5 warm-up calls, then 100 timed ones; prints a table row
measure() {
    local label=$1 shop_name=$2 shop_id=$3 path=$4 query=$5 bearer=$6
    local args=(-sS --max-time 30 -o /dev/null -w '%{http_code} %{time_total}\n' -H "Authorization: Bearer $bearer" --get)
    local pair
    if [[ -n $query ]]; then
        while IFS= read -r pair; do args+=(--data-urlencode "$pair"); done < <(tr '&' '\n' <<<"$query")
    fi
    local url="$BENCH_URL/api/seller/shops/$shop_id/$path" i
    : >"$work/times"
    for ((i = 0; i < WARMUP + RUNS; i++)); do
        read -r status seconds < <(curl "${args[@]}" "$url") || fail "$label: no response"
        [[ $status == 200 ]] || fail "$label ($shop_name): expected 200, got $status"
        ((i < WARMUP)) || echo "$seconds" >>"$work/times"
    done
    sort -n "$work/times" | awk -v label="$label" -v shop="$shop_name" \
        '{ v[NR] = $1 * 1000 } END { printf "| %s | %s | %.1f | %.1f | %.1f |\n", label, shop, v[int(NR * 0.5 + 0.5)], v[int(NR * 0.95 + 0.999999)], v[NR] }'
}

run_set() {
    local set=$1
    psql_admin -d $DB -c "DROP INDEX IF EXISTS idx_orders_search" -c "DROP INDEX IF EXISTS idx_orders_shop_paid" >/dev/null
    case $set in
    trigram) psql_admin -d $DB -c "CREATE INDEX idx_orders_search ON orders USING gin (search_text gin_trgm_ops)" >/dev/null ;;
    paid) psql_admin -d $DB -c "CREATE INDEX idx_orders_shop_paid ON orders (seller_id, shop_id, paid_at) INCLUDE (total) WHERE paid_at IS NOT NULL" >/dev/null ;;
    esac
    psql_admin -d $DB -c "VACUUM (ANALYZE) orders" >/dev/null
    psql_admin -d $DB -c "SELECT pg_stat_reset()" >/dev/null
    echo
    echo "### Index set: $set ($ORDERS orders, $RUNS runs after $WARMUP warm-up, ms)"
    echo
    echo "| Query | Shop | p50 | p95 | max |"
    echo "|---|---|---|---|---|"
    local shop_name shop_id bearer
    for shop_name in big small; do
        if [[ $shop_name == big ]]; then shop_id=$big_shop; bearer=$(token seller1); else shop_id=$small_shop; bearer=$(token seller2); fi
        measure "no filter" "$shop_name" "$shop_id" orders "" "$bearer"
        measure "rare word" "$shop_name" "$shop_id" orders "q=hiem7731" "$bearer"
        measure "common word" "$shop_name" "$shop_id" orders "q=áo" "$bearer"
        measure "no match" "$shop_name" "$shop_id" orders "q=khongco" "$bearer"
        measure "two words" "$shop_name" "$shop_id" orders "q=ao hiem7731" "$bearer"
        measure "overview 30 days" "$shop_name" "$shop_id" orders/summary "from=$from30&to=$today" "$bearer"
        measure "overview 366 days" "$shop_name" "$shop_id" orders/summary "from=$from366&to=$today" "$bearer"
    done
    echo
    psql_admin -d $DB -c "SELECT s.indexrelname AS index, pg_size_pretty(pg_relation_size(s.indexrelid)) AS size, s.idx_scan
        FROM pg_stat_user_indexes s WHERE s.relname = 'orders' ORDER BY 1" | sed 's/^/    /'
}

for set in V1 trigram paid; do
    run_set "$set"
done
psql_admin -d $DB -c "DROP INDEX IF EXISTS idx_orders_search" -c "DROP INDEX IF EXISTS idx_orders_shop_paid" >/dev/null
echo "SEARCH MEASURED: $ORDERS orders on $(nproc) CPUs, $(free -m | awk '/^Mem:/ { print $2 }') MB RAM, load $(cut -d' ' -f1-3 /proc/loadavg)"
