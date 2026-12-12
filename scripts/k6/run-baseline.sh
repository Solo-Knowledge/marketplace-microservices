#!/usr/bin/env bash
# Runs the checkout baseline with k6 in Docker, against a stack started by `docker compose up`.
# Result: scripts/k6/results/$RESULT.json (k6 summary export); RESULT defaults to checkout-baseline-phase-5a,
# so the phase 4 result (checkout-baseline-phase-4.json) is not overwritten.
set -euo pipefail

cd "$(dirname "$0")"
RESULT="${RESULT:-checkout-baseline-phase-5a}"
mkdir -p results
exec docker run --rm --network host --user "$(id -u):$(id -g)" \
    -e BASE_URL="${BASE_URL:-http://localhost:8080}" \
    -e KEYCLOAK_URL="${KEYCLOAK_URL:-http://localhost:8180}" \
    -v "$PWD:/scripts:ro" -v "$PWD/results:/results" \
    grafana/k6:2.4.0 run --summary-export="/results/$RESULT.json" /scripts/checkout-baseline.js
