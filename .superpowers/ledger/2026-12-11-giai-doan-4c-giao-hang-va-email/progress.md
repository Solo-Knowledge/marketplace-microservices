# SDD ledger — plan: docs/superpowers/plans/2026-12-11-giai-doan-4c-giao-hang-va-email.md

Deadline for new tasks: epoch 1797023223. Spec reachable (giai-doan-4 design).

## Preflight table
| Pair / task | Finding |
|---|---|
| T1 self | tests vs code consistent |
| T1→T2 | Topics.SHIPPING_EVENTS, payloads {orderId,trackingCode}; consistent |
| T1→T3 | OrderSnapshot.trackingCode consumed by notification OrderEvent; consistent |
| T1→T4 | OrderResponse.trackingCode -> web OrderDetail; consistent |
| T2 self | consistent |
| T3 self | consistent |
| T4 self | consistent |
| T5 | needs 4b on origin/main (Step 0); branches: only main + phase-2 on origin, likely blocked |
| T6 | Step 7 skipped (workflow pushes) |
Ruling: Task 6 Step 7 (push/PR) skipped per run instructions — workflow does it — none.
Ruling: Task 6 Step 5 CI-green part can't be verified locally — noted in Cần người kiểm tra.

## Progress
- 2026-12-11T16:47:59Z: vòng 1 kết thúc (claude: cancelled); thay đổi chưa commit đã bị bỏ
- Task 1: complete (commits 7d55af2..030433c, review clean; Minor parked: Delivered-ignore path & blank trackingCode untested, DTO field order)
- Task 2: complete (commits 030433c..6070593, review clean; Minor parked: two-runner test may not overlap, eventsFor(0) 2s poll, unused validation dep, moved++ unconditional)
- Task 3: fix round 1/5 (1 addressed, 0 open — racy emailLookups_areCached; commits 0aee6a3..478baa8)
- Task 3: complete (commits 6070593..478baa8, review clean after 1 fix round)
- Task 3: minor (deferred): OrderPaid buyer email sent before seller lookup (dup on seller transient failure; resolve addresses first); no SMTP timeouts in application.yml; unused scheduling pool prop; Mailpit pinned axllent/mailpit:v1.27.10 in Testcontainers — Task 5 must use the same tag
- Task 3: realm import into live Keycloak unverified -> Cần người kiểm tra
- Task 4: complete (commits 478baa8..032c1fe, review clean)
- Task 5: BLOCKED — Task 5 waits for 4b on main (origin/main has no wallet-provider/ and smoke.sh has no buyer18; only origin/phase-4b exists). Plan Step 0 says stop and report blocked.
Ruling: Task 6 not started — it documents phase 4 as complete (README K1–K6 scripts from 4b, journal, spec section 9) which would be false while Task 5 and 4b are missing — cost if wrong: docs for 4c delayed until after 4b merges.
## Cần người kiểm tra
- Merge 4b into main, merge main into phase-4c, then rerun plan for Tasks 5-6.
- Keycloak realm import of client marketplace-notification (service account + realm-management view-users) not verified on live Keycloak.
- Mailpit tag axllent/mailpit:v1.27.10 pinned in Testcontainers; Task 5 must use same tag in compose.
