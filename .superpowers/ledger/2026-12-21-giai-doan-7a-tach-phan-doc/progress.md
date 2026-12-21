# SDD ledger — plan: /home/runner/work/marketplace-microservices/marketplace-microservices/docs/superpowers/plans/2026-12-21-giai-doan-7a-tach-phan-doc.md

Spec: docs/superpowers/specs/2026-12-21-giai-doan-7-cqrs-read-model-design.md (reachable). Deadline epoch 1797868303.

## Pre-flight
| Pair/task | Finding |
|---|---|
| T1->T2 | T1 produces tables + OrderProjection.apply; T2 consumes. OK. T1 creates SecurityConfig, T2 modifies. OK |
| T2->T5 | T5 removes order-service tests moved in T2. OK |
| T3 | independent of T4 except gateway routes. OK |
| T4->T6 | placed=N, used by scripts. OK |
| T6->T7 | T7 measures on stacks from T6. T7 Step1 baseline needs worktree at f9a0009 (exists in log) -> runner-feasible |
| T1 self | Step 4 SQL has "..." elided; implementer fills. OK |
| T6 self | Step 7 uses real docker; run on mp7a only. OK |
| T4 self | order() handles placed 1..9; test uses placed=10 -> 404. consistent |

## Rulings
- Ruling: proceed in current tree on phase-7a, no worktree — instruction from run header — if wrong none.
- Ruling: Task 7 step 6 (PR) skipped; workflow does it.

## Cần người kiểm tra
- Task 4: browser check that the waiting page (Refresh header) reloads and shows the order, and that a 204 from the status poll keeps the badge polling every 3s

## Tasks
- Task 1: complete (commits 8afb66b..c541404, review clean; minors: stale outbox comment in application.yml, sleep-based negative tests, Line fields unvalidated)
- Task 2: complete (commits c541404..71edb67, review clean; style minors parked)
- Task 3: complete (commits 71edb67..7920194, review clean; minors: HEAD/OPTIONS on order paths now 404 at gateway (whole-branch review to consider), README/compose in T6/T7)
- Task 4: complete (commits 7920194..11cca0a, review clean; minor: 204 test doesn't assert empty body)
- Task 5: complete (commits 11cca0a..2a1ce30, review clean; README stale endpoints -> Task 7 step 3)
- Task 6: complete (commits 2a1ce30..8a46637, review clean; carry to T7: postgres/init/01-databases.sh comment still says down -v; README note rebuild script fails on empty read model; don't quote n/s as throughput; smoke.sh size=100 minor)
- Task 7: complete (commits 8a46637..a2ff0b5, reviewed in the final whole-branch review, no Critical/Important)
Final review: clean, merge-ready. Parked minors: tie-break order_id ASC vs old DESC; unknown event types dropped; rebuild script partial state if offset reset fails; doc nits (5xx vs 500/502/503/504; 10 tries vs 9 reloads).
