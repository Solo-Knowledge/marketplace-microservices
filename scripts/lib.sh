# Helpers shared by the scripts in this folder. Source it after setting BASE_URL and KEYCLOAK_URL.
# Needs curl and jq.

BODY="$(mktemp)"
trap 'rm -f "$BODY"' EXIT

fail() {
    echo "${FAIL_PREFIX:-FAILED}: $*" >&2
    exit 1
}

# token USER: demo users have their user name as password (see keycloak/marketplace-realm.json)
token() {
    curl -fsS --max-time 10 "$KEYCLOAK_URL/realms/marketplace/protocol/openid-connect/token" \
        -d grant_type=password -d client_id=marketplace-cli -d "username=$1" -d "password=$1" |
        jq -er .access_token
}

# call METHOD PATH [TOKEN] [JSON]: prints the HTTP status; leaves the response body in $BODY
call() {
    local method=$1 path=$2 bearer=${3:-} data=${4:-}
    local args=(-sS --max-time 10 -o "$BODY" -w '%{http_code}' -X "$method")
    if [[ -n $bearer ]]; then
        args+=(-H "Authorization: Bearer $bearer")
    fi
    if [[ -n $data ]]; then
        args+=(-H 'Content-Type: application/json' -d "$data")
    fi
    curl "${args[@]}" "$BASE_URL$path" || fail "$method $path: no response"
}

# request EXPECTED_STATUS METHOD PATH [TOKEN] [JSON]; leaves the response body in $BODY
request() {
    local expected=$1 method=$2 path=$3
    local status
    status=$(call "$method" "$path" "${4:-}" "${5:-}")
    [[ $status == "$expected" ]] || fail "$method $path: expected $expected, got $status: $(cat "$BODY")"
}

# expect JQ_FILTER: the last response body must satisfy it
expect() {
    jq -e "$1" "$BODY" >/dev/null || fail "expected $1, got: $(cat "$BODY")"
}

# set_stock TOKEN PRODUCT_ID QUANTITY: creates the stock row on first use
set_stock() {
    request 200 PUT "/api/inventory/$2" "$1" "{\"available\":$3}"
}

# wait_healthy URL [SECONDS]: until URL/actuator/health reports UP
wait_healthy() {
    local url=$1 timeout=${2:-90}
    echo "Waiting for $url/actuator/health"
    local deadline=$((SECONDS + timeout))
    until curl -fsS --max-time 5 "$url/actuator/health" 2>/dev/null | jq -e '.status == "UP"' >/dev/null 2>&1; do
        ((SECONDS < deadline)) || fail "$url health is not UP after ${timeout}s"
        sleep 2
    done
}

# Chaos mode: the monolith and the gateway reach inventory and payment through Toxiproxy.
# Extra variables in the caller's environment (timeouts, switches) are passed on to Compose.
TOXIPROXY_URL="${TOXIPROXY_URL:-http://localhost:8474}"
chaos_up() {
    INVENTORY_URL=http://toxiproxy:18082 PAYMENT_URL=http://toxiproxy:18083 \
        GATEWAY_INVENTORY_URL=http://toxiproxy:18082 docker compose --profile chaos up -d
}

# toxic_latency PROXY MILLIS STREAM...: one latency toxic per stream (upstream, downstream)
toxic_latency() {
    local proxy=$1 millis=$2 stream
    shift 2
    for stream in "$@"; do
        curl -fsS --max-time 5 -o /dev/null -X POST "$TOXIPROXY_URL/proxies/$proxy/toxics" \
            -H 'Content-Type: application/json' \
            -d "{\"name\":\"latency_$stream\",\"type\":\"latency\",\"stream\":\"$stream\",\"attributes\":{\"latency\":$millis}}" ||
            fail "could not add latency to $proxy ($stream)"
    done
}

# toxic_clear PROXY: removes every toxic from the proxy
toxic_clear() {
    local name
    for name in $(curl -fsS --max-time 5 "$TOXIPROXY_URL/proxies/$1/toxics" | jq -r '.[].name'); do
        curl -fsS --max-time 5 -o /dev/null -X DELETE "$TOXIPROXY_URL/proxies/$1/toxics/$name"
    done
}
