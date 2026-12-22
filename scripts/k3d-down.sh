#!/usr/bin/env bash
# Deletes the k3d cluster, with everything in it. Works when the cluster does not exist.
set -euo pipefail

export PATH="$HOME/.local/bin:$PATH"
K3D_CLUSTER=${K3D_CLUSTER:-marketplace}

if k3d cluster list --no-headers 2>/dev/null | awk '{print $1}' | grep -qx "$K3D_CLUSTER"; then
    k3d cluster delete "$K3D_CLUSTER"
else
    echo "cluster $K3D_CLUSTER does not exist"
fi
