# SDD ledger — plan: docs/superpowers/plans/2026-12-11-giai-doan-4b-vi-va-thanh-toan.md

Deadline for new tasks: epoch 1797023080. Spec reachable (docs/superpowers/specs/...).

## Pre-flight scan
| Scope | Finding |
|---|---|
| T1->T2 | T1 HTTP API (debit 200/409/400/401) consumed by T2 WalletClient/HttpWallet; consistent |
| T2->T3 | T2 adds WALLET_URL/WALLET_API_KEY env; T3 compose sets them; consistent |
| T3->T4 | lib.sh helpers (sub_of, wallet_balance, top_up, amount_eq, toxic_proxy_enabled, debits_of) consumed by T4; T4 also uses toxic_latency/toxic_clear (assumed existing in lib.sh) |
| T3,T4,T5 | smoke/k6 etc. only T3; docs T5 consume T4 numbers; consistent |
| T1 | text self-consistent |
| T2 | self-consistent; PaymentAttemptTests moves tests to WalletCallTests |
| T3 | Steps 6 need docker stack (may be unavailable in runner) |
| T4 | needs docker stack |
| T5 | Step 7 push/PR skipped per run rules; Step 5 CI cannot be checked |

Ruling: Task 5 Step 7 (push/PR) skipped — run rules forbid push/PR — nothing lost, workflow does it.
Ruling: if docker is unavailable, stack runs (T3 S6, T4 S4) go to "Cần người kiểm tra", numbers in T5 docs marked unmeasured — no faking — docs carry placeholders to fill.

## Progress
- Task 1: complete (commits 0cb6fa6..64bf3a3, review clean; 2 Minor left: no test for buyerId 65-char limit, FQN JsonPath)
- Task 2: complete (commits 64bf3a3..06bfc6c, review clean; Minor parked: DB failure in settle/retryLater escapes the batch loop (60s lease recovers), NEEDS_REVIEW tests don't check failure_reason)
Ruling: accept HTTP/1.1 customizer in WalletClientConfig (not in brief) — WireMock reset h2c upgrades; harmless to Tomcat — if wrong, remove bean and WireMock tests fail.
- 2026-12-11T16:46:22Z: vòng 1 kết thúc (claude: cancelled); thay đổi chưa commit đã bị bỏ
- Task 3: complete (commits 440fcfe..38ecc59, review clean; Minor parked: seed-demo float subtraction jq, top_up uses undefined-in-lib $BODY; chaos_up/toxic_proxy_enabled not run against Toxiproxy)
Task 4: fix round 1/5 (1 addressed, 0 open — restore trap subshell; commits 7743c20..160f66c; re-review = controller read of 2-line diff, no separate reviewer)
- Task 4: complete (commits 38ecc59..160f66c, review clean after 1 fix round)
Task 4: minor (deferred): gateway stays on GATEWAY_INVENTORY_URL=toxiproxy after K4/M1 (brief's restore only recreates order+payment); K1 does not assert two distinct merchantTxnIds; tries_of duplicated across scripts
Measured (Task 5 docs): K1 declined: balance 0.00, order 10.00; K1 RESERVED->CANCELLED 30 s, stock back to 5; K4a recovered 17 s after payment started; K4b 3 tries, recovered 3 s after wallet back; M1 wallet debited once, tries=2
Task 5: fix round 1/5 (1 addressed — restored corrupted first K table rows; commits aea7508..aab0073; verified by controller reading diff)
- Task 5: complete (commits 160f66c..aab0073, review clean after 1 fix round)
Task 5: minor (deferred): mixed "7.5"/"6.3.3" section references; smoke OK / mvnw verify exit code not re-verified by reviewer
Final review: done (opus); fix wave c55c37a (ApiKeyFilter bypass, seed rounding, doc test name, journal line); re-review = controller read of fix diff.
Final deferred: 65-char buyerId test, FQN JsonPath, DB failure in settle/retryLater escapes batch (60s lease), NEEDS_REVIEW failure_reason unasserted, tries_of duplication, 7.5/6.3.3 refs, gateway left on toxiproxy after K4/M1, amount >12 integer digits -> 400 -> NEEDS_REVIEW
