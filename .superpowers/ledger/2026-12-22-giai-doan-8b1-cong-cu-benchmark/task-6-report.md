# Task 6 report: bench.sh, one command for a measured run

Status: DONE_WITH_CONCERNS (the tool did what it should in every step; the S2 probe run failed one correctness check because of known system behaviour, which the tool caught)

Commit: c29ebca feat(bench): one command for a measured run (scripts/bench/bench.sh only)

shellcheck (koalaman/shellcheck:v0.12.0 -x): clean, exit 0. A first pass gave 3 SC2337 warnings (grep -q/-m in a pipe under pipefail). I fixed them with `[[ $(docker inspect ...) == true ]]` and with grep reading a here-string.

## Design points (beyond the brief)
- STACK is checked on the first lines, before any command runs. If unset, it means k3d (like prepare.sh). Usage errors also exit 2.
- Profile full: `git status --porcelain --untracked-files=no` must be empty, as the brief says ("file đã track"). Otherwise exit 2 with "cây làm việc chưa sạch". meta.commit gets `-dirty` when a probe runs on a dirty tree.
- run_id `<YYYYMMDD-HHMMSS>-<s>-<layer>-run<k>`. k = 1 + the highest run<k> in BENCH_OUT/raw for today's date, scenario and layer. Work dir: `${XDG_CACHE_HOME:-~/.cache}/marketplace-bench/<run_id>/`, mode 700. It holds tokens, summary.json, samples.jsonl, meta.json, correctness.json, judge-N.json and k6.log, and is kept afterwards.
- k6 runs detached (`docker run -d --name bench-k6-<run_id> --user uid:gid`) with the Task 3 flags plus `--summary-export`.
- **meta.start is k6's own test clock**, not the container start (review M1). It comes from the first `running (<elapsed>)` progress line in `docker logs -t`, minus the elapsed time; Docker stamps the line. The format seen is `running (0m01.0s)`, and h/m are handled. meta.end is when `docker wait` returns. Both are written. Check: Step 3's start/end were 304.4 s apart, for a 300 s profile.
- Judge (S1 only): `benchctl judge` runs in the background (it sleeps until window.end + 15 s). While it waits, the script polls the k6 container. If k6 ends before a step can be judged, the judge is killed and the loop ends. So the last step of a completed run is not judged live, because k6 is gone by end + 15 s; collect still scores it in the raw file. After each judged step, the average `k6CpuCores` of the samples in that step's hold is checked: over 2 means stopReason `load-generator`. Then judge exit 3 means `slo`, and exit 2 is logged as a warning and the run goes on. A stop is `docker kill --signal=SIGINT`.
- The sampler runs in the background every 5 s: `/proc/loadavg`, `docker stats --no-stream` (CPU% / 100 = cores, RAM in MiB) and the sum of `kubectl top pods -n monitoring`. It uses `set +e`, so one failed sample is skipped rather than ending the sampler. Missing values are written as null.
- Correctness queries run as the postgres superuser (`psql -U postgres -d <db>`), whose reserved slots stay free when the apps use up max_connections (Task 5 finding).
  - It waits up to 60 s for no PAYING order and, for S2, for every sale to be ENDED.
  - stock_items has no `committed` column. "committed" is the sum of COMMITTED reservations, plus the `remaining` of sales not yet ENDED. That makes the invariant exact at any moment: a sale takes its quota out of available.
  - "Paid" counts PAID, SELLER_CONFIRMED, SHIPPING and DELIVERED (nobody confirms during a run, so it equals PAID).
  - Missing k6 counters (S2) count as 0.
  - S2 adds three checks per sale: `sale_<w>_paid_equals_quota`, `sale_<w>_one_order_per_buyer`, `sale_<w>_remaining_zero`.
- meta.json:
  - run_id, scenario, layer, profile, profileParams, start, end, commit, date, imageTag, nproc, memTotalMiB, freeMiB;
  - load {before, after}, where before is the load at k6 start;
  - versions {k3d, k3s, k6}: `k3d version`, `kubectl version` server, `k6 version` from the image;
  - helmValues, deployments, hpa, state, stopReason, k6ExitCode, and sales for S2.
  - deployments condenses **Deployments and StatefulSets** to {name = first container's name, kind, replicas, requests, limits}. StatefulSets go beyond the brief's "deploy,hpa": without them postgres, kafka and redis would be missing from the per-service table, because benchctl takes its service list from `deployments` when it is not empty.
- Traps:
  - INT/TERM: set `interrupted`, send SIGINT to k6, kill the judge. The run then goes on to wait for k6, check correctness, collect and report. It prints `BENCH OK: <report>` and exits 130, and does no further runs.
  - EXIT: kills the judge and the sampler. Any k6 container still there gets SIGINT, then `docker wait` (60 s), then `docker rm -f`.
  - Nothing is deleted from BENCH_OUT or the work dir.
  - `sleep`/`docker wait` inside the loops use `|| true` or a retry loop, so a signal that kills a foreground child does not trip `set -e`.

## Step 2: early exits
```
$ STACK=compose bash scripts/bench/bench.sh s1 layer1
BENCH FAILED: bench.sh runs on k3d only (STACK=k3d), got STACK=compose
exit=2
$ echo "// x" >> README.md; STACK=k3d bash scripts/bench/bench.sh s1 layer1 --profile full
BENCH FAILED: cây làm việc chưa sạch (profile full ghi commit vào report); commit hoặc stash trước
exit=2
$ git checkout README.md        # Updated 1 path from the index
$ bash scripts/bench/bench.sh s3 layer1
BENCH FAILED: usage: bench.sh s1|s2 layer1|layer2 [--profile probe|full] [--runs N]
exit=2
```

## Step 3: S1 probe, layer1 (BENCH_CPU_REQUEST=100m, BENCH_OUT=/tmp/bench-out): PASS
```
PREPARE OK: 172 s
Load before k6: 12.41 7.53 4.86
k6 test clock started at 17:55:02          (container created 17:55:02)
Step 1: {"vus":5,"verdict":"pass","failed":[]}
Step 2: {"vus":10,"verdict":"pass","failed":[]}
k6 ended (exit 0, stop reason completed)
Raw numbers: /tmp/bench-out/raw/2026-12-22-s1-layer1-run1.json
BENCH OK: /tmp/bench-out/2026-12-22-s1-layer1.md
EXIT=0
```
- The report has all 7 sections (`## 1. Kết luận` ... `## 7. Các lần chạy và trung vị`), 3 `xychart-beta` blocks, and a per-service table in section 4 with "CPU tb / limit (nhân)" for 16 services (apps and infra).
- `grep -c eyJ` on the raw file: 0.
- Steps 0–3 all finished. Steps 1–3 pass, so capacity is 15 VU and RPS is 19.1. http_error_rate was 0 in every step, which confirms Task 4's 404 fix end to end.
- Correctness: all 4 checks ok (200 products conserved, 99 checkouts = 99 ok = 99 attempted, 99 debits 990.00 = 99 paid 990.00).
- meta: imageTag 485b4dcd57be, k3d v5.9.0, k3s v1.35.5+k3s1, k6 2.4.0, nproc 4. k6 CPU averaged 0.01 cores (max 0.03); monitoring RAM averaged 1226 MiB.

## Step 4: interrupted mid-step 1: PASS
`timeout -s INT 150` would hit during prepare.sh: prepare alone takes about 172 s, then k6 needs 90 s to reach the step-1 hold. So I sent the same signal `timeout` sends, at the right moment. bench.sh ran under `setsid`, and `kill -INT -- -<pgid>` (the whole process group, as timeout does) went out 121 s after the k6 test clock started. The step-1 hold spans 90–165 s.
```
k6 test clock started at 18:03:55
Interrupted: stopping k6, keeping what was measured
Stopping k6 (interrupted)
k6 ended (exit 105, stop reason interrupted)
Waiting up to 60 s until no order is PAYING
Raw numbers: /tmp/bench-out/raw/2026-12-22-s1-layer1-run2.json
BENCH OK: /tmp/bench-out/2026-12-22-s1-layer1.md
```
- `docker ps`: no `bench-k6-*` container left.
- raw: `stopReason: "interrupted"`, start 1797962635.095, end 1797962756.58, k6 exit 105. summary.json was written despite the SIGINT.
- Steps: 0 warmup (finished); 1, 2 and 3 have `finished: false`, verdict `unfinished`. The report says "Bậc 1 dở dang (k6 dừng trước khi hết cửa sổ giữ), không được chấm." and the step table shows "dở dang (không chấm)".
- Correctness: all 4 ok (24 checkouts = ok = attempted; 24 debits 240.00 = 24 paid 240.00). No `eyJ` in the raw file.

## Step 5: --runs 2: PASS
```
=== Run 1/2: 20261222-180615-s1-layer1-run3 ...  k6 ended (exit 0, stop reason completed)  Raw .../run3.json
=== Run 2/2: 20261222-181413-s1-layer1-run4 ...  k6 ended (exit 0, stop reason completed)  Raw .../run4.json
BENCH OK: /tmp/bench-out/2026-12-22-s1-layer1.md
EXIT=0
```
- run3 and run4 follow the existing run1 and run2. Nothing was overwritten (run1 still dated 18:00, run2 18:05).
- Section 7 of the merged report:
```
| 20261222-175209-s1-layer1-run1 | 15 | 19,1 | 10 / 26,3 / 26,2 | đạt | chạy hết profile |
| 20261222-180058-s1-layer1-run2 | dưới mức bắt đầu | — | — / — / — | đạt | bị ngắt giữa chừng |
| 20261222-180615-s1-layer1-run3 | 15 | 19,6 | 8,7 / 30,8 / 31,3 | đạt | chạy hết profile |
| 20261222-181413-s1-layer1-run4 | 10 | 13,7 | 10,3 / 25,2 / 29,4 | đạt | chạy hết profile |
| **Trung vị** (4 lần) | 12,5 | 16,4 | 10,2 / 28,6 / 30,4 | | |
```
- run4 failed step 3 on http_error_rate (1.9%). Prometheus shows 20 × 503 on cart_get, 20 on cart_put and 6 on checkout. The cart pod restarted (OOMKilled under the 320Mi limit of layer1, the same as Task 3). This is a system or environment issue, and the tool scored it correctly.

## Step 6: S2 probe, layer2: tool PASS, run FAILED one correctness check (known system behaviour)
```
PREPARE OK: 173 s
Load before k6: 11.73 7.85 6.20
k6 test clock started at 18:25:33
k6 ended (exit 0, stop reason completed)
Raw numbers: /tmp/bench-out/raw/2026-12-22-s2-layer2-run1.json
BENCH FAILED: correctness check failed (20261222-182239-s2-layer2-run1: sale_1_paid_equals_quota); report: /tmp/bench-out/2026-12-22-s2-layer2.md
EXIT=1
```
- The report was still generated. It has 7 sections, "## 3. Theo đợt sale", and the columns "HPA `desired` max | HPA `current` max" (3/3 in both waves), plus 3 xychart blocks. Section 1 says "**Kiểm tra độ đúng thất bại ở 1/1 lần chạy**". No `eyJ` in the raw file.
- Checks: stock conserved ok; checkouts 0/0/0 ok; 19 debits 95.00 = 19 paid 95.00 ok. Wave 1: **9 paid of quota 10 (fail)**, 0 duplicates, remaining 0. Wave 2: 10 paid = quota.
- Cause, the same as Task 5: wave 1 got 11 × 503 on buy_now (cold start, with HPA scaling inventory 1→3 during wave 1). One slot was consumed without an order: remaining is 0 but only 9 orders exist. So `BENCH OK` as the brief expects did not happen, because the system lost a flash-sale slot. This is a real correctness finding, and the tool flagged it as designed.

## Concerns
1. **Wait-for-idle comes before prepare (as the brief orders it), so it does little.** prepare reinstalls 11 JVMs, so the load at k6 start was 11.7–12.6 in every run. The brief's step 2 wait always passed before prepare. Waiting after prepare would measure on a calmer machine, but costs up to 300 s per run. Worth deciding in 8b-2. Not changed here.
2. S2 wave 1 loses flash-sale slots on 5xx at cold start (Step 6, and Task 5). It fails `paid_equals_quota`, so every cold S2 run may report BENCH FAILED. This is system behaviour (inventory/flash-sale), not a tool bug.
3. Layer1 cart OOMKilled at 15 VU (320Mi limit). It produced 503s and lowered run4's capacity to 10 VU.
4. benchctl (Task 4) ranks an **interrupted** run as "dưới mức bắt đầu" and keeps it in the median. In the merged report, run2 (interrupted) pulled the median down to 12.5 VU. Section 1 of an interrupted run also lists steps 2 and 3 as "dở dang" although they never started. Both are benchctl behaviours, not bench.sh. Perhaps interrupted runs should be left out of the median.
5. The HPA milestone in the S2 report says "0 s after the first wave opened". HPA went 1→3 about 20 s into wave 1, which the 30 s series step rounds down. JVM-start CPU right after prepare may also push the HPA. This is benchctl precision, not measured further.
6. The last S1 step is never judged live: k6 is gone by end + 15 s. It is scored by collect only, which is enough because there is nothing left to stop.
7. README is not updated in this task; the plan puts docs in Task 8. Context7 was not available; Docker/k6 behaviour (non-TTY progress lines, `docker logs -t`, SIGINT exit 105 with the summary still written) was checked empirically.
8. Left behind outside the repo: /tmp/bench-out (raw files and reports), /tmp/bench-logs, and ~/.cache/marketplace-bench/<run_id>/ (token files, by design). The k3d cluster is still running, at the S2 layer2 state. Total time was about 45 minutes (17:46–18:30).

## Fix round 1 (review I1, I2, minors 3, 4, 7)

Commit: fix(bench): survive signals in traps and waits, report an interrupted run as such (scripts/bench/bench.sh only)

Changes:
- I1: in on_signal and on_exit, `if [[ -n $judge_pid ]]; then kill "$judge_pid" 2>/dev/null || true; fi`. on_signal also clears judge_pid. The judge loop keeps its own copy (`jpid`), so clearing it does not lead to `wait ''` (the first live check below printed "wait: `': not a pid" before that change).
- I2: `sleep 2 || true` in the correctness wait.
- Minor 3: the k6 exit wait polls `k6_running` with `sleep 2 || true`, then reads `.State.ExitCode`, instead of a foreground `docker wait`. A process-group signal can kill the `docker inspect` in the loop condition, so the loop asks twice (`k6_running || k6_running`) before it decides k6 has stopped. The start-detection loop does the same.
- Minor 4: an interrupted run prints `BENCH INTERRUPTED: <report>` and exits 130. A failed correctness check still prints BENCH FAILED (exit 1). The header comment is updated.
- Minor 7: `grep freeMiB scripts/bench/benchctl.py scripts/bench/tests/*.py` finds nothing, so meta key `freeMiB` is renamed to `freeText` (a "total .., used .., free .., available .." string).

Verification:
- `bash -n` OK. shellcheck v0.12.0 `-x`: exit 0, no warnings.
- Minimal reproduction of the race: set -e, an INT trap, a judge pid already reaped, and the signal landing in the poll sleep.
  ```
  old: trap: start            -> exit=1 (the shell died inside the trap; "after the signal" never printed)
  new: trap: start / trap: end / after the signal: collect and report would run  -> exit=0
  ```
- Live on k3d (`STACK=k3d BENCH_CPU_REQUEST=100m BENCH_OUT=/tmp/bench-out bench.sh s1 layer1 --profile probe`, each run under setsid, SIGINT 100 s after the k6 clock started, inside the step-1 hold):
  - Signal to bash only (`kill -INT <bash pid>`, run5; before the jpid change, so it printed the harmless `wait: '': not a pid` line):
    ```
    Interrupted: stopping k6, keeping what was measured
    Stopping k6 (interrupted)
    k6 ended (exit 105, stop reason interrupted)
    Raw numbers: /tmp/bench-out/raw/2026-12-22-s1-layer1-run5.json
    BENCH INTERRUPTED: /tmp/bench-out/2026-12-22-s1-layer1.md
    ```
  - Signal to the process group (`kill -INT -- -<pgid>`, as `timeout -s INT` does, run6; final code):
    ```
    Interrupted: stopping k6, keeping what was measured
    Stopping k6 (interrupted)
    k6 ended (exit 105, stop reason interrupted)
    Waiting up to 60 s until no order is PAYING
    Raw numbers: /tmp/bench-out/raw/2026-12-22-s1-layer1-run6.json
    BENCH INTERRUPTED: /tmp/bench-out/2026-12-22-s1-layer1.md
    EXIT=130
    ```
  - After both: no `bench-k6-*` container (`docker ps -a`), no `docker stats` or benchctl process left. Both raw files have stopReason "interrupted", correctness ok, steps warmup/unfinished x3, `freeText` present, no `eyJ`. The merged report lists run5 and run6.
- Not reproduced live: a signal landing exactly in the ~2 s window after a judge ends (I1), or during the correctness sleep (I2). Both are covered by the minimal reproduction and by reading the code.

## Fix round 2 (final branch review: I1–I4, M1–M4, M6)

Commit: e1def51 fix(bench): one profile per report, interrupted runs out of the median, safer stops
(bench.sh, benchctl.py, test_benchctl.py, README.md, docs/guides/troubleshooting.md)

The k3d cluster was gone (kubectl: connection refused), so per the instruction it was **not rebuilt**. The bench.sh changes are verified only by bash -n, shellcheck, unit tests and simulated scenarios. No live probe was run.

Changes:
- I1: `--profile NAME` accepts any profile of profiles.json for the scenario. The name must match `^[A-Za-z0-9_-]+$` and exist in the file, otherwise exit 2 with a usage message. Profile full still needs a clean tree. README is updated.
- I2:
  - Report file: profile full writes `<date>-<s>-<layer>.md`; any other profile writes `<date>-<s>-<layer>-<profile>.md`, so a probe never overwrites the day's full report.
  - `benchctl report --profile P` keeps only runs whose meta.profile is P, and errors (exit 2) if none is left. bench.sh passes it.
  - `median_runs` gives each run an `excludedWhy`: `stop` for any stopReason outside completed|slo|load-generator (interrupted, k6-error), `no-data` for a step 1 without data. A missing stopReason still counts, for older raws.
  - The median runs over the counted runs only, with `median.runs` and `median.excluded`. Task 4's rule stays: any failed correctness among the merged runs means no median (`reason: correctness`). No counted run gives `reason: none-counted`.
  - Report text:
    - section 1: "k/n lần chạy không được tính vào trung vị (...)";
    - section 7: rows marked "(không tính vào trung vị)" and the note "Lần chạy bị ngắt, k6 thoát lỗi hoặc có bậc 1 không đủ số liệu được liệt kê nhưng không tính vào trung vị.";
    - S2: a "Lý do dừng" column, and the median uses counted runs whose correctness passed.
- I3:
  - An S2 run waits only for sales that opened before k6 ended (`starts_at <= to_timestamp(k6_end)`), and waits up to max(60 s, the last such sale's end + 15 s).
  - A sale that is not `ENDED` or opened after k6 stopped gets one `sale_<w>_skipped` check, ok, with the detail "chưa mở hoặc chưa kết thúc trước khi k6 dừng (...), không kiểm tra". Its three per-sale checks are not run.
  - If k6 stopped before writing sales.json on a non-completed run, `sales_recorded` is ok with a "không kiểm tra được" detail; on a completed run it still fails.
  - I chose "record as ok with a detail" and documented it in the README.
- I4: a note in troubleshooting.md (Benchmark section): a failed run deliberately removes the day's number; run the replacement batch with a new `BENCH_OUT`, or accept it; never delete the failed raw file.
- M1: `stop_k6` sends SIGINT once per run (`k6_signalled`). A missing summary.json makes `checkouts_match_k6` ok with "không kiểm tra được: k6 không ghi summary.json".
- M2: before `collect`, bench.sh sleeps until k6_end + 15 s has passed, the same delay judge uses.
- M3: k6 exiting non-zero without a stop reason records `stopReason: "k6-error"`, labelled "k6 thoát lỗi", which is left out of the median.
- M4: a run whose step 1 is no-data is not counted and is not "dưới mức bắt đầu":
  - section 7: "không đủ số liệu (không tính vào trung vị)";
  - section 1, when no run counts: "không có con số: không lần chạy nào được tính (...)";
  - summary block `noCountedRuns`; render_summary: "không có con số (không lần chạy nào được tính ...)".
- M6: a signal during the idle wait or prepare.sh breaks the run loop. With no run measured in this call it prints `BENCH INTERRUPTED: no run measured` and exits 130. If earlier runs of a `--runs N` call were measured, it still renders the report and prints `BENCH INTERRUPTED: <report>`.

Verification:
- Unit tests: `PYTHONDONTWRITEBYTECODE=1 python3 -m unittest discover -s scripts/bench/tests`: `Ran 49 tests ... OK`. With the old benchctl.py and the new tests: `FAILED (failures=4, errors=4)`.
  - New tests: test_medianRuns_interruptedAndTwoCompleted_countsOnlyCompleted, test_medianRuns_k6Error_isNotCounted, test_medianRuns_interruptedWithFailedCorrectness_stillHasNoMedian, test_medianRuns_onlyInterrupted_hasNoMedian, test_medianRuns_stepOneNoData_isNotCountedNorBelowStart, test_renderReport_probeAndFullSameDay_reportsOnlyTheProfile, test_renderReport_interruptedAndTwoCompleted_listsAllButCountsTwo, test_renderReport_stepOneNoData_saysNotEnoughData.
- `bash -n` OK; shellcheck v0.12.0 `-x scripts/bench/bench.sh scripts/bench/prepare.sh`: exit 0.
- Simulated:
  - `--profile scout` gives "BENCH FAILED: usage: ... (no profile s1.scout in scripts/bench/profiles.json)", exit 2. `--profile 'a b'` gives "(bad profile name 'a b')", exit 2.
  - M6: BENCH_LOAD_MAX=0 keeps the idle wait going, then SIGINT. Signal to bash only, and to the process group, both print:
    ```
    Waiting for the machine to be idle: load 0.54, max 0
    Interrupted: stopping k6, keeping what was measured
    BENCH INTERRUPTED: no run measured
    EXIT=130
    ```
  - I3 SQL on a throwaway postgres:18-alpine with a flash_sales table: `status || ' ' || (starts_at <= to_timestamp(1500))` gives `ENDED true` / `SCHEDULED false` / `ENDED false` (opened after the stop). The wait query gives max ends_at 1045, and 0 sales not ended among those opened.
  - `benchctl report --profile probe` over 3 probe raws (one interrupted) plus 1 full raw: 3 rows, r1 "10 (không tính vào trung vị)", "**Trung vị** (2 lần)", the note line, section 1 "1/3 lần chạy không được tính vào trung vị". `--profile full` over probe-only raws: "benchctl report: no raw file of profile full", rc 2.
- Not verified live: a real interrupted S2 run, the single-SIGINT guard against a real k6, and the M2 sleep. These need the cluster.

## Fix round 3 (scoped re-review of e1def51: I3 partial, N1, N2, N3)

Commit: 58cc189 fix(bench): a stopped S2 run checks only sales that had ended, a completed one fails an unended sale
(bench.sh, benchctl.py, test_benchctl.py, s2-flash-sale.js, README.md). No cluster was available; nothing was run live.

Changes:
- I3: bench.sh `correctness` uses a predicate `checked`:
  - `true` for a completed run;
  - `ends_at <= to_timestamp(k6_end)` for any other stop (interrupted, slo n/a for S2, k6-error).
  - Both the wait (max ends_at, count of sales not ENDED) and the per-sale check use it, so a stopped run neither waits for nor checks a sale still open when k6 stopped.
- N2: the per-sale state is read as `status in_scope`.
  - No answer (query failed or no row): `sale_<w>_ended` **fails**, "không đọc được trạng thái".
  - `in_scope=false`, which can only happen on a stopped run: `sale_<w>_skipped`, ok, "chưa kết thúc trước khi k6 dừng (...)".
  - Status not ENDED (a completed run, or a stopped run's sale that should have ended): `sale_<w>_ended` **fails**, "vẫn <status> sau khi chờ, lẽ ra đã ENDED".
  - Otherwise the three per-sale checks run as before.
- N1: in the below-start branch, `_representative` prefers a run without capacity whose `excludedWhy` is None. It falls back to any run without capacity, then to raws[0].
- N3: the s2-flash-sale.js comment now says `buy_now_429 count==0` can fail (k6 exit 99, recorded as k6-error); only the per-wave thresholds are always true. Behaviour is unchanged.
- README: the S2 sentence now matches the code. A stopped run checks only sales ended before k6 stopped; others are `sale_<đợt>_skipped` (ok) and are not waited for. A completed run checks all sales, and an unended sale or an unreadable state fails `sale_<đợt>_ended`.

Verification:
- `PYTHONDONTWRITEBYTECODE=1 python3 -m unittest discover -s scripts/bench/tests`: `Ran 50 tests ... OK`. New test: test_renderReport_noDataRunAndCountedBelowStart_representsTheCountedRun (r1 no-data at step 1, r2 fails step 1, so the representative is r2 and the report says "lần chạy `run2`"). With the previous benchctl.py: `FAILED (failures=1)`, exactly that test.
- `bash -n` OK; shellcheck v0.12.0 `-x scripts/bench/bench.sh scripts/bench/prepare.sh`: exit 0.
- Throwaway postgres:18-alpine. The table has done (ENDED, ends 1045), open (OPEN, ends 1600), later (SCHEDULED, 2000–2045) and stuck (OPEN, ends 1100); "missing" is an id with no row. The decision logic is the same as in bench.sh.
  ```
  == checked: true                               (completed run)
  wait max end: 2045  not ended: 3
    done -> 'ENDED true' -> checked
    open -> 'OPEN true' -> sale_ended FAIL (OPEN)
    later -> 'SCHEDULED true' -> sale_ended FAIL (SCHEDULED)
    stuck -> 'OPEN true' -> sale_ended FAIL (OPEN)
    missing -> '' -> sale_ended FAIL (no state)
  == checked: ends_at <= to_timestamp(1500)      (run stopped at 1500)
  wait max end: 1100  not ended: 1
    done -> 'ENDED true' -> checked
    open -> 'OPEN false' -> skipped ok
    later -> 'SCHEDULED false' -> skipped ok
    stuck -> 'OPEN true' -> sale_ended FAIL (OPEN)
    missing -> '' -> sale_ended FAIL (no state)
  ```
