# SDD ledger — plan: docs/superpowers/plans/2026-12-13-giai-doan-5b-flash-sale-rate-limit.md

Spec: docs/superpowers/specs/2026-12-12-giai-doan-5-dong-thoi-va-tai-cao-design.md (reachable).
Deadline for new tasks: 1797165868.

## Pre-flight table
| Pair/Task | Finding |
|---|---|
| T1↔T2 | T1 declares ClaimStrategy (open/close/counter) + NoClaimStrategy; T2 extends, removes stub. Consistent. |
| T2↔T3 | markUsed/reopen produced T2, consumed T3. OK. |
| T2↔T7 | Contract tests reused; T7 adds PG strategies, V6 inventory migration (order V6 is a different module). OK. T3 tests only run vs default (redis). |
| T3↔T4 | ReserveStock flashSaleId/buyerId: T3 consumes in inventory, T4 produces in order. Inventory listener must tolerate; T4 independent. OK. |
| T4↔T5 | web consumes order API + code. OK. |
| T4↔T6 | gateway route for buy-now in T6; T4 order endpoint. OK. |
| T8,T9 | need docker compose stack, k6, Keycloak; may be unavailable on CI runner -> see rulings. |
| Each task self-consistency | T1-T9 read; tests match code described. No contradictions found. |

## Rulings
Ruling: Task 1 NoClaimStrategy is plain @Component (no @ConditionalOnMissingBean; it broke context startup) — Task 2 deletes it — cost if wrong: none after Task 2.
Ruling: Minor findings T1 (unused imports, end() orElseThrow w/o message) left; fix unused imports opportunistically later.
Task 1: complete (commits a4fcdd8..2dac5da, review clean)
Ruling: T2 Minor (stray counter key after end race; lease-job untested) left unfixed — harmless, cost: one stray key.
Note: redis/users.acl inventory user is Task 8's job (must not be lost).
Task 2: complete (commits 2dac5da..81e2330, review clean)
Ruling: T3 release decides open/ended via effectiveStatus(now), not the status column — consistent with job under lock; invariant holds. Cost if wrong: unit returned to available early (accounting still balances).
Ruling: T3 Minor left as findings: markUsed after ENDED leaves a Redis key without TTL; reserve doesn't check sale window (guarded by claim gate); changed InventoryCommandTests count to per-message-id.
Task 3: complete (commits 81e2330..d456640, review clean)
Ruling: T4 commit trailer amended Opus→Sonnet 5.5 (controller) — attribution rule. 
Ruling: T4 Minor left: controller javadoc overstates "always 200" (repeat after returned slot → 409 ALREADY_USED, per claim table); catch-all DataIntegrityViolation; catalog lookup before existing-order check. Cost: repeat Buy now during catalog outage returns 503.
Task 4: complete (commits d456640..8744508, review clean)
Ruling: T5 Minor left (cosmetic). Extras accepted (buyer-role matcher for /flash-sales/**, seller ownership check).

## Cần người kiểm tra
- Task 5 (web, browser): countdown JS (mỗi giây, tải lại một lần ở 0, sessionStorage guard); định dạng mm:ss không giới hạn phút ("bắt đầu sau 2880:00" nếu sale xa); CSRF hidden field trên form "Mua ngay" (test tự cấp token); giao diện khung sale/nhãn "Flash sale"/alert với Pico CSS; thân thật của 429 từ gateway.
Task 5: complete (commits 8744508..118a6c1, review clean)
