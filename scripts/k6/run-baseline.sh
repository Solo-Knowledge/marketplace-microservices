#!/usr/bin/env bash
# Runs the checkout baseline with k6 in Docker, against a stack started by `docker compose up`.
set -euo pipefail

cd "$(dirname "$0")"
exec docker run --rm --network host \
    -e BASE_URL="${BASE_URL:-http://localhost:8080}" \
    -e KEYCLOAK_URL="${KEYCLOAK_URL:-http://localhost:8180}" \
    -v "$PWD:/scripts:ro" \
    grafana/k6:2.4.0 run /scripts/checkout-baseline.js
