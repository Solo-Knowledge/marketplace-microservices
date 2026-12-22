#!/usr/bin/env bash
# Brings the whole system up on k3d: cluster, shared config, app images, then the Helm charts (monitor, marketplace).
# Safe to run again: an existing cluster is reused and `helm upgrade` rolls out what changed.
# Usage: scripts/k3d-up.sh [--skip-build]     (extra Helm arguments: HELM_EXTRA_ARGS)
set -euo pipefail

cd "$(dirname "$0")/.."
export PATH="$HOME/.local/bin:$PATH"

K3D_CLUSTER=${K3D_CLUSTER:-marketplace}
NAMESPACE=marketplace
# Pinned to the default of the k3d release in the README, so a new k3d does not change the cluster.
K3S_IMAGE=${K3S_IMAGE:-rancher/k3s:v1.35.5-k3s1}
# Host ports, as in compose.yaml (8474 only answers when chaos.enabled).
PORTS=(8080 8081 8082 8083 8084 8085 8086 8087 8088 8089 8090 8180 5432 6379 9094 8025 1025 8474 3000 3200 9090 4318)

skip_build=false
for arg in "$@"; do
    case $arg in
        --skip-build) skip_build=true ;;
        *) echo "unknown argument: $arg" >&2; exit 2 ;;
    esac
done

step() { echo "==> $*"; }

# 1. Tools
for tool in docker k3d kubectl helm; do
    command -v "$tool" >/dev/null || { echo "missing: $tool (see README \"Chạy trên Kubernetes\")" >&2; exit 1; }
done

cluster_exists() { k3d cluster list --no-headers 2>/dev/null | awk '{print $1}' | grep -qx "$K3D_CLUSTER"; }

# 2. Ports: checked before anything is created, so a running Compose stack leaves nothing half-built
if ! cluster_exists; then
    busy=0
    for port in "${PORTS[@]}"; do
        if ss -ltn | awk 'NR>1 {print $4}' | grep -Eq "[:.]${port}\$"; then
            echo "port $port is in use (is the Compose stack running? docker compose --profile observability --profile chaos stop)" >&2
            busy=1
        fi
    done
    [[ $busy -eq 0 ]] || exit 1
fi

# 3. Cluster (no Traefik: the apps are published through k3s's service load balancer)
if cluster_exists; then
    step "cluster $K3D_CLUSTER exists, reusing it"
    k3d kubeconfig merge "$K3D_CLUSTER" --kubeconfig-merge-default --kubeconfig-switch-context >/dev/null
else
    step "creating cluster $K3D_CLUSTER ($K3S_IMAGE)"
    port_args=()
    for port in "${PORTS[@]}"; do
        port_args+=(-p "$port:$port@loadbalancer")
    done
    k3d cluster create "$K3D_CLUSTER" --image "$K3S_IMAGE" --servers 1 --agents 0 \
        --k3s-arg '--disable=traefik@server:0' "${port_args[@]}" --wait
fi
CONTEXT="k3d-$K3D_CLUSTER"

# 4. Config shared with Compose: built from the original files, because Helm cannot read outside the chart
step "creating ConfigMaps"
kubectl --context "$CONTEXT" create namespace "$NAMESPACE" --dry-run=client -o yaml | kubectl --context "$CONTEXT" apply -f -
apply_configmap() {
    kubectl --context "$CONTEXT" -n "$NAMESPACE" create configmap "$@" --dry-run=client -o yaml |
        kubectl --context "$CONTEXT" apply -f -
}
apply_configmap postgres-init --from-file=postgres/init
apply_configmap redis-acl --from-file=redis/users.acl
apply_configmap keycloak-realm --from-file=keycloak
apply_configmap toxiproxy-config --from-file=toxiproxy

# 5. App images: tag is the commit, plus a hash of the uncommitted changes
tag=$(git rev-parse --short=12 HEAD)
if [[ -n $(git status --porcelain --untracked-files=no) ]]; then
    tag="$tag-dirty-$(git diff HEAD | sha256sum | cut -c1-8)"
fi
if $skip_build; then
    step "skipping image build"
else
    declare -A modules=(
        [gateway]=gateway [catalog]=catalog-service [cart]=cart-service [inventory]=inventory-service
        [payment]=payment-service [wallet-provider]=wallet-provider [order]=order-service
        [order-query]=order-query-service [shipping]=shipping-service
        [notification]=notification-service [web]=web
    )
    images=()
    for module in "${modules[@]}"; do
        step "building marketplace/$module:$tag"
        docker build -q --build-arg "MODULE=$module" -t "marketplace/$module:$tag" . >/dev/null
        images+=("marketplace/$module:$tag")
    done
    step "importing images into $K3D_CLUSTER"
    k3d image import -c "$K3D_CLUSTER" "${images[@]}"
fi

# 6. Monitor (namespace monitoring): installed first so that the apps find lgtm when they start
step "creating the dashboards ConfigMap"
kubectl --context "$CONTEXT" create namespace monitoring --dry-run=client -o yaml | kubectl --context "$CONTEXT" apply -f -
dashboard_args=(--from-file=observability/dashboards.yaml --from-file=observability/dashboards)
if compgen -G "observability/dashboards-k8s/*.json" >/dev/null; then
    dashboard_args+=(--from-file=observability/dashboards-k8s)
fi
dashboards_applied=$(kubectl --context "$CONTEXT" -n monitoring create configmap dashboards "${dashboard_args[@]}" \
    --dry-run=client -o yaml | kubectl --context "$CONTEXT" apply -f -)
step "helm upgrade --install monitor"
helm upgrade --install monitor deploy/helm/monitor --kube-context "$CONTEXT" --namespace monitoring --wait --timeout 10m
# Provisioned dashboards are read at startup, so lgtm restarts (and starts empty) only when they changed
if [[ $dashboards_applied == *configured ]]; then
    kubectl --context "$CONTEXT" -n monitoring rollout restart deployment/lgtm >/dev/null
    kubectl --context "$CONTEXT" -n monitoring rollout status deployment/lgtm --timeout=5m >/dev/null
fi

# 7. Chart
step "helm upgrade --install marketplace (image tag $tag)"
# shellcheck disable=SC2086
helm upgrade --install marketplace deploy/helm/marketplace --kube-context "$CONTEXT" \
    --namespace "$NAMESPACE" --set "imageTag=$tag" --wait --timeout 15m ${HELM_EXTRA_ARGS:-}
