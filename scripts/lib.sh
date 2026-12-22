# Helpers shared by the scripts in this folder. Source it after setting BASE_URL and KEYCLOAK_URL.
# Needs curl and jq.

# k3d, kubectl and helm may be installed in ~/.local/bin
[[ -d $HOME/.local/bin ]] && PATH="$HOME/.local/bin:$PATH"

BODY="$(mktemp)"
trap 'rm -f "$BODY"' EXIT

fail() {
    echo "${FAIL_PREFIX:-FAILED}: $*" >&2
    exit 1
}

# STACK picks where the system runs: compose (default) or k3d (see scripts/k3d-up.sh).
STACK="${STACK:-compose}"
[[ $STACK == compose || $STACK == k3d ]] || fail "STACK must be compose or k3d, got '$STACK'"

on_k3d() {
    [[ $STACK == k3d ]]
}

# require_compose: for scripts that still drive Compose directly (profiles, env overrides, docker exec)
require_compose() {
    if on_k3d; then
        fail "$(basename "$0") runs on Compose only (STACK=k3d is not supported)"
    fi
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

# wait_order_routed TOKEN [SECONDS=60]: until the gateway reaches the order service. Needs a buyer's token.
# The order service's own health is not enough: right after order is recreated the gateway can still
# answer 503 for a few seconds, while its cached address of `order` is out of date. Probes with a cancel of
# an order that does not exist, which only the order service answers with 404.
wait_order_routed() {
    local bearer=$1 timeout=${2:-60}
    local deadline=$((SECONDS + timeout))
    until [[ $(curl -sS --max-time 5 -o /dev/null -w '%{http_code}' -X POST -H "Authorization: Bearer $bearer" \
        "$BASE_URL/api/orders/00000000-0000-0000-0000-000000000000/cancel" 2>/dev/null) == 404 ]]; do
        ((SECONDS < deadline)) || fail "the gateway does not reach the order service after ${timeout}s"
        sleep 1
    done
}

# wait_order_query_routed TOKEN [SECONDS=60]: until the gateway reaches order-query (GET /api/orders is 200),
# for the same reason as wait_order_routed.
wait_order_query_routed() {
    local bearer=$1 timeout=${2:-60}
    local deadline=$((SECONDS + timeout))
    until [[ $(curl -sS --max-time 5 -o /dev/null -w '%{http_code}' -H "Authorization: Bearer $bearer" \
        "$BASE_URL/api/orders" 2>/dev/null) == 200 ]]; do
        ((SECONDS < deadline)) || fail "the gateway does not reach order-query after ${timeout}s"
        sleep 1
    done
}

# wait_status ORDER_ID STATUS TOKEN [SECONDS=30]: polls GET /api/orders/ID every 0.5 s until it has STATUS
wait_status() {
    local order_id=$1 wanted=$2 bearer=$3 timeout=${4:-30}
    local deadline=$((SECONDS + timeout)) status="" last="no answer"
    while ((SECONDS < deadline)); do
        status=$(call GET "/api/orders/$order_id" "$bearer") || true
        if [[ $status == 200 ]]; then
            last=$(jq -r .status "$BODY")
            [[ $last == "$wanted" ]] && return 0
        else
            last="HTTP $status"
        fi
        sleep 0.5
    done
    fail "order $order_id did not reach $wanted within ${timeout}s, last status: $last"
}

# wait_cart_empty_of PRODUCT_ID TOKEN [SECONDS=10]: until the buyer's cart no longer holds the product
wait_cart_empty_of() {
    local product_id=$1 bearer=$2 timeout=${3:-10}
    local deadline=$((SECONDS + timeout))
    while ((SECONDS < deadline)); do
        if [[ $(call GET /api/cart "$bearer") == 200 ]] &&
            jq -e --arg p "$product_id" '[.items[].productId] | index($p) | not' "$BODY" >/dev/null; then
            return 0
        fi
        sleep 0.5
    done
    fail "product $product_id is still in the cart after ${timeout}s"
}

# sql DATABASE QUERY: as the database's own user (same name), unaligned, no headers
sql() {
    if on_k3d; then
        kubectl -n marketplace exec -i postgres-0 -- psql -U "$1" -d "$1" -tA -c "$2"
    else
        docker compose exec -T postgres psql -U "$1" -d "$1" -tA -c "$2"
    fi
}

# Kafka's command line tools, run inside the kafka container.
KAFKA_BIN=/opt/kafka/bin

# kafka_cli TOOL ARGS...: runs $KAFKA_BIN/TOOL in the broker (Compose container or k3d pod)
kafka_cli() {
    local tool=$1
    shift
    if on_k3d; then
        kubectl -n marketplace exec -i kafka-0 -- "$KAFKA_BIN/$tool" "$@"
    else
        docker compose exec -T kafka "$KAFKA_BIN/$tool" "$@"
    fi
}

# total_lag GROUP: the summed LAG of the group, or "none" while it has no partitions assigned yet
# (an empty partition without a committed offset counts as lag 0)
total_lag() {
    kafka_cli kafka-consumer-groups.sh --bootstrap-server localhost:9092 \
        --describe --group "$1" 2>/dev/null |
        awk -v g="$1" '$1 == g { if ($4 == "-" && $5 == "0") { rows++ } else if ($6 ~ /^[0-9]+$/) { lag += $6; rows++ } else { bad = 1 } }
            END { if (rows == 0 || bad) print "none"; else print lag }'
}

# offsets GROUP: "<sum of CURRENT-OFFSET> <sum of LOG-END-OFFSET> <sum of LAG>" over the group's partitions;
# "none" while the group has no committed offsets (a "-" counts as unknown, except on a partition that is empty)
offsets() {
    kafka_cli kafka-consumer-groups.sh --bootstrap-server localhost:9092 \
        --describe --group "$1" 2>/dev/null |
        awk -v g="$1" '$1 == g { if ($4 == "-" && $5 == "0") { rows++ } else if ($4 ~ /^[0-9]+$/ && $5 ~ /^[0-9]+$/ && $6 ~ /^[0-9]+$/) { c += $4; e += $5; l += $6; rows++ } else { bad = 1 } }
            END { if (rows == 0 || bad) print "none"; else print c, e, l }'
}

# stack_stop SERVICE...: stops the services. On k3d it scales the Deployment to 0 and remembers the replicas.
declare -A STOPPED_REPLICAS=()
stack_stop() {
    local svc
    if ! on_k3d; then
        docker compose stop "$@"
        return
    fi
    for svc in "$@"; do
        if kubectl -n marketplace get hpa "$svc" >/dev/null 2>&1; then
            fail "$svc has an HPA; turn it off before this script"
        fi
        STOPPED_REPLICAS[$svc]=$(kubectl -n marketplace get deployment "$svc" -o jsonpath='{.spec.replicas}')
        kubectl -n marketplace scale deployment "$svc" --replicas=0
        kubectl -n marketplace wait --for=delete pod -l "app.kubernetes.io/name=$svc" --timeout=120s
    done
}

# stack_start SERVICE...: starts them again (k3d: back to the recorded replicas, 1 when unknown)
stack_start() {
    local svc
    if ! on_k3d; then
        docker compose start "$@"
        return
    fi
    for svc in "$@"; do
        kubectl -n marketplace scale deployment "$svc" --replicas="${STOPPED_REPLICAS[$svc]:-1}"
        unset "STOPPED_REPLICAS[$svc]"
        kubectl -n marketplace rollout status deployment "$svc" --timeout=180s
    done
}

# stack_kill SERVICE: kills it without a graceful stop (k3d: deletes the pod, the Deployment brings a new one)
stack_kill() {
    if on_k3d; then
        kubectl -n marketplace delete pod -l "app.kubernetes.io/name=$1" --wait=false
    else
        docker compose kill "$1"
    fi
}

# k3d_upgrade HELM_ARGS...: helm upgrade of the running release; the first call remembers the revision
# that k3d_restore goes back to.
K3D_BASE_REVISION=""
k3d_upgrade() {
    if [[ -z $K3D_BASE_REVISION ]]; then
        K3D_BASE_REVISION=$(helm history marketplace -n marketplace --max 1 -o json | jq -er '.[0].revision') ||
            fail "could not read the helm history of marketplace"
    fi
    helm upgrade marketplace "$(dirname "${BASH_SOURCE[0]}")/../deploy/helm/marketplace" -n marketplace \
        --reset-then-reuse-values --wait --timeout 15m "$@"
}

# k3d_restore: rolls back to the revision k3d_upgrade started from, then starts the services still stopped
k3d_restore() {
    local svc
    if [[ -n $K3D_BASE_REVISION ]]; then
        helm rollback marketplace "$K3D_BASE_REVISION" -n marketplace --wait
        K3D_BASE_REVISION=""
    fi
    for svc in "${!STOPPED_REPLICAS[@]}"; do
        stack_start "$svc"
    done
}

# Wallet provider (outside the marketplace): reached directly with an API key, not through the gateway.
WALLET_URL="${WALLET_URL:-http://localhost:8085}"
WALLET_API_KEY="${WALLET_API_KEY:-wallet-dev-key}"

# sub_of TOKEN: the "sub" claim of a JWT (payload is base64url, so fix the alphabet and the padding)
sub_of() {
    local payload
    payload=$(cut -d. -f2 <<<"$1" | tr '_-' '/+')
    while ((${#payload} % 4 != 0)); do
        payload+="="
    done
    base64 -d <<<"$payload" 2>/dev/null | jq -r .sub
}

# wallet_balance SUB: prints the buyer's balance
wallet_balance() {
    curl -fsS --max-time 10 -H "X-Api-Key: $WALLET_API_KEY" "$WALLET_URL/wallets/$1" | jq -er .balance ||
        fail "could not read the wallet of $1"
}

# top_up SUB AMOUNT: prints the new balance
top_up() {
    local status
    status=$(curl -sS --max-time 10 -o "$BODY" -w '%{http_code}' -X POST \
        -H "X-Api-Key: $WALLET_API_KEY" -H 'Content-Type: application/json' \
        -d "{\"amount\":$2}" "$WALLET_URL/wallets/$1/top-ups") || fail "top-up of $1: no response"
    [[ $status == 200 ]] || fail "top-up of $1 by $2: expected 200, got $status: $(cat "$BODY")"
    jq -r .balance "$BODY"
}

# admin_token: a Keycloak admin token (they live 60 s). Needs KEYCLOAK_URL and KEYCLOAK_ADMIN_PASSWORD.
admin_token() {
    curl -fsS --max-time 10 "$KEYCLOAK_URL/realms/master/protocol/openid-connect/token" \
        -d grant_type=password -d client_id=admin-cli -d username=admin --data-urlencode "password=$KEYCLOAK_ADMIN_PASSWORD" |
        jq -er .access_token
}

# _ensure_buyer N: worker of ensure_buyers (runs in its own bash through xargs). Creates the user when missing and
# tops the wallet up to MIN_BALANCE. Needs ADMIN_TOKEN, BUYER_ROLE, REALM_URL, PREFIX, BUYER_FORMAT, MIN_BALANCE.
_ensure_buyer() {
    local name id balance
    name="$PREFIX$(printf "$BUYER_FORMAT" "$1")"
    id=$(curl -fsS --max-time 20 -H "Authorization: Bearer $ADMIN_TOKEN" \
        "$REALM_URL/users?username=$name&exact=true" | jq -r '.[0].id // empty') || { echo "lookup of $name failed" >&2; return 1; }
    if [[ -z $id ]]; then
        curl -fsS --max-time 30 -o /dev/null -H "Authorization: Bearer $ADMIN_TOKEN" -H 'Content-Type: application/json' \
            -X POST "$REALM_URL/users" -d "{\"username\":\"$name\",\"enabled\":true,\"email\":\"$name@example.test\",\"emailVerified\":true,\"firstName\":\"$name\",\"lastName\":\"Buyer\",\"credentials\":[{\"type\":\"password\",\"value\":\"$name\",\"temporary\":false}]}" ||
            { echo "creating $name failed" >&2; return 1; }
        id=$(curl -fsS --max-time 20 -H "Authorization: Bearer $ADMIN_TOKEN" \
            "$REALM_URL/users?username=$name&exact=true" | jq -er '.[0].id') || { echo "no id for $name" >&2; return 1; }
        curl -fsS --max-time 20 -o /dev/null -H "Authorization: Bearer $ADMIN_TOKEN" -H 'Content-Type: application/json' \
            -X POST "$REALM_URL/users/$id/role-mappings/realm" -d "$BUYER_ROLE" ||
            { echo "role of $name failed" >&2; return 1; }
    fi
    balance=$(curl -fsS --max-time 10 -H "X-Api-Key: $WALLET_API_KEY" "$WALLET_URL/wallets/$id" | jq -er .balance) ||
        { echo "balance of $name failed" >&2; return 1; }
    if [[ $(jq -n "$balance < $MIN_BALANCE") == true ]]; then
        curl -fsS --max-time 10 -o /dev/null -X POST -H "X-Api-Key: $WALLET_API_KEY" -H 'Content-Type: application/json' \
            -d "{\"amount\":$(jq -n "$MIN_BALANCE - $balance")}" "$WALLET_URL/wallets/$id/top-ups" ||
            { echo "top-up of $name failed" >&2; return 1; }
    fi
}
export -f _ensure_buyer

# ensure_buyers PREFIX FIRST LAST MIN_BALANCE: users PREFIX<n> for n in FIRST..LAST (n formatted with BUYER_FORMAT,
# default %05d; password = user name, realm role buyer) are created through the Keycloak Admin API when missing,
# and their wallets topped up to at least MIN_BALANCE. 16 in parallel, a new admin token for every 100 buyers.
# Needs KEYCLOAK_URL, KEYCLOAK_ADMIN_PASSWORD, WALLET_URL and WALLET_API_KEY.
ensure_buyers() {
    local prefix=$1 first=$2 last=$3 min_balance=$4 from to
    local realm_url="$KEYCLOAK_URL/admin/realms/marketplace"
    for ((from = first; from <= last; from += 100)); do
        to=$((from + 99))
        ((to <= last)) || to=$last
        ADMIN_TOKEN=$(admin_token) || fail "no admin token from Keycloak"
        BUYER_ROLE="[$(curl -fsS --max-time 10 -H "Authorization: Bearer $ADMIN_TOKEN" "$realm_url/roles/buyer" | jq -c '{id, name}')]" ||
            fail "could not read the buyer role"
        export ADMIN_TOKEN BUYER_ROLE
        seq "$from" "$to" | REALM_URL=$realm_url PREFIX=$prefix BUYER_FORMAT="${BUYER_FORMAT:-%05d}" MIN_BALANCE=$min_balance \
            WALLET_URL=$WALLET_URL WALLET_API_KEY=$WALLET_API_KEY \
            xargs -P 16 -I{} bash -c '_ensure_buyer {}' || fail "could not prepare buyers $from-$to"
    done
}

# amount_eq A B: succeeds when the two decimal amounts are equal
amount_eq() {
    [[ $(jq -n "$1 == $2") == true ]]
}

# debits_of SUB: how many debits the wallet provider has stored for the buyer
debits_of() {
    sql wallet "SELECT count(*) FROM debits WHERE buyer_id = '$1'"
}

# Mailpit (fake mail server): every email the demo sends
MAILPIT_URL="${MAILPIT_URL:-http://localhost:8025}"

# mail_subjects ORDER_ID: one "<to> | <subject>" line per email that mentions the order id
mail_subjects() {
    curl -fsS --max-time 10 --get --data-urlencode "query=$1" "$MAILPIT_URL/api/v1/search" |
        jq -r '.messages[] | "\(.To[0].Address) | \(.Subject)"'
}

# wait_mail ORDER_ID TO SUBJECT [SECONDS=30]: until Mailpit holds that email about the order
wait_mail() {
    local order_id=$1 to=$2 subject=$3 timeout=${4:-30}
    local deadline=$((SECONDS + timeout))
    while ((SECONDS < deadline)); do
        if mail_subjects "$order_id" 2>/dev/null | grep -xF -- "$to | $subject" >/dev/null; then
            return 0
        fi
        sleep 1
    done
    fail "no email '$subject' to $to about order $order_id within ${timeout}s, found: $(mail_subjects "$order_id" 2>/dev/null | paste -sd';' -)"
}

# Chaos mode: the gateway reaches inventory, and payment reaches the wallet, through Toxiproxy.
# Extra variables in the caller's environment (timeouts, switches) are passed on to Compose.
# On k3d it turns on chart value chaos.enabled; extra arguments are more helm --set options.
TOXIPROXY_URL="${TOXIPROXY_URL:-http://localhost:${TOXIPROXY_API_PORT:-8474}}"
chaos_up() {
    if on_k3d; then
        k3d_upgrade --set chaos.enabled=true "$@"
        return
    fi
    GATEWAY_INVENTORY_URL=http://toxiproxy:18082 PAYMENT_WALLET_URL=http://toxiproxy:18085 docker compose --profile chaos up -d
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

# toxic_proxy_enabled PROXY true|false: cuts or restores the connection through the proxy
toxic_proxy_enabled() {
    curl -fsS --max-time 5 -o /dev/null -X POST "$TOXIPROXY_URL/proxies/$1" \
        -H 'Content-Type: application/json' -d "{\"enabled\": $2}" ||
        fail "could not set proxy $1 enabled=$2"
}

# Observability (--profile observability): Grafana, Tempo and Prometheus, all in the lgtm container.
GRAFANA_URL="${GRAFANA_URL:-http://localhost:3000}"
TEMPO_URL="${TEMPO_URL:-http://localhost:3200}"
PROMETHEUS_URL="${PROMETHEUS_URL:-http://localhost:9090}"

# observability_up [SERVICE...]: the stack with telemetry on, then waits until Grafana and Tempo answer.
# Other variables in the caller's environment are passed on to Compose, as with chaos_up.
# On k3d telemetry is already on and Compose is not involved: it only waits.
# It does not wait for the apps, which Compose may have just recreated: call wait_healthy before using them.
observability_up() {
    if ! on_k3d; then
        TELEMETRY_ENABLED=true docker compose --profile observability up -d "$@" ||
            fail "docker compose --profile observability up failed"
    fi
    local deadline=$((SECONDS + 180))
    echo "Waiting for Grafana and Tempo"
    until curl -fsS --max-time 5 "$GRAFANA_URL/api/health" >/dev/null 2>&1 &&
        curl -fsS --max-time 5 "$TEMPO_URL/ready" >/dev/null 2>&1; do
        ((SECONDS < deadline)) || fail "Grafana ($GRAFANA_URL) or Tempo ($TEMPO_URL) not ready after 180s"
        sleep 2
    done
}

# trace_id_of ORDER_ID: prints the 32-character id of the trace the order was placed in
trace_id_of() {
    local context trace_id
    [[ $1 =~ ^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$ ]] || fail "not a UUID: '$1'"
    context=$(sql orders "SELECT trace_context FROM orders WHERE id = '$1'") || fail "could not read order $1"
    trace_id=$(jq -r '.traceparent // empty' <<<"${context:-null}" 2>/dev/null | cut -d- -f2)
    [[ $trace_id =~ ^[0-9a-f]{32}$ ]] || fail "order $1 has no trace context (stored: '${context}')"
    echo "$trace_id"
}
