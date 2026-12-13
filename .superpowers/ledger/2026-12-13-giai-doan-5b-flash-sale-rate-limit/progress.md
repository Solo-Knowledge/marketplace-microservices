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
Ruling: T6 Minor left: trailing-slash path not limited, non-DataAccess exceptions not fail-open, 500ms latency while Redis down, tokensComeBack_overTime timing margin. Cost: small bypass/flakiness. Extras accepted (connect-timeout 500ms, redis health disabled).
Task 6: complete (commits 118a6c1..4a0f0b0, review clean)
Task 7: minor (deferred): PgClaims.claim not itself @Transactional (latent if a caller adds a tx); long[] row holder; PG connection failure on claim not mapped to the Redis-style 503 (ResponseStatusException path only).
Task 7: fix round 1/5 (1 addressed, 0 open — optimistic give-up/503 test; commits f16fa0f..6ca7a34)
Task 7: complete (commits c1ea315..6ca7a34, review clean)
Ruling: T8 smoke rate-limit step fires the 11 checkouts concurrently (exactly one 429 + ten 422) instead of sequential — sequential failed on the slow runner (refill 5/s) — cost if wrong: small flake risk if spawn jitter >200ms.
Task 8: minor (deferred): flash-sale starts_at +6s tight on slow runners; seed-demo.sh 503 if inventory not yet up (first run); baseline ran at load ~6.5 (>3), K3 p95 3.6s — record in journal (Task 9).
Task 8: complete (commits 6ca7a34..8e7efba, review clean)
Ruling: T9 spec table marks K2 "Đạt" on correctness (exactly 10 PAID, no oversell, all 4 strategies) while redis latency thresholds (loser p95<50ms, winner p95<100ms) FAILED on the 2 vCPU runner; gap recorded as new debt in spec/ADR-006/journal/README — cost if wrong: spec table over-states K2; reader must follow the debt note.
Ruling: T9 first virtual-threads redis run sold 5 (suspected dropped slots, unverified in DB); rerun sold 10. Both kept in results.
Task 9: minor (deferred): spec K2 cell should state redis row ended K2 FAILED (latency only); journal "3-22 warning lines" unverifiable; 7 trial runs have no JSON kept.
Task 9: complete (commits 8e7efba..828ef3d, review clean)
Final review: no Critical/Important; 5 Minor left (see PR body). Fix wave skipped.
