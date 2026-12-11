#!/usr/bin/env bash
# Tops up a demo user's wallet at the wallet provider, for whoever runs the demo through the web UI.
# Usage: scripts/top-up.sh USER AMOUNT [keycloak_url] [wallet_url]    e.g. scripts/top-up.sh buyer1 12000
set -euo pipefail

USER_NAME="${1:?usage: scripts/top-up.sh USER AMOUNT}"
AMOUNT="${2:?usage: scripts/top-up.sh USER AMOUNT}"
KEYCLOAK_URL="${3:-http://localhost:8180}"
WALLET_URL="${4:-http://localhost:8085}"
FAIL_PREFIX="TOP-UP FAILED"
source "$(dirname "$0")/lib.sh"

bearer=$(token "$USER_NAME") || fail "no token for $USER_NAME"
sub=$(sub_of "$bearer")
[[ -n $sub && $sub != null ]] || fail "no sub in the token of $USER_NAME"
balance=$(top_up "$sub" "$AMOUNT")
echo "$USER_NAME balance: $balance"
