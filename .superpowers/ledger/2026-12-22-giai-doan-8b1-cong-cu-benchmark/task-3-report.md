# Task 3 report: S1 mixed journey

Files: scripts/bench/profiles.json, scripts/k6/s1-mixed-journey.js, scripts/bench/tests/fixtures/s1-summary.json (real probe summary).

## Step 2 verification (k3d, layer1, 15 buyers, probe, the exact docker command plus `--user "$(id -u):$(id -g)"`)
- k6 exit 0 (300 s run). OTLP at localhost:4318 reachable (k3d-up.sh maps port 4318 of the monitor chart's lgtm).
- summary: `http_req_duration{action:buy,step:3}` count=323; all 12 action x step series present, for both http_reqs and http_req_duration.
- No 429: Prometheus `http_reqs_total{run_id="probe-s1",status!~"200|202|204"}` shows only 404 (order_poll right after checkout, expected) and 503 at step 2.
- Prometheus has `http_reqs_total{run_id="probe-s1",action="browse"}` (name, status, step labels).
- checkouts_attempted=114, checkouts_ok=106, orders_paid=106, buy_journey count=106 (med 1.55 s, p95 2.07 s).
- `sql orders "SELECT status,count(*) ..."` PAID=106 == checkouts_ok. (RESERVED=74 are leftovers of a first failed probe run with a wrong field name, plus one manual debug order; prepare.sh was not re-run between.)

## Findings
- Checkout response field is `orders[].orderId`, not `id`; the first probe run caught this.
- k6 container needs `--user "$(id -u):$(id -g)"`: prepare.sh makes WORKDIR mode 700 and the image user cannot read tokens.json. The brief's command fails with "permission denied" without it (Task 5+ runners must pass it).
- The 8 failed checkouts (and 21 cart_put / 21 cart_get 503, all at step 2) came from the cart pod being OOMKilled (exit 137, 1 restart at 17:17:46Z) with layer1 / 100m request. Not a script bug, but a layer1 memory-limit concern for the full runs.
- Extra request names beyond the brief: `cart_delete` (buy action, clearing the cart). Step is computed from `exec.instance.currentTestRunDuration`; step n spans ramp+hold of that step.
- k6 prints `✓ 'max>=0'` thresholds; `thresholds` fail flag in summary.json shows `false` meaning "not failed" is inverted per k6 export (ok=false means not breached). Task 4 should not treat that as failure.
