# Task 3 report
Status: DONE_WITH_CONCERNS. All steps done, including Step 6 on the real stack (docker daemon was available).
- compose config (plain and chaos profile), bash -n, shellcheck (only SC2034/SC1091 info on sourced vars) OK.
- smoke.sh x2: SMOKE OK twice. seed-demo.sh x2: SEED OK, buyer1 1000.00. demo-outage-recovery: DEMO OK. k6-duplicate-replay: K6 OK (debits: 3, balance identical before/after).
- Concern: http/checkout.http still has the expensive product (needed by the later failure scenario); only its title was reworded (no "fake wallet limit").
- Chaos mode (toxic_proxy_enabled, chaos_up with PAYMENT_WALLET_URL) not exercised by a script run.
