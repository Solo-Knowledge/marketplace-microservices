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
