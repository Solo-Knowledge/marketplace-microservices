# Task 8 report

Status: DONE_WITH_CONCERNS
Commit: c78a5e5 docs: what the traces and metrics say about the four unexplained figures (journal + 6 k6 result files)
Code changes: none. So final verification was `bash scripts/smoke.sh` on the running stack (telemetry on): SMOKE OK. `./mvnw verify` not run (no code changed).
Stack left down (`docker compose --profile observability --profile chaos down`, volumes kept).

All figures were measured on the runner: nproc 4, 15 GiB RAM, 2 GiB swap, whole stack and k6 on one machine, 2026-12-19, UTC. The stack was rebuilt from an empty volume at 05:28 with TELEMETRY_ENABLED=true and --profile observability. Runs are compared only with each other. No default was changed.

## Sequence
- seed 05:31:53
- K3 05:32:00-05:32:42: K3 OK, p95 2939.5 ms
- baseline 05:32:42-05:35:45: FAILED, rc 99. 4 checkouts not 200, 8 carts not empty in 5 s, max 11.52 s
- D4 part 2, five runs, 05:37:50-05:41:47
- K2 four runs, 05:42-06:01
- smoke, then down

## Main finding (not in the plan): a JVM freeze from a Full GC while the heap sits in swap
- During the baseline, order-service stopped for 9.864 s (`jvm_gc_pause_max_seconds{gc="MarkSweepCompact"}`).
  - The JVM chose Serial GC by ergonomics; max heap is 288 MiB.
  - The container sat at its memory limit: 371/384 MiB, with 194 MiB in swap. Docker allows swap equal to mem_limit by default.
  - Every hung checkout's order server span started at the same instant (05:33:24.28), after a gap of about 9.7 s following the gateway's client span. The outbox stood still for 10 s as well.
  - Tomcat had only 8 busy threads and HikariCP had nothing pending.
  - This produced the 10 s hangs, and is probably also Task 7's unexplained K3 hang. That one is not verified: its lgtm data is gone.
- During K2:
  - run 1: gateway Full GC 15.76 s and inventory 9.27 s;
  - run 4: order 13.08 s.
- With swap turned off (temporary override, `memswap_limit` = `mem_limit`), order and inventory were OOM-killed within about a minute under K2 (dmesg: anon-rss about 389 MB). The 384 MiB limit is not enough under load; swap was hiding it.
- Written as a proposal only: memory limits, MaxRAMPercentage, memswap. Changing them would change defaults.

## D1-D4
- **D3: not supported on the runner, no fix.**
  - `marketplace_outbox_unsent` peaked at 49 (order) and 13 (inventory) at 10 s resolution, never above 100.
  - PENDING to RESERVED: p99 1149 ms, max 10502 ms. The 10 s spike is the GC freeze. Two other p99 bumps (1.3-1.4 s) did not line up with a high unsent count.
  - The test `publishBatch_moreThanOneBatch_...` was not written, because the plan's condition was not met.
  - Local verdict: chưa kết luận, cần đo trên máy local.
- **D1: root cause fixed by Task 2 (reproduced by test). The original symptom did not appear.**
  - Search: Tempo, K3 then baseline straight after stack-up. 0 `/api/cart` requests over 2 s; the longest found was 228 ms, out of 1000 results.
  - Not written as "đã giải quyết".
  - A second possible mechanism (a cart Full GC with swap; cart had 123 MiB in swap) was not seen in this run. Chưa kết luận, cần đo trên máy local.
- **D4: confirmed, 5 of 5 runs.**
  - Start to RESERVED: 42.2-43.2 s. Kill to "Stabilized group": 41.9-42.9 s, which is session.timeout.ms 45000 from the last heartbeat (3 s interval).
  - Split: about 11-12 s of startup until the new consumers join (healthy at 13 s), about 30-31 s waiting for the dead members' session to expire, under 0.5 s of processing.
  - Consumer settings: classic protocol, group.instance.id null.
  - 5c's 89 s was not reproduced (chưa kết luận).
  - Proposal only: static membership or a shorter session timeout. The cost is noted, made riskier by the GC freezes above.
- **D2: chưa kết luận, cần đo trên máy local.**
  - K2 runs:
    - run 1: loser p95 4.76 s, p99 23.8 s, 1751 5xx;
    - run 2: loser p95 3.63 s, 0 5xx;
    - run 3: OOM-killed, no-swap experiment;
    - run 4: loser p95 3.89 s, 1513 5xx.
  - HikariCP pending was 0 in every run, so HikariCP is ruled out on the runner.
  - Gateway Tomcat was at 200/200 in all runs that completed, order at 189-194.
  - Three slowest losers:
    - run 1: about 17 s inside the gateway after order answered 503 in 1-36 ms (gateway Full GC);
    - run 4: gaps before the server spans (gateway to order 0.6-1.2 s, order to inventory 1.2-1.6 s), then order's 2 s read timeout fires although inventory answered in 14 ms, and the breaker opens.
  - Run 2: at p95, about 2.4 s of k6's 3.6 s lies outside the gateway server span. This is consistent with waiting for a Tomcat thread, but cannot be separated from waiting for CPU (load above 10).
  - The one config change tried (no swap) killed the services, so there are no "after" numbers.

## Other failures, recorded exactly
- K2 run 2: `K2 FAILED: the sale or its orders did not settle in 60 s` (8 PAID, 2 RESERVED). 888 overdue RESERVED orders from the baseline were queued ahead of them in PaymentDeadlineJob (the known limit from Task 7).
- K2 run 3 (no-swap): `K2 FAILED: no flash sale for product ...`, because of the OOM kills. Its results JSON (all zeros) is committed as a record.

## Concerns
1. D2 has 2 usable "before" runs plus 1 more (3 in total), and 0 "after" runs: the single allowed change killed the services. D2 stays open.
2. The commit trailer follows the brief (`Co-Authored-By: Claude Sonnet 5.5`). The session's system attribution said Opus 5.5. Amend if the ledger expects the other one.
3. The memory and swap finding affects how every later load test should be read. It needs a decision on mem_limit or the JVM flags, after measuring on the local machine. The README's RAM statement may need revisiting (Task 9).
4. Gauges sample every 10 s, so short peaks may be missed. Trace durations from the Tempo search are whole-trace lengths, which include async work for winners. Only loser distributions were used.
5. The baselines leave thousands of unpaid orders that block expiry for 15-25 minutes. Plan K-runs on a clean volume.

## Fix round 1 (docs only)
Journal edits:
- Main finding: the GC freeze is the supported cause of the hangs. It is backed by three signals that line up: the gap before the server span, the outbox stall, and `jvm_gc_pause_max_seconds`. Swap as the reason for the long pause is now worded as "khả năng cao, chưa tách được" from CPU starvation and cgroup reclaim throttling. The text also says the swap figures were read about 4 minutes after the freeze, and that the swap-off experiment ended in OOM, so it confirms nothing. The same rewording is in the "Giới hạn đã biết" line.
- The link to Task 7's K3 hang is downgraded to "có thể … chỉ là giả thuyết, chưa kiểm chứng".
- The 5c comparisons are removed from the D3 and D4 conclusions. D4 now says: "Lần chạy này không ra số nào lớn hơn 43,2 s".
- Minor fixes:
  - the 320 threads now cite their source (`jvm_threads_live`, 05:32:50);
  - "Ba service" became "Order và inventory";
  - D4 says the 30-31 s is counted from when the new consumers joined.
No tests apply (docs only).
