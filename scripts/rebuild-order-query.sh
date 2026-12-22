#!/usr/bin/env bash
# Rebuilds the read model of order-query from order-events alone and checks that nothing changed.
# 1. Waits until the group has no lag, then records (id, version) from the order service's database,
#    the three read model tables and the topic's LOG-END-OFFSET.
# 2. Stops order-query, empties the read model (and processed_messages, or every message would count as a
#    duplicate) and rewinds the group to the beginning of order-events.
# 3. Starts it again and waits until the committed offset passes the recorded end. This holds even with
#    traffic going on, unlike "lag 0".
# 4. Records the same again. Orders whose version did not change in the order service meanwhile must have
#    the same rows as before, and the same status and version as the order service.
# Prints the rate of the replay alone (from processed_messages) and REBUILD OK with the rate including the JVM start, or the diff and REBUILD FAILED. Whatever it stops it starts again.
# Usage: scripts/rebuild-order-query.sh
set -euo pipefail

cd "$(dirname "$0")/.."
BASE_URL="${BASE_URL:-http://localhost:8080}"
KEYCLOAK_URL="${KEYCLOAK_URL:-http://localhost:8180}"
ORDER_QUERY_URL="${ORDER_QUERY_URL:-http://localhost:8090}"
FAIL_PREFIX="REBUILD FAILED"
source scripts/lib.sh
require_compose

GROUP=order-query-service
TOPIC=order-events
REPLAY_TIMEOUT="${REPLAY_TIMEOUT:-600}"

work=$(mktemp -d)
restore() {
    rm -rf "$work" "$BODY"
    docker compose start order-query >/dev/null 2>&1 || true
}
trap restore EXIT

# wait_lag_zero SECONDS
wait_lag_zero() {
    local deadline=$((SECONDS + $1))
    until [[ $(total_lag "$GROUP") == 0 ]]; do
        ((SECONDS < deadline)) || fail "group $GROUP still has lag after $1s (lag: $(total_lag "$GROUP"))"
        sleep 1
    done
}

# read_model DIR: the three tables, every row starting with order_id
read_model() {
    mkdir -p "$1"
    sql order_query "SELECT * FROM orders ORDER BY order_id" >"$1/orders"
    sql order_query "SELECT * FROM order_lines ORDER BY order_id, position" >"$1/order_lines"
    sql order_query "SELECT * FROM order_timeline ORDER BY order_id, version" >"$1/order_timeline"
    sql order_query "SELECT order_id, status, version FROM orders ORDER BY order_id" >"$1/status"
}

# only_ids IDS FILE: the rows of FILE whose first field is in IDS
only_ids() {
    awk -F'|' 'NR == FNR { keep[$1]; next } $1 in keep' "$1" "$2"
}

wait_healthy "$ORDER_QUERY_URL"
echo "Waiting for $GROUP to catch up"
wait_lag_zero 60
sql orders "SELECT id, version FROM orders ORDER BY id" >"$work/source-before"
read_model "$work/before"
read -r current end lag <<<"$(offsets "$GROUP")"
[[ ${current:-none} != none && $lag == 0 && $end -gt 0 ]] ||
    fail "group $GROUP is not fully consumed (current=$current end=${end:-} lag=${lag:-})"
echo "Before: $(wc -l <"$work/before/orders") orders in the read model, $TOPIC ends at $end"

echo "Stopping order-query, emptying the read model, rewinding $GROUP"
docker compose stop order-query >/dev/null 2>&1 || fail "could not stop order-query"
sql order_query "TRUNCATE orders, order_lines, order_timeline, processed_messages" >/dev/null
docker compose exec -T kafka "$KAFKA_BIN/kafka-consumer-groups.sh" --bootstrap-server localhost:9092 \
    --group "$GROUP" --topic "$TOPIC" --reset-offsets --to-earliest --execute >/dev/null ||
    fail "could not reset the offsets of group $GROUP (is it still active?)"
read -r current _ _ <<<"$(offsets "$GROUP")"
[[ ${current:-none} == 0 ]] || fail "group $GROUP was not rewound (current=${current:-none})"

started=$SECONDS
docker compose start order-query >/dev/null 2>&1 || fail "could not start order-query"
wait_healthy "$ORDER_QUERY_URL" 120
deadline=$((started + REPLAY_TIMEOUT))
while :; do
    read -r current _ _ <<<"$(offsets "$GROUP")"
    [[ ${current:-none} != none && $current -ge $end ]] && break
    ((SECONDS < deadline)) || fail "replay did not reach offset $end within ${REPLAY_TIMEOUT}s (at ${current:-none})"
    sleep 1
done
elapsed=$((SECONDS - started))
wait_lag_zero 60

read_model "$work/after"
sql orders "SELECT id, status, version FROM orders ORDER BY id" >"$work/source-after"

# Compared: orders with the same version in the order service before and after, which the read model also
# had at that version before (an order whose OrderPlaced or change was still in the outbox is left out).
awk -F'|' '
    FILENAME == ARGV[1] { before[$1] = $2; next }
    FILENAME == ARGV[2] { model[$1] = $3; next }
    ($1 in before) && before[$1] == $3 && model[$1] == $3 { print $1 }
' "$work/source-before" "$work/before/status" "$work/source-after" >"$work/stable"
compared=$(wc -l <"$work/stable")
changed=$(($(wc -l <"$work/source-after") - compared))

failed=0
for table in orders order_lines order_timeline; do
    if ! diff -u --label "before/$table" --label "after/$table" \
        <(only_ids "$work/stable" "$work/before/$table") <(only_ids "$work/stable" "$work/after/$table"); then
        failed=1
    fi
done
if ! diff -u --label "order service (id, status, version)" --label "read model (order_id, status, version)" \
    <(only_ids "$work/stable" "$work/source-after") <(only_ids "$work/stable" "$work/after/status"); then
    failed=1
fi
((compared > 0)) || fail "no order to compare"
((failed == 0)) || fail "the rebuilt read model differs (diff above)"

# processed_messages was truncated, so its time span covers the replay alone, without the JVM start.
IFS='|' read -r replayed span <<<"$(sql order_query "SELECT count(*), COALESCE(EXTRACT(EPOCH FROM max(processed_at) - min(processed_at)), 0) FROM processed_messages")"
consumers=$(docker compose exec -T order-query printenv ORDER_QUERY_CONSUMERS 2>/dev/null | tr -d '\r' || true)
consumers=${consumers:-?}
if [[ $(jq -n "${span:-0} > 0") == true ]]; then
    replay_rate="$(jq -n "(($replayed / $span) | floor)")/s"
    span_text=$(jq -rn "(($span * 100 | round) / 100)")
else
    replay_rate="n/a"
    span_text=0
fi
echo "Replay alone: $replayed messages in ${span_text}s ($replay_rate), consumers=$consumers"

seconds=$((elapsed > 0 ? elapsed : 1))
echo "REBUILD OK: $end messages in ${elapsed}s ($((end / seconds))/s), $compared orders compared, $changed changed meanwhile"
