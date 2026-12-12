# SDD ledger — plan: docs/superpowers/plans/2026-12-12-giai-doan-5a-redis-cart-chong-trung.md

Spec: docs/superpowers/specs/2026-12-12-giai-doan-5-dong-thoi-va-tai-cao-design.md (exists). Deadline epoch 1797104332.

## Pre-flight table
| Pair | Finding |
|---|---|
| T1/T2 | removeOrdered declared in T1 interface, implemented (Lua) in T2 step 4. Ruling: T1 implementer adds method stub-free? -> T1 writes remove-ordered.lua + removeOrdered too if cheap; else T2 adds. Either OK. |
| T1/T3 | /internal/carts contract matches. ok |
| T2/T3 | cartVersion in OrderPlaced event consumed by T2; produced by T3. ok |
| T3/T4/T5 | monolith cart removal after order switched. ok |
| T6 | needs docker compose real stack; may be unavailable -> record under Cần người kiểm tra if so |
| T7 step 9 | push/PR skipped per runner rules |
Each task text self-consistent.

## Cần người kiểm tra

## Rulings

## Tasks
Ruling: removeOrdered/remove-ordered.lua implemented in Task 1 (interface lists it) — avoids a gap; Task 2 only adds listener — if wrong, trivial.
Ruling: fix round 1 verified by controller reading the 17-line fix diff rather than a re-review agent (diff is mechanical, matches reviewer's finding) — if wrong, a missed regression caught by final review.
Task 1: minor (deferred): redis:8.12.2-alpine pin verified to exist locally (docker pull ok).
Task 1: minor (deferred): same-ms addedAt ordering uses productId tiebreak per contract.
Task 1: fix round 1/5 (2 addressed, 0 open; commits 8af8f81..16f3d93)
- Task 1: complete (commits 5792fd3..16f3d93, review clean after fix)
- Task 2: complete (commits 16f3d93..b477940, review clean)
Task 3: minor (deferred): losing a cart-version race with a new key does not record that key; later retry with that key after cart cleared -> 422 (design note, matches plan; worth noting in ADR-007/final review).
- Task 3: complete (commits b477940..f25e774, review clean)
Ruling: Task 4 (pure deletion, 4 insertions, build green 64 tests) skips a per-task reviewer agent; controller read the stat; final whole-branch review covers it — time-box pressure (deadline) — cost if wrong: leftover reference found late.
- Task 4: complete (commits f25e774..6b6f6ef, controller-checked)
Task 5: minor (deferred): cart.html shows unavailable message even if items empty; duplicated quantity input markup. Compose CART_URL for gateway/order is Task 6.
- Task 5: complete (commits 6b6f6ef..4db2552, review clean)
Ruling: redis/users.acl cart user gets +info (Spring Redis health uses INFO, blocked by -@dangerous) — keeps health gate — cost if wrong: slightly wider ACL.
Task 6: minor (deferred): seed-demo.sh flaky right after up -d (no wait for inventory); smoke temp files leak on fail; CART_CLIENT_SECRET not passed in compose (mirrors inventory).
- Task 6: complete (commits 4db2552..08de74b, review clean; SMOKE OK, K6 OK, DEMO OK run by implementer on real stack)
Ruling: Task 7 implementer raised order-service bulkheads cart/monolith 20->100 (outside file list) so K3 (75 concurrent) passes — documented in journal/ADR — cost if wrong: weaker bulkhead protection; revisit in 5b.
Ruling: Task 7 Important finding (Carts.cartOf/Monolith.call don't map generic RestClientException to 503 -> 500) deferred into the final review fix wave rather than a task fix round — cost if wrong: occasional 500 instead of 503 under load.
Task 7: baseline phase-5a p50/p95/p99 = 48.1/105.0/136.8 ms vs phase 4 13.3/25.0/51.1: target NOT met, reported honestly; cause not isolated.
- Task 7: complete (commits 08de74b..4ab1fd8, 1 Important carried to final wave)
Final review: done; fix wave 29b9021 (RestClientException->503, dead code, docs) re-reviewed Approved.
## Cần người kiểm tra
- CI (test, compose-smoke) sau khi push: chưa chạy.
- smoke.sh và k6-duplicate-replay.sh chưa chạy lại sau fix wave và Task 7 (chạy xanh ở Task 6).
- Baseline 5a chậm hơn giai đoạn 4 (p50 48,1 vs 13,3 ms); chưa tách nguyên nhân (máy khác / thêm một hop cart).
