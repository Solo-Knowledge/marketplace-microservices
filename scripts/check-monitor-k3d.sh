#!/usr/bin/env bash
# Checks that the k3d monitor sees an incident within 30 s, through the metrics behind the "Hệ thống" dashboard:
#   1. deletes the catalog pod and waits until Prometheus lists the replacement pod ("Pod sẵn sàng / mong muốn");
#   2. starts a pod that exceeds its 16Mi limit and waits until "OOM kill gần đây" lists it.
# Needs the stack on k3d with the monitor running (scripts/k3d-up.sh). Leaves nothing behind.
# Usage: STACK=k3d scripts/check-monitor-k3d.sh
set -euo pipefail

FAIL_PREFIX="MONITOR FAILED"
source "$(dirname "$0")/lib.sh"
on_k3d || fail "needs STACK=k3d"
export PATH="$HOME/.local/bin:$PATH"
LIMIT=30
SYSTEM_JSON="$(dirname "$0")/../observability/dashboards-k8s/system.json"

# panel_expr TITLE: the first query of the dashboard panel, for all services
panel_expr() {
    jq -er --arg t "$1" '.panels[] | select(.title == $t) | .targets[0].expr' "$SYSTEM_JSON" |
        sed -e 's/\$__rate_interval/1m/g' -e 's/\$service/.*/g'
}

# query EXPR: the instant query result as JSON in $BODY
query() {
    curl -sS --max-time 10 -o "$BODY" --get --data-urlencode "query=$1" "$PROMETHEUS_URL/api/v1/query" ||
        fail "Prometheus ($PROMETHEUS_URL) did not answer"
    jq -e '.status == "success"' "$BODY" >/dev/null || fail "query rejected: $1: $(cat "$BODY")"
}

cleanup() {
    kubectl -n marketplace delete pod oom-probe --ignore-not-found --wait=false >/dev/null 2>&1 || true
    rm -f "$BODY"
}
trap cleanup EXIT

# 1. A deleted pod: the Deployment starts another one, which shows up as a new `pod` label of the ready metric
# (the metric behind the "Pod sẵn sàng" panel; the panel sums it per container, which can hide a quick swap).
ready='kube_pod_container_status_ready{namespace="marketplace", container="catalog"}'
query "$ready"
before=$(jq -r '[.data.result[].metric.pod] | sort | join(" ")' "$BODY")
[[ -n $before ]] || fail "no catalog pod in Prometheus: is the monitor running and telemetry on?"
start=$SECONDS
kubectl -n marketplace delete pod -l app.kubernetes.io/name=catalog --wait=false >/dev/null
while :; do
    query "$ready"
    if jq -e --arg old "$before" '[.data.result[].metric.pod] | any(. as $p | ($old | split(" ") | index($p)) | not)' \
        "$BODY" >/dev/null; then
        break
    fi
    ((SECONDS - start < LIMIT + 30)) || fail "Prometheus never listed a new catalog pod"
    sleep 2
done
restart_seconds=$((SECONDS - start))

# 2. A container killed for memory: the panel expression must list the probe pod.
oom=$(panel_expr "OOM kill gần đây")
kubectl -n marketplace delete pod oom-probe --ignore-not-found >/dev/null
kubectl -n marketplace apply -f - >/dev/null <<'YAML'
apiVersion: v1
kind: Pod
metadata:
  name: oom-probe
  namespace: marketplace
spec:
  enableServiceLinks: false
  containers:
    - name: oom-probe
      image: busybox:1.37
      command: ["tail", "/dev/zero"]
      resources:
        requests: {memory: 16Mi}
        limits: {memory: 16Mi}
YAML
start=$SECONDS
until query "$oom" && jq -e '.data.result | any(.metric.pod == "oom-probe")' "$BODY" >/dev/null; do
    ((SECONDS - start < LIMIT + 30)) || fail "Prometheus never reported an OOM kill of oom-probe"
    sleep 2
done
oom_seconds=$((SECONDS - start))

((restart_seconds <= LIMIT)) || fail "pod restart seen after ${restart_seconds}s, over ${LIMIT}s"
((oom_seconds <= LIMIT)) || fail "OOM kill seen after ${oom_seconds}s, over ${LIMIT}s"
kubectl -n marketplace rollout status deployment/catalog --timeout=120s >/dev/null
echo "MONITOR OK: pod restart seen in ${restart_seconds}s, OOM kill seen in ${oom_seconds}s"
