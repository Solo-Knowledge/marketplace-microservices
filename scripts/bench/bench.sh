#!/usr/bin/env bash
# One measured benchmark run on k3d (plan 8b-1, Task 6): resets and seeds the system, runs a k6 scenario while
# sampling the machine, judges each S1 step as it ends, checks correctness, collects the numbers and renders the
# report.
# Usage: STACK=k3d [BENCH_OUT=dir] [BENCH_LOAD_MAX=3] [BENCH_CPU_REQUEST=100m] [PROMETHEUS_URL=...]
#        scripts/bench/bench.sh s1|s2 layer1|layer2 [--profile NAME] [--runs N]
# NAME is any profile of scripts/bench/profiles.json for the scenario. Defaults: profile full, 1 run,
# BENCH_OUT=docs/benchmarks. Profile full needs a clean working tree.
# Writes BENCH_OUT/raw/<date>-<s>-<layer>-run<k>.json per run and a report that merges every run of that date,
# scenario, layer and profile: BENCH_OUT/<date>-<s>-<layer>.md for profile full, <date>-<s>-<layer>-<profile>.md
# for any other. Interrupted runs and k6 errors are listed there but left out of the median. Tokens and files stay in
# ${XDG_CACHE_HOME:-~/.cache}/marketplace-bench/<run_id>/, never in the repo.
# Prints "BENCH OK: <report>", or "BENCH FAILED: <reason>" (exit 1; a failed correctness check still renders the
# report). Exit 2 on a usage error, a STACK other than k3d or, for profile full, a dirty working tree.
# Interrupted (INT/TERM): stops k6 the way the step watcher does, keeps what was measured, still checks, collects
# and reports the run (its last step shows as unfinished), then prints "BENCH INTERRUPTED: <report>" and exits 130.
# Interrupted before any k6 run of this call (idle wait, prepare.sh): "BENCH INTERRUPTED: no run measured", 130.
set -euo pipefail

# Checked before any command runs: the benchmark only makes sense on the k3d cluster.
STACK="${STACK:-k3d}"
if [[ $STACK != k3d ]]; then
    echo "BENCH FAILED: bench.sh runs on k3d only (STACK=k3d), got STACK=$STACK" >&2
    exit 2
fi

usage() {
    echo "BENCH FAILED: usage: bench.sh s1|s2 layer1|layer2 [--profile NAME] [--runs N]${1:+ ($1)}" >&2
    exit 2
}

scenario=${1:-}
layer=${2:-}
[[ $scenario == s1 || $scenario == s2 ]] || usage
[[ $layer == layer1 || $layer == layer2 ]] || usage
shift 2
profile=full
runs=1
while (($# > 0)); do
    case $1 in
        --profile) profile=${2:-}; shift 2 || usage ;;
        --runs) runs=${2:-}; shift 2 || usage ;;
        *) usage ;;
    esac
done
[[ $profile =~ ^[A-Za-z0-9_-]+$ ]] || usage "bad profile name '$profile'"
[[ $runs =~ ^[1-9][0-9]*$ ]] || usage

# BENCH_OUT is relative to where the caller stands, so resolve it before moving to the repo root.
out_dir=$(realpath -m "${BENCH_OUT:-$(dirname "$0")/../../docs/benchmarks}")
cd "$(dirname "$0")/../.."
BASE_URL="${BASE_URL:-http://localhost:8080}"
KEYCLOAK_URL="${KEYCLOAK_URL:-http://localhost:8180}"
FAIL_PREFIX="BENCH FAILED"
source scripts/lib.sh

if [[ $profile == full && -n $(git status --porcelain --untracked-files=no) ]]; then
    echo "BENCH FAILED: cây làm việc chưa sạch (profile full ghi commit vào report); commit hoặc stash trước" >&2
    exit 2
fi

K6_IMAGE=grafana/k6:2.4.0
LOAD_MAX="${BENCH_LOAD_MAX:-3}"
CACHE_ROOT="${XDG_CACHE_HOME:-$HOME/.cache}/marketplace-bench"
PROFILES=scripts/bench/profiles.json
BENCHCTL=(python3 scripts/bench/benchctl.py)
params=$(jq -ec --arg s "$scenario" --arg p "$profile" '.[$s][$p]' "$PROFILES") ||
    usage "no profile $scenario.$profile in $PROFILES"
if [[ $scenario == s1 ]]; then
    buyers=$(jq -r '[.warmupVus, .startVus + (.steps - 1) * .stepVus] | max' <<<"$params")
    k6_script=s1-mixed-journey.js
else
    buyers=$(jq -r '.waves | max' <<<"$params")
    k6_script=s2-flash-sale.js
fi
day=$(date +%F)
mkdir -p "$out_dir/raw"
if [[ $profile == full ]]; then
    report="$out_dir/$day-$scenario-$layer.md"
else
    report="$out_dir/$day-$scenario-$layer-$profile.md"
fi

# State shared with the traps.
container=""
work=""
sampler_pid=""
judge_pid=""
stop_reason=""
k6_signalled=0
interrupted=0

k6_running() {
    [[ -n $container && $(docker inspect -f '{{.State.Running}}' "$container" 2>/dev/null) == true ]]
}

# stop_k6 REASON: asks k6 to stop the way Ctrl-C does, so it still writes its summary. The first reason wins.
# Only one SIGINT: a second one makes k6 abort at once, without its summary.
stop_k6() {
    [[ -z $stop_reason ]] && stop_reason=$1
    if ((k6_signalled == 0)) && k6_running; then
        k6_signalled=1
        echo "Stopping k6 ($1)"
        docker kill --signal=SIGINT "$container" >/dev/null 2>&1 || true
    fi
}

on_signal() {
    interrupted=1
    echo "Interrupted: stopping k6, keeping what was measured" >&2
    stop_k6 interrupted
    # set -e applies inside traps too: a judge that already ended must not make the kill end the script.
    if [[ -n $judge_pid ]]; then
        kill "$judge_pid" 2>/dev/null || true
        judge_pid=""
    fi
    return 0
}

stop_sampler() {
    if [[ -n $sampler_pid ]]; then
        kill "$sampler_pid" 2>/dev/null || true
        wait "$sampler_pid" 2>/dev/null || true
        sampler_pid=""
    fi
}

# On any exit: no k6 container and no sampler left behind. Outputs and BENCH_OUT are kept.
on_exit() {
    local status=$?
    trap - INT TERM
    if [[ -n $judge_pid ]]; then
        kill "$judge_pid" 2>/dev/null || true
    fi
    stop_sampler
    if [[ -n $container ]] && docker inspect "$container" >/dev/null 2>&1; then
        stop_k6 interrupted
        timeout 60 docker wait "$container" >/dev/null 2>&1 || true
        [[ -n $work ]] && { docker logs "$container" >>"$work/k6.log" 2>&1 || true; }
        docker rm -f "$container" >/dev/null 2>&1 || true
    fi
    rm -f "$BODY"
    exit "$status"
}
trap on_signal INT TERM
trap on_exit EXIT

# pg DATABASE QUERY: as the postgres superuser, whose reserved connection slots stay free even when the apps
# have used up max_connections (seen at layer 2 with three Inventory replicas).
pg() {
    kubectl -n marketplace exec -i postgres-0 -- psql -U postgres -d "$1" -tA -F' ' -c "$2"
}

# mib VALUE: "12.5MiB", "1.2GiB", "300Mi", "512kB"... in MiB; empty when unknown
mib() {
    awk -v v="$1" 'BEGIN {
        if (match(v, /^[0-9.]+/) == 0) exit
        n = substr(v, 1, RLENGTH); u = substr(v, RLENGTH + 1)
        f = 1 / 1048576
        if (u ~ /^[kK]/) f = 1 / 1024; else if (u ~ /^M/) f = 1; else if (u ~ /^G/) f = 1024; else if (u ~ /^T/) f = 1048576
        printf "%.1f", n * f }'
}

# sampler FILE: one line every 5 s with the load, the k6 container's CPU (cores) and RAM, and the RAM of the
# monitoring namespace
sampler() {
    local file=$1 next stats cpu mem mon
    set +e # a sample that fails is left out; the sampler goes on
    next=$(date +%s)
    while :; do
        stats=$(docker stats --no-stream --format '{{.CPUPerc}} {{.MemUsage}}' "$container" 2>/dev/null) || stats=""
        cpu=$(awk '{ v = $1; sub(/%/, "", v); if (v != "") printf "%.3f", v / 100 }' <<<"$stats")
        mem=$(mib "$(awk '{ print $2 }' <<<"$stats")")
        mon=$(kubectl top pods -n monitoring --no-headers 2>/dev/null |
            while read -r _ _ m; do mib "$m"; echo; done | awk 'NF { s += $1; n++ } END { if (n) printf "%.1f", s }') || mon=""
        jq -nc --argjson t "$(date +%s.%N)" --argjson load1 "$(cut -d' ' -f1 /proc/loadavg)" \
            --arg cpu "$cpu" --arg mem "$mem" --arg mon "$mon" \
            '{t: $t, load1: $load1, k6CpuCores: ($cpu | tonumber? // null), k6MemMiB: ($mem | tonumber? // null),
              monitoringMiB: ($mon | tonumber? // null)}' >>"$file"
        next=$((next + 5))
        sleep "$((next > $(date +%s) ? next - $(date +%s) : 0))"
    done
}

# k6_start: epoch seconds at which k6's test clock started, from the first "running (<elapsed>)" progress line
# minus its elapsed time, both stamped by Docker. The container start would be early by the image start and the
# script's init, which would shift every step window.
k6_start() {
    local logs line stamp elapsed
    logs=$(docker logs -t "$container" 2>&1) || return 1
    line=$(grep -m1 -E ' running \(([0-9]+h)?([0-9]+m)?[0-9.]+s\)' <<<"$logs") || return 1
    stamp=$(date -d "${line%% *}" +%s.%N) || return 1
    elapsed=$(sed -E 's/.* running \((([0-9]+)h)?(([0-9]+)m)?([0-9.]+)s\).*/\2 \4 \5/' <<<"$line" |
        awk '{ if (NF == 1) print $1; else if (NF == 2) print $1 * 60 + $2; else print $1 * 3600 + $2 * 60 + $3 }')
    awk -v s="$stamp" -v e="$elapsed" 'BEGIN { printf "%.3f", s - e }'
}

# next_run: 1 + the highest run<k> of today's raw files for this scenario and layer
next_run() {
    local max=0 file k
    for file in "$out_dir/raw/$day-$scenario-$layer"-run*.json; do
        [[ -e $file ]] || continue
        k=${file##*-run}
        k=${k%.json}
        [[ $k =~ ^[0-9]+$ ]] && ((k > max)) && max=$k
    done
    echo $((max + 1))
}

# wait_idle: until the 1-minute load average is below BENCH_LOAD_MAX, at most 300 s
wait_idle() {
    local deadline=$((SECONDS + 300)) load
    while :; do
        load=$(cut -d' ' -f1 /proc/loadavg)
        awk -v l="$load" -v m="$LOAD_MAX" 'BEGIN { exit !(l < m) }' && return 0
        if ((SECONDS >= deadline)); then
            echo "Load is still $load after 300 s (max $LOAD_MAX); going on, the load at the start is recorded"
            return 0
        fi
        echo "Waiting for the machine to be idle: load $load, max $LOAD_MAX"
        sleep 10 || true
        ((interrupted == 0)) || return 0
    done
}

# check NAME OK DETAIL: appends one correctness check
check() {
    jq -c --arg name "$1" --argjson ok "$2" --arg detail "$3" '. + [{name: $name, ok: $ok, detail: $detail}]' \
        "$work/correctness.json" >"$work/correctness.tmp" && mv "$work/correctness.tmp" "$work/correctness.json"
}

# correctness: invariants that hold at any moment, once no order is PAYING (a stopped run leaves RESERVED
# orders, which they allow for)
correctness() {
    local wait_s=60 last_end deadline paying ended stock row bad total rows ok attempted dcount dsum pcount psum
    # S2: a completed run checks every sale (k6 stops retrying just before the last one ends). A stopped run checks
    # only sales that had ended when k6 stopped: in a sale still open, winners between claim and payment never pay.
    local checked=true
    [[ $stop_reason == completed ]] || checked="ends_at <= to_timestamp(${k6_ended%.*})"
    if [[ $scenario == s2 ]]; then
        last_end=$(pg inventory "SELECT coalesce(max(extract(epoch FROM ends_at))::bigint, 0) FROM flash_sales
            WHERE $checked") || last_end=0
        ((last_end + 15 - $(date +%s) > wait_s)) && wait_s=$((last_end + 15 - $(date +%s)))
    fi
    deadline=$((SECONDS + wait_s))
    echo "Waiting up to $wait_s s until no order is PAYING"
    while :; do
        paying=$(pg orders "SELECT count(*) FROM orders WHERE status = 'PAYING'") || paying=unknown
        ended=0
        if [[ $scenario == s2 ]]; then
            ended=$(pg inventory "SELECT count(*) FROM flash_sales WHERE status <> 'ENDED' AND $checked") || ended=unknown
        fi
        [[ $paying == 0 && $ended == 0 ]] && break
        if ((SECONDS >= deadline)); then
            echo "After $wait_s s: $paying orders PAYING, $ended sales not ended; checking anyway"
            break
        fi
        sleep 2 || true
    done
    echo '[]' >"$work/correctness.json"

    stock=$(jq -r .stockPerProduct "$work/state.json")
    # Units of a product are available, reserved, sold (committed reservations) or held by a sale still running.
    row=$(pg inventory "SELECT count(*), count(*) FILTER (WHERE s.available < 0
            OR s.available + s.reserved + coalesce(c.q, 0) + coalesce(f.r, 0) <> $stock)
        FROM stock_items s
        LEFT JOIN (SELECT product_id, sum(quantity) q FROM reservations WHERE status = 'COMMITTED'
                   GROUP BY product_id) c USING (product_id)
        LEFT JOIN (SELECT product_id, sum(remaining) r FROM flash_sales WHERE status <> 'ENDED'
                   GROUP BY product_id) f USING (product_id)") || row="? ?"
    read -r total bad <<<"$row"
    check stock_conserved "$([[ $total == "$(jq length "$work/products.json")" && $bad == 0 ]] && echo true || echo false)" \
        "$total sản phẩm, $bad sản phẩm có available + reserved + committed khác $stock hoặc available < 0"

    row=$(pg orders "SELECT count(*), count(*) FILTER (WHERE n <> 1) FROM (SELECT c.checkout_id, count(o.id) n
        FROM checkouts c LEFT JOIN orders o USING (checkout_id) GROUP BY c.checkout_id) x") || row="? ?"
    read -r rows bad <<<"$row"
    check one_order_per_checkout "$([[ $bad == 0 ]] && echo true || echo false)" \
        "$rows dòng checkouts, $bad dòng không có đúng một đơn"

    if [[ -s $work/summary.json ]]; then
        ok=$(jq -r '.metrics.checkouts_ok.count // 0' "$work/summary.json" 2>/dev/null) || ok=0
        attempted=$(jq -r '.metrics.checkouts_attempted.count // 0' "$work/summary.json" 2>/dev/null) || attempted=0
        check checkouts_match_k6 "$([[ $rows =~ ^[0-9]+$ ]] && ((ok <= rows && rows <= attempted)) && echo true || echo false)" \
            "$rows dòng checkouts; k6: checkouts_ok $ok, checkouts_attempted $attempted"
    else
        # Without k6's counters there is nothing to compare with; the invariants above still hold or not.
        check checkouts_match_k6 true "không kiểm tra được: k6 không ghi summary.json ($rows dòng checkouts)"
    fi

    read -r dcount dsum <<<"$(pg wallet "SELECT count(*), coalesce(sum(amount), 0) FROM debits WHERE status = 'SUCCEEDED'" || echo "? ?")"
    # Nobody confirms or ships during a run, but a paid order that moved on is still paid.
    read -r pcount psum <<<"$(pg orders "SELECT count(*), coalesce(sum(total), 0) FROM orders
        WHERE status IN ('PAID', 'SELLER_CONFIRMED', 'SHIPPING', 'DELIVERED')" || echo "? ?")"
    check debits_match_paid "$([[ $dcount == "$pcount" && $dcount =~ ^[0-9]+$ ]] && amount_eq "$dsum" "$psum" && echo true || echo false)" \
        "$dcount debit SUCCEEDED, tổng $dsum; $pcount đơn đã trả tiền, tổng $psum"

    if [[ $scenario == s2 ]]; then
        local sale quota paid dups remaining wave state status in_scope
        if [[ ! -s $work/sales.json ]]; then
            if [[ $stop_reason == completed ]]; then
                check sales_recorded false "k6 không ghi sales.json"
            else
                check sales_recorded true "không kiểm tra được: k6 dừng ($stop_reason) trước khi ghi sales.json"
            fi
            return
        fi
        while read -r wave sale quota; do
            state=$(pg inventory "SELECT status || ' ' || ($checked) FROM flash_sales WHERE id = '$sale'") || state=""
            read -r status in_scope <<<"$state"
            if [[ -z $status || -z $in_scope ]]; then
                check "sale_${wave}_ended" false "đợt $wave, sale $sale: không đọc được trạng thái của sale"
                continue
            fi
            if [[ $in_scope == false ]]; then
                # Stopped run only: the sale had not ended when k6 stopped.
                check "sale_${wave}_skipped" true \
                    "đợt $wave, sale $sale: chưa kết thúc trước khi k6 dừng ($stop_reason, $status), không kiểm tra"
                continue
            fi
            if [[ $status != ENDED ]]; then
                check "sale_${wave}_ended" false "đợt $wave, sale $sale: vẫn $status sau khi chờ, lẽ ra đã ENDED"
                continue
            fi
            paid=$(pg orders "SELECT count(*) FROM orders WHERE flash_sale_id = '$sale'
                AND status IN ('PAID', 'SELLER_CONFIRMED', 'SHIPPING', 'DELIVERED')") || paid="?"
            dups=$(pg orders "SELECT count(*) - count(DISTINCT buyer_id) FROM orders WHERE flash_sale_id = '$sale'") || dups="?"
            remaining=$(pg inventory "SELECT remaining FROM flash_sales WHERE id = '$sale'") || remaining="?"
            check "sale_${wave}_paid_equals_quota" "$([[ $paid == "$quota" ]] && echo true || echo false)" \
                "đợt $wave, sale $sale: $paid đơn đã trả tiền, quota $quota"
            check "sale_${wave}_one_order_per_buyer" "$([[ $dups == 0 ]] && echo true || echo false)" \
                "đợt $wave: $dups người mua có hơn một đơn"
            check "sale_${wave}_remaining_zero" "$([[ $remaining == 0 ]] && echo true || echo false)" \
                "đợt $wave: remaining $remaining"
        done < <(jq -r '.[] | "\(.wave) \(.saleId) \(.quota)"' "$work/sales.json")
    fi
}

# write_meta: everything collect needs to describe the run, without any token
write_meta() {
    local sales='[]'
    [[ -s $work/sales.json ]] && sales=$(cat "$work/sales.json")
    jq -n --arg run_id "$run_id" --arg scenario "$scenario" --arg layer "$layer" --arg profile "$profile" \
        --argjson start "$k6_started" --argjson end "$k6_ended" --arg commit "$commit" --arg date "$day" \
        --arg imageTag "$image_tag" --argjson nproc "$(nproc)" \
        --argjson memTotalMiB "$(free -m | awk '/^Mem:/ { print $2 }')" --arg free "$free_before" \
        --arg before "$load_before" --arg after "$load_after" \
        --arg k3d "$v_k3d" --arg k3s "$v_k3s" --arg k6 "$v_k6" \
        --argjson helmValues "$helm_values" --argjson deployments "$deployments" --argjson hpa "$hpa" \
        --slurpfile state "$work/state.json" --arg stopReason "$stop_reason" --argjson k6Exit "$k6_exit" \
        --argjson sales "$sales" --argjson params "$params" \
        '{run_id: $run_id, scenario: $scenario, layer: $layer, profile: $profile, profileParams: $params,
          start: $start, end: $end, commit: $commit, date: $date, imageTag: $imageTag, nproc: $nproc,
          memTotalMiB: $memTotalMiB, freeText: $free, load: {before: $before, after: $after},
          versions: {k3d: $k3d, k3s: $k3s, k6: $k6}, helmValues: $helmValues, deployments: $deployments,
          hpa: $hpa, state: $state[0], stopReason: $stopReason, k6ExitCode: $k6Exit}
         + (if $scenario == "s2" then {sales: $sales} else {} end)' >"$work/meta.json"
}

# Versions do not change between runs.
v_k3d=$(k3d version 2>/dev/null | awk '/^k3d version/ { print $3 }')
v_k6=$(docker run --rm "$K6_IMAGE" version 2>/dev/null | awk '{ sub(/^v/, "", $2); print $2; exit }')
commit=$(git rev-parse --short HEAD)
[[ -z $(git status --porcelain --untracked-files=no) ]] || commit="$commit-dirty"

failed_checks=()
measured=0
for ((r = 1; r <= runs; r++)); do
    # 1. Run id: never reused, since Prometheus keeps the series of an old run under its run_id.
    k=$(next_run)
    run_id="$(date +%Y%m%d-%H%M%S)-$scenario-$layer-run$k"
    raw="$out_dir/raw/$day-$scenario-$layer-run$k.json"
    work="$CACHE_ROOT/$run_id"
    mkdir -p "$work"
    chmod 700 "$work"
    echo "=== Run $r/$runs: $run_id (work files in $work)"

    # 2. Idle machine
    wait_idle
    ((interrupted == 0)) || break

    # 3. Reset and seed
    if ! STACK=k3d scripts/bench/prepare.sh "$layer" "$buyers" "$work"; then
        ((interrupted == 0)) || break
        fail "prepare.sh failed"
    fi
    ((interrupted == 0)) || break
    helm_values=$(helm get values marketplace -n marketplace -o json)
    image_tag=$(jq -r '.imageTag // empty' <<<"$helm_values")
    [[ -n $image_tag ]] || image_tag=$(jq -r '.imageTag // "—"' "$work/state.json")
    deployments=$(kubectl get deploy,statefulset -n marketplace -o json | jq -c '[.items[] |
        .spec.template.spec.containers[0] as $c |
        {name: $c.name, kind, replicas: .spec.replicas,
         requests: ($c.resources.requests // {}), limits: ($c.resources.limits // {})}] | sort_by(.name)')
    hpa=$(kubectl get hpa -n marketplace -o json | jq -c '[.items[] | {name: .metadata.name,
        minReplicas: .spec.minReplicas, maxReplicas: .spec.maxReplicas,
        cpuUtilization: ([.spec.metrics[]? | select(.resource.name == "cpu") | .resource.target.averageUtilization][0]),
        currentReplicas: .status.currentReplicas}]')
    v_k3s=$(kubectl version -o json 2>/dev/null | jq -r '.serverVersion.gitVersion // ""')
    free_before=$(free -m | awk '/^Mem:/ { printf "total %s, used %s, free %s, available %s", $2, $3, $4, $7 }')

    # 4. and 5. k6 in a named container, sampled every 5 s
    container="bench-k6-$run_id"
    stop_reason=""
    k6_signalled=0
    : >"$work/samples.jsonl"
    load_before=$(cut -d' ' -f1-3 /proc/loadavg)
    echo "Load before k6: $load_before"
    docker run -d --name "$container" --network host --user "$(id -u):$(id -g)" \
        -v "$PWD/scripts/k6:/scripts:ro" -v "$PWD/scripts/bench:/bench:ro" -v "$work:/work" \
        -e PROFILE="$profile" -e RUN_ID="$run_id" -e BASE_URL="$BASE_URL" \
        -e K6_OTEL_EXPORTER_PROTOCOL=http/protobuf -e K6_OTEL_HTTP_EXPORTER_INSECURE=true \
        -e K6_OTEL_HTTP_EXPORTER_ENDPOINT=localhost:4318 -e K6_OTEL_EXPORT_INTERVAL=5s \
        "$K6_IMAGE" run -o opentelemetry --tag "run_id=$run_id" \
        --system-tags status,method,name,scenario,expected_response \
        --summary-export=/work/summary.json "/scripts/$k6_script" \
        >/dev/null || fail "could not start the k6 container"
    sampler "$work/samples.jsonl" &
    sampler_pid=$!

    k6_started=""
    while [[ -z $k6_started ]]; do
        k6_started=$(k6_start) || k6_started=""
        [[ -n $k6_started ]] && break
        k6_running || k6_running || break
        sleep 1 || true
    done
    if [[ -z $k6_started ]]; then
        docker logs "$container" >"$work/k6.log" 2>&1 || true
        ((interrupted == 0)) || break # on_exit removes the container
        fail "k6 stopped before its test started: $(tail -n 5 "$work/k6.log" | tr '\n' ' ')"
    fi
    echo "k6 test clock started at $(date -d "@$k6_started" +%T)"

    # 6. S1: judge each step 15 s after its hold ends; stop on a failed step or a saturated load generator
    if [[ $scenario == s1 ]]; then
        steps=$(jq -r .steps <<<"$params")
        for ((n = 1; n <= steps && interrupted == 0; n++)); do
            "${BENCHCTL[@]}" judge --prom "$PROMETHEUS_URL" --run-id "$run_id" --scenario s1 --profile "$profile" \
                --start "$k6_started" --step "$n" >"$work/judge-$n.json" 2>"$work/judge-$n.err" &
            # on_signal kills the judge through judge_pid and clears it; this loop keeps its own copy.
            jpid=$!
            judge_pid=$jpid
            while kill -0 "$jpid" 2>/dev/null && k6_running && ((interrupted == 0)); do
                sleep 2 || true
            done
            if kill -0 "$jpid" 2>/dev/null; then
                # k6 ended (or we were interrupted) before this step could be judged
                kill "$jpid" 2>/dev/null || true
                wait "$jpid" 2>/dev/null || true
                judge_pid=""
                break
            fi
            judge_status=0
            wait "$jpid" 2>/dev/null || judge_status=$?
            judge_pid=""
            ((interrupted == 0)) || break
            echo "Step $n: $(jq -c '{vus, verdict, failed}' "$work/judge-$n.json" 2>/dev/null || cat "$work/judge-$n.err")"
            hold_end=$(jq -r --argjson s "$k6_started" --argjson n "$n" \
                '$s + .rampSeconds + .warmupSeconds + $n * (.rampSeconds + .holdSeconds)' <<<"$params")
            hold_start=$(jq -r --argjson e "$hold_end" '$e - .holdSeconds' <<<"$params")
            k6_cpu=$(jq -s --argjson a "$hold_start" --argjson b "$hold_end" \
                '[.[] | select(.t >= $a and .t <= $b and .k6CpuCores != null) | .k6CpuCores] |
                 if length > 0 then add / length else 0 end' "$work/samples.jsonl")
            if awk -v c="$k6_cpu" 'BEGIN { exit !(c > 2) }'; then
                echo "Step $n: k6 used $k6_cpu cores on average (over 2): the load generator may be the bottleneck"
                stop_k6 load-generator
                break
            fi
            case $judge_status in
                0) ;;
                3) stop_k6 slo; break ;;
                *) echo "judge of step $n failed (exit $judge_status), going on: $(cat "$work/judge-$n.err")" ;;
            esac
        done
    fi

    # Polled rather than a foreground `docker wait`, so a signal sent to this shell alone is handled at once.
    # Asked twice: a process-group signal can kill the first docker inspect while k6 is still running.
    while k6_running || k6_running; do
        sleep 2 || true
    done
    k6_exit=$(docker inspect -f '{{.State.ExitCode}}' "$container" 2>/dev/null) || k6_exit=-1
    k6_ended=$(date +%s.%N)
    stop_sampler
    docker logs "$container" >"$work/k6.log" 2>&1 || true
    docker rm -f "$container" >/dev/null 2>&1 || true
    container=""
    load_after=$(cut -d' ' -f1-3 /proc/loadavg)
    if [[ -z $stop_reason ]]; then
        if ((k6_exit == 0)); then
            stop_reason=completed
        else
            # Not a measured staircase: the report lists it but leaves it out of the median.
            stop_reason=k6-error
            echo "k6 exited with $k6_exit without being stopped; see $work/k6.log"
        fi
    fi
    echo "k6 ended (exit $k6_exit, stop reason $stop_reason)"
    [[ -f $work/summary.json ]] || echo "k6 wrote no summary.json; the raw numbers will lack the k6 side"

    # 7. Correctness, 8. raw numbers
    correctness
    write_meta
    # Prometheus gets k6's last export up to 15 s late (as judge waits): the last window needs it.
    lag=$(awk -v e="$k6_ended" -v n="$(date +%s.%N)" 'BEGIN { d = e + 15 - n; printf "%d", d > 0 ? d + 1 : 0 }')
    ((lag == 0)) || sleep "$lag" || true
    "${BENCHCTL[@]}" collect --prom "$PROMETHEUS_URL" --meta "$work/meta.json" --summary "$work/summary.json" \
        --samples "$work/samples.jsonl" --correctness "$work/correctness.json" --out "$raw" ||
        fail "benchctl collect failed for $run_id"
    echo "Raw numbers: $raw"
    measured=$((measured + 1))
    while read -r name; do
        failed_checks+=("$run_id: $name")
    done < <(jq -r '.[] | select(.ok != true) | .name' "$work/correctness.json")
    ((interrupted == 0)) || break
done

if ((measured == 0)); then
    echo "BENCH INTERRUPTED: no run measured"
    exit 130
fi

# 9. Report over every run of the day for this scenario, layer and profile
"${BENCHCTL[@]}" report "$out_dir/raw/$day-$scenario-$layer"-run*.json --profile "$profile" --out "$report" ||
    fail "benchctl report failed"
if ((${#failed_checks[@]} > 0)); then
    fail "correctness check failed (${failed_checks[*]}); report: $report"
fi
if ((interrupted)); then
    echo "BENCH INTERRUPTED: $report"
    exit 130
fi
echo "BENCH OK: $report"
