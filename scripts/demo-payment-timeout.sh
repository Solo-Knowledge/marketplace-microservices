#!/usr/bin/env bash
# M1 demo (payment answers after the caller's timeout): not available in phase 4a.
# Payment is reached through Kafka now, so there is no `payment` Toxiproxy proxy to slow down.
# The scenario returns with the wallet provider in phase 4b.
set -euo pipefail

echo "This scenario waits for phase 4b (wallet-provider): payment no longer sits behind a"
echo "synchronous call, so there is no 'payment' proxy to slow down. Nothing to do."
exit 0
