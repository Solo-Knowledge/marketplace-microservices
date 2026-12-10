#!/usr/bin/env bash
# Runs every test-*.sh in this folder; exits non-zero if any file fails.
set -euo pipefail

cd "$(dirname "${BASH_SOURCE[0]}")"
status=0
for file in test-*.sh; do
    echo "== $file"
    bash "$file" || status=1
done
exit "$status"
