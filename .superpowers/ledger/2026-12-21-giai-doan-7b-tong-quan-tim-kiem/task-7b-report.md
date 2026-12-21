# Task 7 Part B report

Status: DONE (Steps 4-7; Step 8 skipped as instructed).

Files: docs/adr/0009-postgresql-for-the-order-read-model.md (new); journal section 7b (five-measure table, baseline table, limits, human-check list, 7a corrections); README (status, API table, consumers, two measure scripts, `Replay alone` and REPLAY_TIMEOUT, dashboard panel, measured read lag, Tiến hoá); architecture.md, development.md, troubleshooting.md; thiết kế tổng (status, 7b criteria table, "Còn nợ"); spec giai đoạn 7 status line.

Honesty points: 366-day overview written as MISSED (1057.7 / 1079.0 vs 500 ms); baseline p95 53.3 -> 62.1 (+16%) marked not met, cause undiagnosed, not interleaved; phase 7 marked 🟨; debts of phase 6/7a stay "need re-measuring locally". Both Task 6 and Part A final-code search runs are shown. Guesses labelled unverified: why trigram is unused, why idx_orders_buyer idx_scan is 0, OpenSearch threshold extrapolation (~110-125k orders per shop), accumulator-table remedy.

Verify: `./mvnw -B verify` -> BUILD SUCCESS (default consumers=3; order-query 50 tests, web 121, gateway 37). No failures, no fix needed. No containers/volumes left.
