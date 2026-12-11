# Task 4 report
Status: DONE. Scripts k1-payment-retry.sh, k4-payment-outage.sh, demo-payment-timeout.sh (M1) written; lib.sh already had toxic_latency/toxic_clear.
Ran: K1 OK, K4 OK, M1 OK, SMOKE OK (real stack).
Measured (verbatim):
- K1: "declined: balance 0.00, order 10.00"; "expired: RESERVED to CANCELLED in 30 s, stock back to 5"
- K4 (a): "recovered 17 s after payment started"
- K4 (b): "tries before the wallet came back: 3"; "recovered 3 s after the wallet came back"
- M1: "wallet debited once, payment still waiting: tries=2"
After runs: order has ORDER_PAYMENT_DEADLINE=15m, payment WALLET_URL=http://wallet-provider:8085.
Concern: chaos_up also recreates gateway with GATEWAY_INVENTORY_URL=http://toxiproxy:18082; restore (per brief) only recreates order and payment, so gateway stays on toxiproxy after K4/M1.

## Fix round 1
`restore` in k4 and M1 now runs the toxiproxy helper in a subshell: `(toxic_proxy_enabled wallet true) || true` / `(toxic_clear wallet) || true`, so `fail`'s `exit 1` no longer aborts the trap before `docker compose up -d order payment`.
Check: `bash -n` OK on both; trap simulation with TOXIPROXY_URL=http://localhost:1 printed "T: could not set proxy wallet enabled=true" then "compose step reached".
Gateway recreate in restore: skipped (brief says restore only recreates order and payment). K1 has no such pattern.
