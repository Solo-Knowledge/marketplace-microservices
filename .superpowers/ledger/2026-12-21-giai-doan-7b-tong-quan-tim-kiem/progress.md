# SDD ledger — plan: docs/superpowers/plans/2026-12-21-giai-doan-7b-tong-quan-tim-kiem.md

Spec: docs/superpowers/specs/2026-12-21-giai-doan-7-cqrs-read-model-design.md. Runner: nproc=4, RAM 15G, GH Actions. Deadline 1797891093.

## Pre-flight
| Pair/Task | Finding |
|---|---|
| T1->T2 | DayRange shared; T2 adds forSummary. consistent |
| T1->T3 | JSON timeline/filters consumed by web; consistent |
| T2->T4 | summary JSON consumed by web; consistent |
| T3->T4 | SellerOrderController.FILTERS, orders.html shared; consistent |
| T5->T6->T7 | scripts/stack measurements; T7 Step 8 (PR) skipped by workflow |
| Each task | own text consistent |
Ruling: Step "push/PR" in T7 Step 8 skipped (user instruction: no push/PR) — cost none.
Ruling: Tasks 5-7 steps needing a stack/measurement run on runner (4 cpu); measurements recorded as runner, scaled where infeasible within deadline, stated honestly — cost: weaker numbers.

## Needs human check
(browser checks: see T7 Step 6)

## Tasks
- Task 1: complete (commits 740499a..17cabd2, review clean; 6 Minor noted, not fixed: import order, test FQNs)
- Task 2: complete (commits 17cabd2..4177792, review clean; Minors noted)
- Task 3: complete (commits 4177792..913ed9a, review clean; Minors noted)
## Cần người kiểm tra
- Task 3: bố cục lưới bộ lọc 2x3 ở trang đơn của người bán; dòng thời gian tự dài thêm khi đơn đổi trạng thái (MockMvc không phủ).
- Task 4: complete (commits 913ed9a..3c963f6, review clean; Minors noted)
- Needs human (T4): bố cục hẹp của dòng ngày, <progress>, ô ngày.
Ruling: "qua hai năm" (T4) read as range crossing a calendar year -> dd/MM/yyyy — cost: cosmetic.
- Task 5: complete (commits 3c963f6..aece512, review clean). mp7b stack left running; replay only 22 msgs (not throughput).
- Task 6: complete (commits aece512..afb5e24, review clean). Measured full 1M on runner; no V2 index; 366-day overview p95 1057.7ms MISSED target 500ms (recorded as missed).
- Task 7: complete (commits afb5e24..a8e0f2a: a7487ae measurements, a8e0f2a docs); verify BUILD SUCCESS; task review folded into final review
Ruling: Part A measured "before"/"after" sequentially (RAM) not interleaved — cost: ~16% p95 gap may be noise; recorded as not-met.
Ruling: ORDER_QUERY_CONSUMERS default set to 3 (1.60x faster replay by plan rule) — cost: revert to 1 in application.yml/compose.yaml/.env.example/README.
Ruling: No V2 index kept — numbers didn't meet the keep rule — cost: 366-day overview stays missed (1057.7ms vs 500ms).
Ruling: Final review had no Critical/Important; one fix wave (766e494, comments/docs only) without re-review — cost: a doc wording slip.
Final: all tasks complete, final review done.
