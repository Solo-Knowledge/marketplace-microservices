#!/usr/bin/env python3
"""Judges benchmark steps, collects the numbers from Prometheus and renders the reports (plan 8b-1, Task 4).

Commands:
  judge   --prom URL --run-id ID --scenario s1 --profile P --start EPOCH --step N
          Prints {"step","vus","verdict","failed","values"} for the hold window of step N. Waits until
          judge_at(window) first, so Prometheus has the last k6 export. Exit 0 on pass or no-data, 3 on fail,
          2 on a usage or Prometheus error.
  collect --prom URL --meta META.json --summary SUMMARY.json --samples SAMPLES.jsonl [--correctness FILE]
          --out RAW.json
          Writes the raw numbers of one run: {"meta","steps","services","series","k6","correctness"}.
  report  RAW.json... --out REPORT.md [--profile P]   one report for one scenario, layer and profile, merging
          the runs. Interrupted runs (any stop other than completed, slo, load-generator), k6 errors and runs whose
          step 1 had no data are listed but left out of the median.
  summary --dir DIR --out DIR/README.md    the summary page, built from the block each report embeds.

Inputs written by bench.sh (Task 6):
  META.json     run_id, scenario (s1|s2), layer, profile, start/end (epoch seconds of the k6 run), commit,
                date, imageTag, nproc, memTotalMiB, load {before, after}, versions {k3d, k3s, k6},
                deployments [{name, kind, replicas, requests {cpu, memory}, limits {cpu, memory}}], hpa [...],
                helmValues, state (state.json), stopReason (completed|slo|load-generator|interrupted|k6-error),
                optional sales (S2: [{wave, saleId, productId, quota, opensAt, endsAt}]) and correctness.
  SAMPLES.jsonl one object per line: {"t", "load1", "k6CpuCores", "k6MemMiB", "monitoringMiB"}.
  correctness   [{name, ok, detail}]; defaults to correctness.json next to META.json.

Only the standard library, so it runs on any machine with Python 3.
"""
import argparse
import collections
import datetime
import glob
import json
import math
import os
import re
import statistics
import sys
import time
import urllib.parse
import urllib.request

HERE = os.path.dirname(os.path.abspath(__file__))
PROFILES = os.path.join(HERE, "profiles.json")

# Prometheus gets k6 exports every 5 s through a collector flushing every 10 s.
JUDGE_DELAY_SECONDS = 15
RANGE_STEP_SECONDS = 15
SERIES_RATE_WINDOW = "30s"

# PromQL, copied from observability/dashboards-k8s/system.json. `$service` becomes a container name,
# `$__rate_interval` the length of the window (`60s`), `$run_id`, `$step`, `$wave` and `$from` the run values.
# The three SLO queries use the window of the step instead of the dashboard's 30m.
SLO_CHECKOUT_NON5XX = (
    '1 - (sum(increase(http_server_requests_seconds_count{service_name="order-service", method="POST", '
    'uri="/api/checkout", status=~"5.."}[$__rate_interval])) or vector(0)) / '
    'sum(increase(http_server_requests_seconds_count{service_name="order-service", method="POST", '
    'uri="/api/checkout"}[$__rate_interval]))')
SLO_CHECKOUT_UNDER_250MS = (
    'sum(increase(http_server_requests_seconds_bucket{service_name="order-service", method="POST", '
    'uri="/api/checkout", le="0.25"}[$__rate_interval])) / '
    'sum(increase(http_server_requests_seconds_count{service_name="order-service", method="POST", '
    'uri="/api/checkout"}[$__rate_interval]))')
SLO_RESERVATION_UNDER_1S = (
    'sum(increase(marketplace_order_reservation_seconds_bucket{le="1"}[$__rate_interval])) / '
    'sum(increase(marketplace_order_reservation_seconds_count[$__rate_interval]))')
# k6 side: every request carries run_id and step; a 4xx/5xx the script did not expect has expected_response="false".
K6_HTTP_ERROR_RATE = (
    '(sum(increase(http_reqs_total{run_id="$run_id", step="$step", expected_response="false"}'
    '[$__rate_interval])) or vector(0)) / '
    'sum(increase(http_reqs_total{run_id="$run_id", step="$step"}[$__rate_interval]))')
# 250 is a bucket bound of k6's default histogram, so this ratio is exact.
K6_BROWSE_UNDER_250MS = (
    'sum(increase(http_req_duration_milliseconds_bucket{run_id="$run_id", step="$step", action="browse", '
    'le="250"}[$__rate_interval])) / '
    'sum(increase(http_req_duration_milliseconds_count{run_id="$run_id", step="$step", action="browse"}'
    '[$__rate_interval]))')
K6_RPS_BY_ACTION = 'sum by (action) (rate(http_reqs_total{run_id="$run_id", step="$step"}[$__rate_interval]))'
K6_RPS_WAVE = 'sum(rate(http_reqs_total{run_id="$run_id", wave="$wave"}[$__rate_interval]))'
CHECKOUT_P95_SECONDS = (
    'histogram_quantile(0.95, sum by (le) (rate(http_server_requests_seconds_bucket{service_name="order-service", '
    'method="POST", uri="/api/checkout"}[$__rate_interval])))')

SERVICES = 'count by (container) (kube_pod_container_status_ready{namespace="marketplace", container!=""})'
# The dashboard shows these per pod; summed here, so with several replicas CPU/limit is the mean of the pods.
SVC_CPU = ('sum(rate(container_cpu_usage_seconds_total{namespace="marketplace", container!="", '
           'container=~"$service", cpu="total"}[$__rate_interval]))')
SVC_CPU_LIMIT = ('avg_over_time(sum(kube_pod_container_resource_limits{namespace="marketplace", container!="", '
                 'container=~"$service", resource="cpu"})[$__rate_interval:15s])')
SVC_THROTTLE = ('sum(rate(container_cpu_cfs_throttled_periods_total{namespace="marketplace", container!="", '
                'container=~"$service"}[$__rate_interval])) / sum(rate(container_cpu_cfs_periods_total'
                '{namespace="marketplace", container!="", container=~"$service"}[$__rate_interval]))')
SVC_MEM = ('max_over_time(sum(container_memory_working_set_bytes{namespace="marketplace", container!="", '
           'container=~"$service"})[$__rate_interval:15s])')
SVC_MEM_LIMIT = ('sum(kube_pod_container_resource_limits{namespace="marketplace", container!="", '
                 'container=~"$service", resource="memory"})')
SVC_INSTANCE = 'instance=~"($service)-[a-z0-9]+-[a-z0-9]+"'
SVC_RPS = 'sum(rate(http_server_requests_seconds_count{%s, uri!~"/actuator.*"}[$__rate_interval]))' % SVC_INSTANCE
SVC_5XX = ('(sum(rate(http_server_requests_seconds_count{%s, uri!~"/actuator.*", status=~"5.."}'
           '[$__rate_interval])) or vector(0)) / sum(rate(http_server_requests_seconds_count{%s, '
           'uri!~"/actuator.*"}[$__rate_interval]))' % (SVC_INSTANCE, SVC_INSTANCE))
SVC_P95_SECONDS = ('histogram_quantile(0.95, sum by (le) (rate(http_server_requests_seconds_bucket{%s, '
                   'uri!~"/actuator.*"}[$__rate_interval])))' % SVC_INSTANCE)
SVC_HIKARI_PENDING = 'avg_over_time(sum(hikaricp_connections_pending{%s})[$__rate_interval:15s])' % SVC_INSTANCE
# `>= 0` drops the NaN a consumer reports for a partition it does not own, which would poison the sum.
SVC_LAG = 'sum(kafka_consumer_fetch_manager_records_lag{%s} >= 0)' % SVC_INSTANCE
SVC_RESTARTS = ('sum(increase(kube_pod_container_status_restarts_total{namespace="marketplace", container!="", '
                'container=~"$service"}[$__rate_interval]))')
SVC_OOM_KILLS = ('count(kube_pod_container_status_last_terminated_reason{namespace="marketplace", '
                 'container=~"$service", reason="OOMKilled"} == 1 and on (pod, container) '
                 '(kube_pod_container_status_last_terminated_timestamp{namespace="marketplace"} >= $from)) '
                 'or vector(0)')
SVC_REPLICAS = ('max_over_time(sum(kube_pod_container_status_ready{namespace="marketplace", container!="", '
                'container=~"$service"})[$__rate_interval:15s])')
HPA_CURRENT = 'kube_horizontalpodautoscaler_status_current_replicas{namespace="marketplace"}'
HPA_DESIRED = 'kube_horizontalpodautoscaler_status_desired_replicas{namespace="marketplace"}'
HPA_INVENTORY_CURRENT = ('max(kube_horizontalpodautoscaler_status_current_replicas{namespace="marketplace", '
                         'horizontalpodautoscaler="inventory"})')
HPA_INVENTORY_DESIRED_MAX = ('max(max_over_time(kube_horizontalpodautoscaler_status_desired_replicas'
                             '{namespace="marketplace", horizontalpodautoscaler="inventory"}[$__rate_interval]))')
HPA_INVENTORY_CURRENT_MAX = ('max(max_over_time(kube_horizontalpodautoscaler_status_current_replicas'
                             '{namespace="marketplace", horizontalpodautoscaler="inventory"}[$__rate_interval]))')
SERIES_VUS = 'sum(vus{run_id="$run_id"})'
SERIES_RPS = 'sum(rate(http_reqs_total{run_id="$run_id"}[$__rate_interval]))'

# The five thresholds of plan 8b-1 (spec 8.3), judged per step. `min` means value >= threshold, `max` value < it.
SLOS = [
    ("checkout_non5xx", SLO_CHECKOUT_NON5XX, "min", 0.995, "checkout không 5xx ≥ 99,5%"),
    ("checkout_under250ms", SLO_CHECKOUT_UNDER_250MS, "min", 0.95, "checkout dưới 250 ms ≥ 95%"),
    ("reservation_under1s", SLO_RESERVATION_UNDER_1S, "min", 0.95, "đơn giữ được hàng trong 1 s ≥ 95%"),
    ("http_error_rate", K6_HTTP_ERROR_RATE, "max", 0.01, "lỗi HTTP chung (phía k6) < 1%"),
    ("browse_under250ms", K6_BROWSE_UNDER_250MS, "min", 0.95, "xem dưới 250 ms ≥ 95% (phía k6)"),
]
SLO_TEXT = "; ".join(slo[4] for slo in SLOS)
ACTIONS = ["browse", "cart", "buy", "buy_poll"]
ACTION_NAMES = {"browse": "xem", "cart": "giỏ", "buy": "mua", "buy_poll": "chờ đơn"}
STOP_REASONS = {"completed": "chạy hết profile", "slo": "một bậc vỡ ngưỡng",
                "load-generator": "máy bắn tải dùng quá 2 nhân", "interrupted": "bị ngắt giữa chừng",
                "k6-error": "k6 thoát lỗi"}
# Only these stops ran the staircase as designed; any other run is listed but left out of the median.
SCORED_STOPS = ("completed", "slo", "load-generator")
EXCLUDED_TEXT = ("Lần chạy bị ngắt, k6 thoát lỗi hoặc có bậc 1 không đủ số liệu được liệt kê nhưng không tính vào "
                 "trung vị.")
BEHAVIOUR = ("70% xem (danh sách, chi tiết một sản phẩm), 20% giỏ (thêm, xem giỏ), 10% mua (checkout, chờ "
             "`RESERVED`, thanh toán, chờ `PAID`, xem đơn); nghỉ ngẫu nhiên 1–3 s; mỗi VU là một người mua "
             "riêng; mọi người mua đều thanh toán")
REPORT_BLOCK = re.compile(r"<!-- bench-summary: (\{.*?\}) -->", re.S)

Window = collections.namedtuple("Window", "step vus ramp_start start end")
Window.__doc__ = "One step of S1: ramp from ramp_start, then the scored hold from start to end (epoch seconds)."


# ---------------------------------------------------------------------------------------------------------------
# Pure logic

def step_windows(profile, start):
    """Step 0 is the warm-up (ramp, then warmupSeconds); step n >= 1 ramps then holds, like s1-mixed-journey.js."""
    ramp, hold = profile["rampSeconds"], profile["holdSeconds"]
    t = float(start)
    windows = [Window(0, profile["warmupVus"], t, t + ramp, t + ramp + profile["warmupSeconds"])]
    t += ramp + profile["warmupSeconds"]
    for n in range(1, profile["steps"] + 1):
        windows.append(Window(n, profile["startVus"] + (n - 1) * profile["stepVus"], t, t + ramp, t + ramp + hold))
        t += ramp + hold
    return windows


def judge_at(window):
    return window.end + JUDGE_DELAY_SECONDS


def verdict(values):
    """("pass"|"fail"|"no-data", failed keys). A threshold without samples (None) is not a failure."""
    failed, seen = [], False
    for key, _, kind, threshold, _ in SLOS:
        value = values.get(key)
        if value is None:
            continue
        seen = True
        if (kind == "min" and value < threshold) or (kind == "max" and value >= threshold):
            failed.append(key)
    if not seen:
        return "no-data", []
    return ("fail" if failed else "pass"), failed


def capacity(steps):
    """The last step that passed with every step before it passing; None when step 1 did not pass.

    The warm-up is not scored, and an unfinished step (k6 stopped during its hold) ends the search."""
    best = None
    for s in sorted(steps, key=lambda s: s["step"]):
        if s["step"] == 0:
            continue
        if not s.get("finished", True) or s.get("verdict") != "pass":
            break
        best = s
    if best is None:
        return None
    return {"step": best["step"], "vus": best["vus"], "rps_total": best.get("rps_total"),
            "rps": dict(best.get("rps") or {})}


def _service_step(service, step):
    for entry in service.get("steps", []):
        if entry.get("step") == step:
            return entry
    return None


def _is_number(x):
    return isinstance(x, (int, float)) and not isinstance(x, bool)


def bottleneck_candidates(services, step):
    """Services that look saturated at `step`, ordered by rule then by how far past the threshold they are.

    Rules: 1 mean CPU >= 90% of limits.cpu; 2 CFS throttling >= 25%; 3 mean HikariCP pending > 1; 4 consumer lag
    at the end > 100 and above the start; 5 infrastructure without a limit: mean CPU >= 1 core and >= 1.5x the
    step before. Each service appears once, under the first rule it meets. An empty list means undetermined."""
    candidates = []
    for name, service in services.items():
        s = _service_step(service, step)
        if not s:
            continue
        cpu, limit = s.get("cpuCores"), s.get("cpuLimitCores")
        found = None
        if _is_number(cpu) and _is_number(limit) and limit > 0 and cpu / limit >= 0.9:
            found = (1, cpu / limit / 0.9, cpu / limit,
                     "CPU trung bình %s nhân = %s của limit (%s nhân)" % (num(cpu, 2), pct(cpu / limit, 0),
                                                                          num(limit, 2)))
        elif _is_number(s.get("throttle")) and s["throttle"] >= 0.25:
            found = (2, s["throttle"] / 0.25, s["throttle"], "CPU bị throttle %s số chu kỳ" % pct(s["throttle"], 0))
        elif _is_number(s.get("hikariPending")) and s["hikariPending"] > 1:
            found = (3, s["hikariPending"], s["hikariPending"],
                     "HikariCP trung bình %s kết nối đang chờ" % num(s["hikariPending"], 1))
        elif (_is_number(s.get("lagEnd")) and s["lagEnd"] > 100
              and (not _is_number(s.get("lagStart")) or s["lagEnd"] > s["lagStart"])):
            found = (4, s["lagEnd"] / 100, s["lagEnd"],
                     "consumer lag tăng từ %s lên %s message" % (num(s.get("lagStart"), 0), num(s["lagEnd"], 0)))
        elif not _is_number(limit) and _is_number(cpu) and cpu >= 1.0:
            before = _service_step(service, step - 1) or {}
            previous = before.get("cpuCores")
            if _is_number(previous) and cpu >= 1.5 * previous:
                found = (5, cpu, cpu, "hạ tầng không có limit: CPU trung bình %s nhân, bậc trước %s nhân"
                         % (num(cpu, 2), num(previous, 2)))
        if found:
            rule, excess, value, reason = found
            candidates.append({"service": name, "rule": rule, "value": value, "excess": excess, "reason": reason})
    candidates.sort(key=lambda c: (c["rule"], -c["excess"]))
    return candidates


def correctness_ok(raw):
    """True only when there were checks and all passed; a run without checks gets no capacity number either."""
    return (raw.get("correctness") or {}).get("ok") is True


def run_capacity(raw):
    return capacity(raw.get("steps") or []) if correctness_ok(raw) else None


def _median(values):
    values = [v for v in values if _is_number(v)]
    return statistics.median(values) if values else None


def _excluded_why(raw):
    """Why a run is left out of the median: "stop" (interrupted, k6 error...), "no-data" (step 1 had no samples)."""
    stop = (raw.get("meta") or {}).get("stopReason")
    if stop is not None and stop not in SCORED_STOPS:
        return "stop"
    first = next((s for s in raw.get("steps") or [] if s.get("step") == 1), None)
    if first and first.get("finished", True) and first.get("verdict") == "no-data":
        return "no-data"
    return None


def median_runs(raws):
    """Capacity of each run and the median over the counted runs (an even count averages the middle two).

    A run that was interrupted, whose k6 failed, or whose step 1 had no data is listed but not counted. A counted
    run that broke at step 1 is below the starting level, ranked under every number, so a median that lands on it
    (or between it and a number) is "below the starting level" too. A run whose correctness failed has no number,
    and then the report has no median at all: a capacity is never published past a wrong result."""
    runs = []
    for raw in raws:
        cap = run_capacity(raw)
        p95 = {}
        if cap:
            for s in raw.get("steps", []):
                if s["step"] == cap["step"]:
                    p95 = dict(s.get("p95") or {})
        runs.append({"run_id": (raw.get("meta") or {}).get("run_id"), "capacity": cap, "p95": p95,
                     "correctnessOk": correctness_ok(raw), "stopReason": (raw.get("meta") or {}).get("stopReason"),
                     "excludedWhy": _excluded_why(raw)})
    if not runs or not all(r["correctnessOk"] for r in runs):
        return {"runs": runs, "median": None, "reason": "correctness"}
    counted = [r for r in runs if r["excludedWhy"] is None]
    if not counted:
        return {"runs": runs, "median": None, "reason": "none-counted"}

    def middle(values):
        value = statistics.median(values)
        return value if math.isfinite(value) else None

    def number(x, missing):
        return x if _is_number(x) else missing

    # Below the start: lowest load and throughput, worst latency.
    low, high = -math.inf, math.inf
    vus = middle([r["capacity"]["vus"] if r["capacity"] else low for r in counted])
    actions = sorted({a for r in counted for a in r["p95"]})
    median = {"vus": vus, "belowStart": vus is None, "runs": len(counted), "excluded": len(runs) - len(counted),
              "rps_total": None, "p95": {}}
    if vus is not None:
        median["rps_total"] = middle([number(r["capacity"]["rps_total"], low) if r["capacity"] else low
                                      for r in counted])
        median["p95"] = {a: middle([number(r["p95"].get(a), high) for r in counted]) for a in actions}
    return {"runs": runs, "median": median, "reason": None}


# ---------------------------------------------------------------------------------------------------------------
# Formatting (Vietnamese decimal comma in text, dot in charts)

def num(x, digits=1):
    if not _is_number(x) or (isinstance(x, float) and not math.isfinite(x)):
        return "—"
    text = ("%.*f" % (digits, x)).rstrip("0").rstrip(".") if digits else "%.0f" % x
    return text.replace(".", ",")


def pct(x, digits=1):
    return "—" if not _is_number(x) else num(x * 100, digits) + "%"


def slo_cell(x):
    return "không có mẫu" if x is None else pct(x, 1)


def chart_num(x):
    if not _is_number(x):
        return "0"
    return str(int(x)) if float(x).is_integer() else ("%.1f" % x)


def utc(t):
    if not _is_number(t):
        return "—"
    return datetime.datetime.fromtimestamp(t, datetime.timezone.utc).strftime("%Y-%m-%d %H:%M:%S UTC")


def mib(b):
    return None if not _is_number(b) else b / 1024 / 1024


# ---------------------------------------------------------------------------------------------------------------
# Report

def _scored(raw):
    return [s for s in raw.get("steps", []) if s["step"] >= 1 and s.get("finished", True)]


def _first_failed(raw):
    for s in _scored(raw):
        if s.get("verdict") == "fail":
            return s
    return None


def _representative(raws, med):
    """The run shown in sections 3 to 5: the one whose capacity is closest to the median."""
    if med["median"] is None or med["median"]["belowStart"]:
        # Prefer a counted run: an excluded one (interrupted, no data) must not stand for the report.
        return next((r for r, run in zip(raws, med["runs"]) if not run["capacity"] and run["excludedWhy"] is None),
                    next((r for r, run in zip(raws, med["runs"]) if not run["capacity"]), raws[0]))
    target = med["median"]["vus"]
    best = min((r for r, run in zip(raws, med["runs"]) if run["capacity"] and run["excludedWhy"] is None),
               key=lambda r: abs(run_capacity(r)["vus"] - target))
    return best


def _bottleneck_step(raw):
    failed = _first_failed(raw)
    if failed:
        return failed["step"]
    cap = capacity(raw.get("steps") or [])
    if cap:
        return cap["step"]
    scored = _scored(raw)
    return scored[-1]["step"] if scored else None


def _candidates_text(raw, step):
    if step is None:
        return ["- Ứng viên chỗ nghẽn: **chưa xác định được** (không có bậc nào được chấm)."]
    found = bottleneck_candidates(raw.get("services") or {}, step)
    if not found:
        return ["- Ứng viên chỗ nghẽn ở bậc %d: **chưa xác định được** (không service nào thoả luật nào)." % step]
    lines = ["- Ứng viên chỗ nghẽn ở bậc %d (theo thứ tự luật, rồi mức vượt ngưỡng):" % step]
    for c in found:
        lines.append("  - `%s`: %s (luật %d)." % (c["service"], c["reason"], c["rule"]))
    return lines


def _section_conclusion_s1(raws, med, rep):
    lines = ["## 1. Kết luận", ""]
    failed_runs = [r for r in med["runs"] if not r["correctnessOk"]]
    m = med["median"]
    if failed_runs:
        lines.append("- **Kiểm tra độ đúng thất bại ở %d/%d lần chạy** (phần 6). Sức chịu tải: **không có con số** "
                     "cho report này, kể cả trung vị của những lần còn lại." % (len(failed_runs), len(raws)))
    elif med.get("reason") == "none-counted":
        lines.append("- Sức chịu tải: **không có con số**: không lần chạy nào được tính (bị ngắt, k6 thoát lỗi hoặc "
                     "bậc 1 không đủ số liệu; phần 7).")
    elif m and not m["belowStart"]:
        rep_rps = (run_capacity(rep) or {}).get("rps", {})
        rps = "; ".join("%s %s" % (ACTION_NAMES.get(a, a), num(rep_rps[a], 1)) for a in ACTIONS if a in rep_rps)
        lines.append("- **Sức chịu tải: %s VU đồng thời**, RPS tổng %s (trung vị của %d lần chạy; RPS từng hành "
                     "động ở lần chạy tiêu biểu: %s). Chỉ đúng với tỉ lệ hành vi, máy, commit, replica, limit và "
                     "ngưỡng SLO ở phần 2." % (num(m["vus"], 1), num(m["rps_total"], 1), m["runs"], rps or "—"))
    else:
        counted = [r for r in med["runs"] if r["excludedWhy"] is None]
        below = sum(1 for r in counted if not r["capacity"])
        first = next((s for s in rep.get("steps", []) if s["step"] == 1), None)
        lines.append("- Sức chịu tải: **dưới mức bắt đầu** (bậc 1, %s VU, không đạt ở %d/%d lần chạy được tính; "
                     "trung vị rơi vào mức này)." % (num((first or {}).get("vus"), 0), below, len(counted)))
    if m and m.get("excluded"):
        lines.append("- %d/%d lần chạy không được tính vào trung vị (bị ngắt, k6 thoát lỗi hoặc bậc 1 không đủ số "
                     "liệu; phần 7)." % (m["excluded"], len(raws)))
    failed = _first_failed(rep)
    if failed:
        detail = ", ".join("`%s` = %s" % (k, pct((failed.get("values") or {}).get(k), 1)) for k in failed["failed"])
        lines.append("- Ngưỡng vỡ đầu tiên: bậc %d (%s VU): %s." % (failed["step"], num(failed["vus"], 0), detail))
    else:
        lines.append("- Không bậc nào vỡ ngưỡng: sức chịu tải có thể cao hơn bậc cuối của profile.")
    for s in rep.get("steps", []):
        if s["step"] >= 1 and not s.get("finished", True):
            lines.append("- Bậc %d dở dang (k6 dừng trước khi hết cửa sổ giữ), không được chấm." % s["step"])
    stop = (rep.get("meta") or {}).get("stopReason")
    if stop == "load-generator":
        lines.append("- **Máy bắn tải có thể là chỗ nghẽn**: k6 dùng quá 2 nhân trong một bậc.")
    lines += _candidates_text(rep, _bottleneck_step(rep))
    lines += ["- Ứng viên chỉ là đề xuất của script theo luật đơn giản; kết luận chỗ nghẽn do journal đưa ra kèm "
              "bằng chứng (trace, dashboard).", ""]
    return lines


def _section_conclusion_s2(raws, rep):
    lines = ["## 1. Kết luận", ""]
    bad = [r for r in raws if not correctness_ok(r)]
    if bad:
        lines.append("- **Kiểm tra độ đúng thất bại ở %d/%d lần chạy** (phần 6)." % (len(bad), len(raws)))
    else:
        lines.append("- Độ đúng: mọi kiểm tra đạt ở cả %d lần chạy (đúng số suất, không bán vượt)." % len(raws))
    hpa = rep.get("hpa") or {}
    if hpa.get("firstAbove1"):
        lines.append("- **HPA scale Inventory**: lên quá 1 replica sau %s s kể từ lúc đợt đầu mở, tối đa %s "
                     "replica." % (num(hpa.get("secondsToScale"), 0), num(hpa.get("maxCurrent"), 0)))
    else:
        lines.append("- **HPA không scale Inventory** trong lần chạy tiêu biểu.")
    waves = rep.get("waves") or []
    lines += _candidates_text(rep, waves[-1]["wave"] if waves else None)
    lines += ["- Ứng viên chỉ là đề xuất của script; kết luận do journal đưa ra kèm bằng chứng.", ""]
    return lines


def _resources_table(meta):
    deployments = meta.get("deployments") or []
    if not deployments:
        return ["`requests`/`limits`: không ghi trong meta."]
    lines = ["| Service | Loại | Replica | requests CPU | requests RAM | limits CPU | limits RAM |",
             "|---|---|---|---|---|---|---|"]
    for d in deployments:
        req, lim = d.get("requests") or {}, d.get("limits") or {}
        lines.append("| %s | %s | %s | %s | %s | %s | %s |" % (
            d.get("name"), d.get("kind", "—"), d.get("replicas", "—"), req.get("cpu", "—"), req.get("memory", "—"),
            lim.get("cpu", "không đặt"), lim.get("memory", "không đặt")))
    return lines


def _profile_text(meta):
    p = meta.get("profileParams") or {}
    if meta.get("scenario") == "s2":
        return ("profile `%s`: đợt %s người mua, %s suất mỗi đợt, đợt sale %s s, nghỉ %s s giữa hai đợt, người thua "
                "thử lại mỗi %s s" % (meta.get("profile"), p.get("waves"), p.get("quota"), p.get("saleSeconds"),
                                      p.get("gapSeconds"), p.get("retryEverySeconds")))
    return ("profile `%s`: khởi động %s VU trong %s s; bậc 1 có %s VU, mỗi bậc thêm %s VU, tăng trong %s s rồi giữ "
            "%s s (cửa sổ giữ là cửa sổ chấm), tối đa %s bậc" % (
                meta.get("profile"), p.get("warmupVus"), p.get("warmupSeconds"), p.get("startVus"), p.get("stepVus"),
                p.get("rampSeconds"), p.get("holdSeconds"), p.get("steps")))


def _section_conditions(raws):
    meta = raws[0].get("meta") or {}
    versions = meta.get("versions") or {}
    lines = ["## 2. Điều kiện", "",
             "| Lần chạy | Commit | Ngày | Load trước | Load trong (tb / max) | Load sau | k6 CPU tb / max (nhân) "
             "| k6 RAM max (MiB) | RAM `monitoring` tb / max (MiB) | Lý do dừng |",
             "|---|---|---|---|---|---|---|---|---|---|"]
    for raw in raws:
        m = raw.get("meta") or {}
        measured, load = m.get("measured") or {}, m.get("load") or {}
        l1, cpu = measured.get("load1") or {}, measured.get("k6Cpu") or {}
        mem, mon = measured.get("k6MemMiB") or {}, measured.get("monitoringMiB") or {}
        lines.append("| %s | %s | %s | %s | %s / %s | %s | %s / %s | %s | %s / %s | %s |" % (
            m.get("run_id"), m.get("commit", "—"), m.get("date", "—"), load.get("before", "—"),
            num(l1.get("avg"), 2), num(l1.get("max"), 2), load.get("after", "—"), num(cpu.get("avg"), 2),
            num(cpu.get("max"), 2), num(mem.get("max"), 0), num(mon.get("avg"), 0), num(mon.get("max"), 0),
            STOP_REASONS.get(m.get("stopReason"), m.get("stopReason") or "—")))
    lines += [
        "",
        "- Kịch bản `%s`, lớp `%s`, %s." % (meta.get("scenario"), meta.get("layer"), _profile_text(meta)),
        "- Máy: %s nhân, %s MiB RAM. k3d, monitor và k6 chạy chung máy này: con số chỉ đúng trên máy này, và k6 lấy "
        "một phần CPU của hệ thống được đo." % (meta.get("nproc", "—"), meta.get("memTotalMiB", "—")),
        "- Phiên bản: k3d %s, k3s %s, k6 %s; image `%s`." % (
            versions.get("k3d", "—"), versions.get("k3s", "—"), versions.get("k6", "—"), meta.get("imageTag", "—")),
        "- Replica và `requests`/`limits` (lần chạy đầu):", ""]
    lines += _resources_table(meta)
    hpa = meta.get("hpa") or []
    lines += ["", "- HPA: %s." % (", ".join(json.dumps(h, ensure_ascii=False) for h in hpa) if hpa else "tắt"),
              "- RAM thật của namespace `monitoring` và CPU/RAM của container k6: bảng trên (lấy mẫu mỗi 5 s)."]
    if meta.get("scenario") == "s2":
        lines.append("- Hành vi: mỗi đợt, người mua bấm \"Mua ngay\" trong khoảng 1 s sau khi sale mở; người thua thử "
                     "lại mỗi giây; mọi người thắng đều trả tiền.")
    else:
        lines.append("- Tỉ lệ hành vi: %s." % BEHAVIOUR)
    lines += [
        "- Rate limit của gateway vẫn bật (5 request/s, burst 10, theo người dùng); mọi request mang token. Token "
        "lấy trước khi đo qua client Keycloak `marketplace-bench` (access token 14400 s); đăng nhập không được đo.",
        "- Ngưỡng SLO, tính riêng trong cửa sổ giữ của từng bậc: %s." % SLO_TEXT,
        "- Trạng thái ban đầu: cài lại release `marketplace`, xoá mọi PVC; `state.json`: `%s`." % json.dumps(
            meta.get("state") or {}, ensure_ascii=False, sort_keys=True),
        "- Lệch so với Compose: order và inventory 512Mi RAM; `TRACING_SAMPLING` 0.1; CPU app requests/limits như "
        "bảng trên; hạ tầng không đặt CPU limit và không được scale. Kafka có 3 partition, nên consumer không nhanh "
        "thêm khi có hơn 3 replica.", ""]
    return lines


def _section_steps(rep):
    lines = ["## 3. Theo bậc", "",
             "p95 từng hành động lấy từ `--summary-export` của k6 (cả lúc tăng và lúc giữ của bậc); RPS, tỉ lệ lỗi "
             "và SLO tính trong cửa sổ giữ, từ Prometheus. p95 checkout lấy phía server (order-service).", "",
             "| Bậc | VU | Kết quả | RPS tổng | RPS xem / giỏ / mua / chờ đơn | p95 xem / giỏ / mua (ms) "
             "| p95 checkout (ms) | Lỗi HTTP | Checkout không 5xx | Checkout < 250 ms | Giữ hàng < 1 s "
             "| Xem < 250 ms |",
             "|---|---|---|---|---|---|---|---|---|---|---|---|"]
    names = {"pass": "đạt", "fail": "vỡ", "no-data": "không đủ số liệu", "warmup": "khởi động (không chấm)",
             "unfinished": "dở dang (không chấm)"}
    for s in rep.get("steps", []):
        state = names.get(s.get("verdict"), s.get("verdict") or "—")
        if s["step"] >= 1 and not s.get("finished", True):
            state = names["unfinished"]
        if s.get("verdict") == "fail":
            state += ": " + ", ".join("`%s`" % f for f in s.get("failed", []))
        values, rps, p95 = s.get("values") or {}, s.get("rps") or {}, s.get("p95") or {}
        lines.append("| %d | %s | %s | %s | %s | %s | %s | %s | %s | %s | %s | %s |" % (
            s["step"], num(s.get("vus"), 0), state, num(s.get("rps_total"), 1),
            " / ".join(num(rps.get(a), 1) for a in ACTIONS), " / ".join(num(p95.get(a), 1) for a in ACTIONS[:3]),
            num(s.get("checkoutP95Ms"), 0), pct(values.get("http_error_rate"), 2),
            slo_cell(values.get("checkout_non5xx")), slo_cell(values.get("checkout_under250ms")),
            slo_cell(values.get("reservation_under1s")), slo_cell(values.get("browse_under250ms"))))
    lines += ["", "\"không có mẫu\": bậc không có request nào cho SLO đó (ví dụ không có checkout); không tính là vỡ.",
              ""]
    return lines


def _section_waves(rep):
    p = (rep.get("meta") or {}).get("profileParams") or {}
    lines = ["## 3. Theo đợt sale", "",
             "S2 khác K2 ở những điểm sau: số người mua theo đợt (%s thay vì một đợt), quota %s suất mỗi đợt, nhiều "
             "đợt nối nhau (nghỉ %s s giữa hai đợt), mọi người thắng đều trả tiền, người thua thử lại mỗi %s s suốt "
             "đợt." % (p.get("waves"), p.get("quota"), p.get("gapSeconds"), p.get("retryEverySeconds")), "",
             "| Đợt | Người mua | Mở | Request/s | p95 người thắng (ms) | p95 người thua (ms) | HPA `desired` max "
             "| HPA `current` max |",
             "|---|---|---|---|---|---|---|---|"]
    for w in rep.get("waves") or []:
        lines.append("| %s | %s | %s | %s | %s | %s | %s | %s |" % (
            w.get("wave"), num(w.get("buyers"), 0), utc(w.get("start")), num(w.get("rps"), 1),
            num(w.get("p95Winner"), 0), num(w.get("p95Loser"), 0), num(w.get("hpaDesiredMax"), 0),
            num(w.get("hpaCurrentMax"), 0)))
    hpa = rep.get("hpa") or {}
    lines += ["", "Mốc HPA lần đầu lên quá 1 replica: %s." % (
        utc(hpa["firstAbove1"]) + " (%s s sau khi đợt đầu mở)" % num(hpa.get("secondsToScale"), 0)
        if hpa.get("firstAbove1") else "không có"), ""]
    return lines


def _service_table(services, step):
    lines = ["| Service | RPS nhận | p95 (ms) | 5xx | CPU tb / limit (nhân) | Throttle | RAM max / limit (MiB) "
             "| HikariCP chờ | Lag đầu → cuối | Restart / OOM | Replica |",
             "|---|---|---|---|---|---|---|---|---|---|---|"]
    for name in sorted(services):
        s = _service_step(services[name], step)
        if not s:
            continue
        lines.append("| %s | %s | %s | %s | %s / %s | %s | %s / %s | %s | %s → %s | %s / %s | %s |" % (
            name, num(s.get("rps"), 1), num(s.get("p95Ms"), 0), pct(s.get("err5xx"), 2), num(s.get("cpuCores"), 2),
            num(s.get("cpuLimitCores"), 2) if _is_number(s.get("cpuLimitCores")) else "không đặt",
            pct(s.get("throttle"), 0), num(mib(s.get("memBytes")), 0),
            num(mib(s.get("memLimitBytes")), 0) if _is_number(s.get("memLimitBytes")) else "không đặt",
            num(s.get("hikariPending"), 1), num(s.get("lagStart"), 0), num(s.get("lagEnd"), 0),
            num(s.get("restarts"), 0), num(s.get("oomKills"), 0), num(s.get("replicas"), 0)))
    return lines


def _section_services(rep):
    lines = ["## 4. Theo service", ""]
    services = rep.get("services") or {}
    targets = []
    if (rep.get("meta") or {}).get("scenario") == "s2":
        waves = rep.get("waves") or []
        if waves:
            targets.append(("đợt cuối (%s)" % waves[-1]["wave"], waves[-1]["wave"]))
    else:
        cap = capacity(rep.get("steps") or [])
        if cap:
            targets.append(("bậc cuối còn đạt (bậc %d, %s VU)" % (cap["step"], num(cap["vus"], 0)), cap["step"]))
        failed = _first_failed(rep)
        if failed:
            targets.append(("bậc đầu tiên vỡ (bậc %d, %s VU)" % (failed["step"], num(failed["vus"], 0)),
                            failed["step"]))
    if not targets or not services:
        return lines + ["Không có bậc nào để so.", ""]
    for title, step in targets:
        lines += ["### " + title[0].upper() + title[1:], ""] + _service_table(services, step) + [""]
    lines += ["CPU là trung bình trong cửa sổ giữ; RAM là mức cao nhất; lag đo ở đầu và cuối cửa sổ giữ.", ""]
    return lines


def _xychart(title, x_title, labels, y_title, lines_or_bars):
    out = ["```mermaid", "xychart-beta", '    title "%s"' % title,
           '    x-axis "%s" [%s]' % (x_title, ", ".join('"%s"' % l for l in labels)), '    y-axis "%s"' % y_title]
    for kind, values in lines_or_bars:
        out.append("    %s [%s]" % (kind, ", ".join(chart_num(v) for v in values)))
    return out + ["```", ""]


def _section_charts(rep):
    lines = ["## 5. Biểu đồ", ""]
    services = rep.get("services") or {}
    if (rep.get("meta") or {}).get("scenario") == "s2":
        points = rep.get("waves") or []
        labels = [str(w["wave"]) for w in points]
        lines += _xychart("Người mua theo đợt", "Đợt", labels, "Người mua", [("bar", [w.get("buyers") for w in points])])
        lines += _xychart("Request/s theo đợt", "Đợt", labels, "request/s", [("line", [w.get("rps") for w in points])])
        lines += _xychart("p95 người thắng theo đợt (ms)", "Đợt", labels, "ms",
                          [("line", [w.get("p95Winner") for w in points])])
        steps = [w["wave"] for w in points]
        unit = "đợt"
    else:
        points = _scored(rep)
        labels = [str(s["step"]) for s in points]
        lines += _xychart("VU theo bậc", "Bậc", labels, "VU", [("bar", [s.get("vus") for s in points])])
        lines += _xychart("RPS tổng theo bậc", "Bậc", labels, "request/s",
                          [("line", [s.get("rps_total") for s in points])])
        lines += _xychart("p95 checkout theo bậc (ms, phía server), vạch SLO 250 ms", "Bậc", labels, "ms",
                          [("line", [s.get("checkoutP95Ms") for s in points]), ("line", [250] * len(points))])
        steps = [s["step"] for s in points]
        unit = "bậc"
    lines += ["Giá trị 0 trên biểu đồ nghĩa là bậc đó không có mẫu.", "",
              "CPU từng service theo %s (nhân, trung bình trong cửa sổ; trong ngoặc là phần trăm của `limits.cpu`) để ở "
              "dạng bảng, vì `xychart` không có chú thích cho nhiều đường." % unit, "",
              "| Service | " + " | ".join("%s %d" % (unit.capitalize(), n) for n in steps) + " |",
              "|---|" + "---|" * len(steps)]
    for name in sorted(services):
        cells = []
        for n in steps:
            s = _service_step(services[name], n) or {}
            cpu, limit = s.get("cpuCores"), s.get("cpuLimitCores")
            cell = num(cpu, 2)
            if _is_number(cpu) and _is_number(limit) and limit > 0:
                cell += " (%s)" % pct(cpu / limit, 0)
            cells.append(cell)
        lines.append("| %s | %s |" % (name, " | ".join(cells)))
    return lines + [""]


def _section_correctness(raws):
    lines = ["## 6. Độ đúng", ""]
    for raw in raws:
        c = raw.get("correctness") or {}
        run_id = (raw.get("meta") or {}).get("run_id")
        status = {True: "đạt", False: "**thất bại**"}.get(c.get("ok"), "không có kiểm tra nào")
        lines.append("- `%s`: %s" % (run_id, status))
        for check in c.get("checks") or []:
            lines.append("  - %s `%s`: %s" % ("đạt" if check.get("ok") else "**thất bại**", check.get("name"),
                                              check.get("detail", "")))
    k6 = raws[0].get("k6") or {}
    if k6:
        lines += ["", "k6 (lần chạy đầu): checkout gửi %s, checkout trả 200 %s, đơn `PAID` %s." % (
            num(k6.get("checkouts_attempted"), 0), num(k6.get("checkouts_ok"), 0), num(k6.get("orders_paid"), 0))]
    return lines + [""]


def _section_runs_s1(med):
    lines = ["## 7. Các lần chạy và trung vị", "",
             "| Lần chạy | Sức chịu tải (VU) | RPS tổng | p95 xem / giỏ / mua (ms) | Độ đúng | Lý do dừng |",
             "|---|---|---|---|---|---|"]
    for r in med["runs"]:
        cap = r["capacity"]
        if cap:
            vus, rps = num(cap["vus"], 0), num(cap["rps_total"], 1)
        elif not r["correctnessOk"]:
            vus, rps = "không có (độ đúng thất bại)", "—"
        elif r["excludedWhy"] == "no-data":
            vus, rps = "không đủ số liệu", "—"
        elif r["excludedWhy"]:
            vus, rps = "không có", "—"
        else:
            vus, rps = "dưới mức bắt đầu", "—"
        if r["excludedWhy"]:
            vus += " (không tính vào trung vị)"
        lines.append("| %s | %s | %s | %s | %s | %s |" % (
            r["run_id"], vus, rps, " / ".join(num(r["p95"].get(a), 1) for a in ACTIONS[:3]),
            "đạt" if r["correctnessOk"] else "thất bại", STOP_REASONS.get(r["stopReason"], r["stopReason"] or "—")))
    m = med["median"]
    if m and m["belowStart"]:
        lines.append("| **Trung vị** (%d lần) | dưới mức bắt đầu | — | | | |" % m["runs"])
    elif m:
        lines.append("| **Trung vị** (%d lần) | %s | %s | %s | | |" % (
            m["runs"], num(m["vus"], 1), num(m["rps_total"], 1),
            " / ".join(num(m["p95"].get(a), 1) for a in ACTIONS[:3])))
    elif med.get("reason") == "none-counted":
        lines.append("| **Trung vị** | không có (không lần chạy nào được tính) | | | | |")
    else:
        lines.append("| **Trung vị** | không có (độ đúng thất bại ở ít nhất một lần chạy) | | | | |")
    if any(r["excludedWhy"] for r in med["runs"]):
        lines += ["", EXCLUDED_TEXT]
    return lines + [""]


def _s2_run(raw):
    waves, hpa = raw.get("waves") or [], raw.get("hpa") or {}
    return {"run_id": (raw.get("meta") or {}).get("run_id"), "secondsToScale": hpa.get("secondsToScale"),
            "maxReplicas": hpa.get("maxCurrent"), "p95Winner": waves[-1].get("p95Winner") if waves else None,
            "p95Loser": waves[-1].get("p95Loser") if waves else None, "correctnessOk": correctness_ok(raw),
            "counted": _excluded_why(raw) is None, "stopReason": (raw.get("meta") or {}).get("stopReason")}


def _s2_median(raws):
    runs = [_s2_run(r) for r in raws]
    ok = [r for r in runs if r["correctnessOk"] and r["counted"]]
    return runs, {k: _median([r[k] for r in ok]) for k in ("secondsToScale", "maxReplicas", "p95Winner", "p95Loser")}


def _section_runs_s2(raws):
    runs, median = _s2_median(raws)
    lines = ["## 7. Các lần chạy và trung vị", "",
             "| Lần chạy | HPA lên quá 1 sau (s) | Replica max | p95 thắng đợt cuối (ms) | p95 thua đợt cuối (ms) | "
             "Độ đúng | Lý do dừng |", "|---|---|---|---|---|---|---|"]
    for r in runs:
        lines.append("| %s | %s | %s | %s | %s | %s | %s |" % (
            r["run_id"] + ("" if r["counted"] else " (không tính vào trung vị)"), num(r["secondsToScale"], 0),
            num(r["maxReplicas"], 0), num(r["p95Winner"], 0), num(r["p95Loser"], 0),
            "đạt" if r["correctnessOk"] else "thất bại", STOP_REASONS.get(r["stopReason"], r["stopReason"] or "—")))
    lines.append("| **Trung vị** (lần chạy được tính, độ đúng đạt) | %s | %s | %s | %s | | |" % (
        num(median["secondsToScale"], 0), num(median["maxReplicas"], 1), num(median["p95Winner"], 0),
        num(median["p95Loser"], 0)))
    if not all(r["counted"] for r in runs):
        lines += ["", EXCLUDED_TEXT]
    return lines + [""]


def _report_block(raws, med, rep):
    meta = raws[0].get("meta") or {}
    commits = sorted({(r.get("meta") or {}).get("commit") for r in raws} - {None})
    cpu = sorted({"%s/%s" % ((d.get("requests") or {}).get("cpu", "—"), (d.get("limits") or {}).get("cpu", "—"))
                  for d in meta.get("deployments") or [] if (d.get("limits") or {}).get("cpu")})
    block = {"scenario": meta.get("scenario"), "layer": meta.get("layer"), "date": meta.get("date"),
             "profile": meta.get("profile"), "runs": len(raws),
             "correctnessOk": all(correctness_ok(r) for r in raws),
             "conditions": {"commits": commits, "nproc": meta.get("nproc"), "memTotalMiB": meta.get("memTotalMiB"),
                            "k3d": (meta.get("versions") or {}).get("k3d"),
                            "k3s": (meta.get("versions") or {}).get("k3s"),
                            "appCpu": cpu, "hpa": [h.get("name") for h in meta.get("hpa") or [] if isinstance(h, dict)]}}
    if meta.get("scenario") == "s2":
        block["s2"] = _s2_median(raws)[1]
        waves = rep.get("waves") or []
        step = waves[-1]["wave"] if waves else None
    else:
        median = med["median"]
        block["capacity"] = median if median and not median["belowStart"] else None
        block["belowStart"] = bool(median and median["belowStart"])
        block["noCountedRuns"] = med.get("reason") == "none-counted"
        step = _bottleneck_step(rep)
    block["bottleneck"] = [] if step is None else [
        {"service": c["service"], "reason": c["reason"]}
        for c in bottleneck_candidates(rep.get("services") or {}, step)]
    return block


def render_report(raws, profile=None):
    """One report over the runs of one profile: with `profile`, runs of any other profile are left out."""
    if profile:
        raws = [r for r in raws if (r.get("meta") or {}).get("profile") == profile]
        if not raws:
            raise ValueError("no raw file of profile %s" % profile)
    meta = raws[0].get("meta") or {}
    s2 = meta.get("scenario") == "s2"
    med = median_runs(raws)
    rep = raws[0] if s2 else _representative(raws, med)
    lines = ["# Benchmark %s, %s, %s" % (meta.get("scenario", "").upper(), meta.get("layer"), meta.get("date")), "",
             "Sinh bởi `scripts/bench/benchctl.py report` từ %d file số thô. Phần 3 đến 5 lấy từ lần chạy `%s`%s." % (
                 len(raws), (rep.get("meta") or {}).get("run_id"),
                 "" if s2 or len(raws) == 1 else " (lần có sức chịu tải gần trung vị nhất)"), ""]
    lines += _section_conclusion_s2(raws, rep) if s2 else _section_conclusion_s1(raws, med, rep)
    lines += _section_conditions(raws)
    lines += _section_waves(rep) if s2 else _section_steps(rep)
    lines += _section_services(rep)
    lines += _section_charts(rep)
    lines += _section_correctness(raws)
    lines += _section_runs_s2(raws) if s2 else _section_runs_s1(med)
    lines.append("<!-- bench-summary: %s -->" % json.dumps(_report_block(raws, med, rep), ensure_ascii=False))
    return "\n".join(lines) + "\n"


def parse_report_block(markdown):
    match = REPORT_BLOCK.search(markdown)
    return json.loads(match.group(1)) if match else None


def _conditions_text(r):
    c = r.get("conditions") or {}
    return ("commit %s, máy %s nhân và %s MiB RAM, k3d %s (k3s %s), %s, CPU app requests/limits %s, tỉ lệ hành vi "
            "70%% xem / 20%% giỏ / 10%% mua với nghỉ 1–3 s, ngưỡng SLO: %s" % (
                ", ".join(c.get("commits") or ["—"]), c.get("nproc", "—"), c.get("memTotalMiB", "—"),
                c.get("k3d", "—"), c.get("k3s", "—"), _layer_text(r), ", ".join(c.get("appCpu") or ["—"]),
                SLO_TEXT))


def _layer_text(r):
    hpa = (r.get("conditions") or {}).get("hpa") or []
    if r.get("layer") == "layer1" or not hpa:
        return "mỗi service 1 replica, HPA tắt"
    return "HPA bật cho %s" % ", ".join(hpa)


def render_summary(reports):
    reports = sorted(reports, key=lambda r: (r.get("date") or "", r.get("scenario") or "", r.get("layer") or ""))
    s1 = [r for r in reports if r.get("scenario") == "s1"]
    s2 = [r for r in reports if r.get("scenario") == "s2"]
    lines = ["# Kết quả benchmark", "",
             "Sinh bởi `scripts/bench/benchctl.py summary` từ các report trong thư mục này. Mọi con số là trung vị "
             "của các lần chạy trong một report, chỉ đúng trên máy và với điều kiện ghi kèm.", ""]
    if not reports:
        # The committed README is this page until the first measured run; it must not look like a result.
        return "\n".join(lines + [
            "Chưa có lần đo nào. Một lần đo (trên k3d, máy rảnh; profile `full` cần cây làm việc sạch):", "",
            "```bash", "STACK=k3d bash scripts/bench/bench.sh s1 layer1 --profile full --runs 3", "```", "",
            "Report và số thô ghi vào thư mục này; chạy lại `python3 scripts/bench/benchctl.py summary --dir "
            "docs/benchmarks --out docs/benchmarks/README.md` để cập nhật trang này. Chi tiết: mục \"Benchmark\" "
            "của README ở gốc repo."]) + "\n"
    lines += ["## Chịu được bao nhiêu user cùng lúc?", ""]
    if not s1:
        lines.append("Chưa có report S1.")
    for r in s1:
        cap = r.get("capacity")
        if not r.get("correctnessOk"):
            answer = "không có con số (kiểm tra độ đúng thất bại)"
        elif r.get("noCountedRuns"):
            answer = "không có con số (không lần chạy nào được tính: bị ngắt, k6 thoát lỗi hoặc không đủ số liệu)"
        elif cap:
            answer = "**%s VU** đồng thời, RPS tổng %s (trung vị %d lần chạy)" % (
                num(cap["vus"], 1), num(cap["rps_total"], 1), cap.get("runs", r.get("runs")))
        else:
            answer = "dưới mức bắt đầu của profile"
        lines.append("- `%s` ([%s](%s)): %s. Điều kiện: %s." % (r.get("layer"), r.get("file"), r.get("file"), answer,
                                                              _conditions_text(r)))
    lines += ["", "## Mỗi service xử lý được bao nhiêu, service nào nghẽn trước?", "",
              "Số liệu từng service (RPS, p95, CPU so với limit, HikariCP, lag) ở bậc cuối còn đạt và bậc đầu tiên vỡ "
              "nằm ở phần 4 của từng report. Ứng viên dưới đây là đề xuất của script; kết luận chỗ nghẽn nằm trong "
              "journal, kèm bằng chứng.", ""]
    if not s1:
        lines.append("Chưa có report S1.")
    for r in s1:
        found = r.get("bottleneck") or []
        text = "; ".join("`%s` (%s)" % (c["service"], c["reason"]) for c in found) or "chưa xác định được"
        lines.append("- `%s` ([%s](%s)): %s. Điều kiện: %s." % (r.get("layer"), r.get("file"), r.get("file"), text,
                                                              _conditions_text(r)))
    lines += ["", "## Flash sale (S2)", ""]
    if not s2:
        lines.append("Chưa có report S2.")
    for r in s2:
        m = r.get("s2") or {}
        lines.append("- `%s` ([%s](%s)): HPA lên quá 1 replica sau %s s, tối đa %s replica; p95 người thắng ở đợt "
                     "cuối %s ms. Độ đúng: %s." % (
                         r.get("layer"), r.get("file"), r.get("file"), num(m.get("secondsToScale"), 0),
                         num(m.get("maxReplicas"), 1), num(m.get("p95Winner"), 0),
                         "đạt" if r.get("correctnessOk") else "thất bại"))
    lines += ["", "## Các report", "", "| Report | Kịch bản | Lớp | Ngày | Profile | Số lần chạy | Độ đúng |",
              "|---|---|---|---|---|---|---|"]
    for r in reports:
        lines.append("| [%s](%s) | %s | %s | %s | %s | %s | %s |" % (
            r.get("file"), r.get("file"), r.get("scenario"), r.get("layer"), r.get("date"), r.get("profile"),
            r.get("runs"), "đạt" if r.get("correctnessOk") else "thất bại"))
    return "\n".join(lines) + "\n"


# ---------------------------------------------------------------------------------------------------------------
# Prometheus

def prom_query(url, expr, at):
    """Instant query; returns the `result` list of the HTTP API."""
    return _prom_get(url, "/api/v1/query", {"query": expr, "time": "%.3f" % at})


def prom_range(url, expr, start, end, step):
    """Range query; returns the `result` list (matrix) of the HTTP API."""
    return _prom_get(url, "/api/v1/query_range",
                     {"query": expr, "start": "%.3f" % start, "end": "%.3f" % end, "step": "%ds" % step})


def _prom_get(url, path, params):
    full = url.rstrip("/") + path + "?" + urllib.parse.urlencode(params)
    with urllib.request.urlopen(full, timeout=30) as response:
        body = json.load(response)
    if body.get("status") != "success":
        raise RuntimeError("Prometheus error for %s: %s" % (params.get("query"), body.get("error")))
    return body["data"]["result"]


def expand(expr, seconds, service=None, **values):
    out = expr.replace("$__rate_interval", "%ds" % max(1, round(seconds)))
    if service is not None:
        out = out.replace("$service", service)
    for key, value in values.items():
        out = out.replace("$" + key, str(value))
    return out


def _number(text):
    try:
        value = float(text)
    except (TypeError, ValueError):
        return None
    return value if math.isfinite(value) else None


def scalar(result):
    """Sum of an instant vector; None when it has no sample or only NaN (0/0: no requests in the window)."""
    values = [_number(r["value"][1]) for r in result or []]
    values = [v for v in values if v is not None]
    return sum(values) if values else None


def by_label(result, label):
    out = {}
    for r in result or []:
        value = _number(r["value"][1])
        if value is not None:
            out[r["metric"].get(label, "")] = value
    return out


def query_scalar(url, expr, at):
    return scalar(prom_query(url, expr, at))


def slo_values(url, run_id, window):
    seconds = window.end - window.start
    return {key: query_scalar(url, expand(expr, seconds, run_id=run_id, step=window.step), window.end)
            for key, expr, _, _, _ in SLOS}


def load_profile(scenario, name, path=PROFILES):
    with open(path) as f:
        profiles = json.load(f)
    try:
        return profiles[scenario][name]
    except KeyError:
        raise SystemExit("no profile %s.%s in %s" % (scenario, name, path))


def judge_step(url, run_id, profile, start, step):
    windows = step_windows(profile, start)
    if not 0 <= step < len(windows):
        raise ValueError("step %d is outside the profile (0..%d)" % (step, len(windows) - 1))
    window = windows[step]
    wait = judge_at(window) - time.time()
    if wait > 0:
        time.sleep(wait)
    values = slo_values(url, run_id, window)
    result, failed = verdict(values)
    return {"step": step, "vus": window.vus, "verdict": result, "failed": failed, "values": values}


# ---------------------------------------------------------------------------------------------------------------
# Collect

def _redact(value):
    """Drops anything that looks like a JWT, so a token never reaches a committed raw file."""
    if isinstance(value, dict):
        return {k: _redact(v) for k, v in value.items()}
    if isinstance(value, list):
        return [_redact(v) for v in value]
    if isinstance(value, str) and "eyJ" in value:
        return "[redacted]"
    return value


def _epoch(value):
    """Epoch seconds from seconds, milliseconds or an ISO 8601 string."""
    if _is_number(value):
        return value / 1000.0 if value > 1e11 else float(value)
    if isinstance(value, str):
        try:
            return datetime.datetime.fromisoformat(value.replace("Z", "+00:00")).timestamp()
        except ValueError:
            return _number(value)
    return None


def read_samples(path):
    samples = []
    if path and os.path.exists(path):
        with open(path) as f:
            for line in f:
                line = line.strip()
                if not line:
                    continue
                try:
                    samples.append(json.loads(line))
                except json.JSONDecodeError:
                    continue
    return samples


def _stats(samples, key, start=None, end=None):
    values = [s.get(key) for s in samples
              if (start is None or s.get("t", 0) >= start) and (end is None or s.get("t", 0) <= end)]
    values = [v for v in values if _is_number(v)]
    if not values:
        return {"avg": None, "max": None}
    return {"avg": sum(values) / len(values), "max": max(values)}


def parse_summary(summary):
    """Counters and per-tag trends of a k6 `--summary-export` file."""
    metrics = summary.get("metrics") or {}

    def count(name):
        return (metrics.get(name) or {}).get("count")

    out = {"checkouts_ok": count("checkouts_ok"), "checkouts_attempted": count("checkouts_attempted"),
           "orders_paid": count("orders_paid"), "http_reqs": count("http_reqs"),
           "http_req_failed": (metrics.get("http_req_failed") or {}).get("value"),
           "buy_journey_p95": (metrics.get("buy_journey") or {}).get("p(95)"), "steps": {}, "waves": {}}
    pattern = re.compile(r"^(\w+)\{(.*)\}$")
    for key, value in metrics.items():
        match = pattern.match(key)
        if not match:
            continue
        name = match.group(1)
        tags = dict(part.split(":", 1) for part in match.group(2).split(",") if ":" in part)
        if name in ("http_req_duration", "http_reqs") and "step" in tags and "action" in tags:
            entry = out["steps"].setdefault(tags["step"], {}).setdefault(tags["action"], {})
            if name == "http_req_duration":
                entry.update({"p95": value.get("p(95)"), "med": value.get("med"), "count": value.get("count")})
            else:
                entry["requests"] = value.get("count")
        elif name in ("buy_now_winner", "buy_now_loser") and "wave" in tags:
            out["waves"].setdefault(tags["wave"], {})[name.split("_")[-1]] = {
                "p95": value.get("p(95)"), "count": value.get("count")}
    return out


def _service_names(url, meta, at):
    names = [d["name"] for d in meta.get("deployments") or [] if d.get("name")]
    return names or sorted(by_label(prom_query(url, SERVICES, at), "container"))


def _service_numbers(url, service, start, end, step):
    seconds = end - start

    def q(expr, at=end):
        return query_scalar(url, expand(expr, seconds, service, **{"from": int(start)}), at)

    p95 = q(SVC_P95_SECONDS)
    return {"step": step, "rps": q(SVC_RPS), "p95Ms": None if p95 is None else p95 * 1000, "err5xx": q(SVC_5XX),
            "cpuCores": q(SVC_CPU), "cpuLimitCores": q(SVC_CPU_LIMIT), "throttle": q(SVC_THROTTLE),
            "memBytes": q(SVC_MEM), "memLimitBytes": q(SVC_MEM_LIMIT), "hikariPending": q(SVC_HIKARI_PENDING),
            "lagStart": q(SVC_LAG, start), "lagEnd": q(SVC_LAG), "restarts": q(SVC_RESTARTS),
            "oomKills": q(SVC_OOM_KILLS), "replicas": q(SVC_REPLICAS)}


def _series(url, expr, start, end, label=None):
    result = prom_range(url, expr, start, end, RANGE_STEP_SECONDS)
    points = {}
    for r in result or []:
        key = r["metric"].get(label, "") if label else ""
        points[key] = [[float(t), _number(v)] for t, v in r.get("values", [])]
    return points if label else points.get("", [])


def collect(url, meta, summary, samples, checks):
    meta = _redact(dict(meta))
    scenario, run_id = meta.get("scenario", "s1"), meta.get("run_id")
    meta.setdefault("profileParams", load_profile(scenario, meta.get("profile", "probe")))
    start = float(meta["start"])
    end = float(meta.get("end") or time.time())
    k6 = parse_summary(summary)
    names = _service_names(url, meta, end)
    services = {name: {"kind": "infra", "steps": []} for name in names}
    meta["measured"] = {"load1": _stats(samples, "load1"), "k6Cpu": _stats(samples, "k6CpuCores"),
                        "k6MemMiB": _stats(samples, "k6MemMiB"), "monitoringMiB": _stats(samples, "monitoringMiB")}
    raw = {"meta": meta, "steps": [], "services": services, "series": {}, "k6": k6,
           "correctness": {"ok": (all(c.get("ok") is True for c in checks) if checks else None),
                           "checks": checks}}

    def add_services(step, w_start, w_end):
        for name in names:
            numbers = _service_numbers(url, name, w_start, w_end, step)
            services[name]["steps"].append(numbers)
            if _is_number(numbers["cpuLimitCores"]):
                services[name]["kind"] = "app"

    if scenario == "s2":
        params = meta["profileParams"]
        waves = []
        for sale in meta.get("sales") or []:
            w, w_start, w_end = int(sale["wave"]), _epoch(sale.get("opensAt")), _epoch(sale.get("endsAt"))
            if w_start is None or w_end is None:
                continue
            seconds = w_end - w_start
            tags = k6["waves"].get(str(w), {})
            waves.append({"wave": w, "buyers": (params.get("waves") or [None] * w)[w - 1], "start": w_start,
                          "end": w_end, "finished": end >= w_end,
                          "rps": query_scalar(url, expand(K6_RPS_WAVE, seconds, run_id=run_id, wave=w), w_end),
                          "p95Winner": (tags.get("winner") or {}).get("p95"),
                          "p95Loser": (tags.get("loser") or {}).get("p95"),
                          "winners": (tags.get("winner") or {}).get("count"),
                          "losers": (tags.get("loser") or {}).get("count"),
                          "hpaDesiredMax": query_scalar(url, expand(HPA_INVENTORY_DESIRED_MAX, seconds), w_end),
                          "hpaCurrentMax": query_scalar(url, expand(HPA_INVENTORY_CURRENT_MAX, seconds), w_end)})
            add_services(w, w_start, w_end)
        raw["waves"] = waves
        current = _series(url, HPA_INVENTORY_CURRENT, start, end)
        first = next((t for t, v in current if v is not None and v > 1), None)
        opened = waves[0]["start"] if waves else start
        raw["hpa"] = {"firstAbove1": first, "secondsToScale": None if first is None else first - opened,
                      "maxCurrent": max((v for _, v in current if v is not None), default=None)}
    else:
        for window in step_windows(meta["profileParams"], start):
            finished = end >= window.end
            entry = {"step": window.step, "vus": window.vus, "rampStart": window.ramp_start, "start": window.start,
                     "end": window.end, "finished": finished, "verdict": "unfinished", "failed": [], "values": None,
                     "rps_total": None, "rps": {}, "checkoutP95Ms": None,
                     "p95": {a: v.get("p95") for a, v in k6["steps"].get(str(window.step), {}).items()},
                     "machine": {"load1Avg": _stats(samples, "load1", window.start, window.end)["avg"],
                                 "k6CpuAvg": _stats(samples, "k6CpuCores", window.start, window.end)["avg"],
                                 "k6CpuMax": _stats(samples, "k6CpuCores", window.start, window.end)["max"]}}
            raw["steps"].append(entry)
            if not finished:
                continue
            seconds = window.end - window.start
            entry["values"] = slo_values(url, run_id, window)
            result, failed = verdict(entry["values"])
            entry["verdict"], entry["failed"] = ("warmup", []) if window.step == 0 else (result, failed)
            rps = by_label(prom_query(url, expand(K6_RPS_BY_ACTION, seconds, run_id=run_id, step=window.step),
                                      window.end), "action")
            entry["rps"], entry["rps_total"] = rps, (sum(rps.values()) if rps else None)
            p95 = query_scalar(url, expand(CHECKOUT_P95_SECONDS, seconds), window.end)
            entry["checkoutP95Ms"] = None if p95 is None else p95 * 1000
            add_services(window.step, window.start, window.end)

    window_s = 30
    raw["series"] = {
        "vus": _series(url, expand(SERIES_VUS, window_s, run_id=run_id), start, end),
        "rps": _series(url, expand(SERIES_RPS, window_s, run_id=run_id), start, end),
        "checkoutP95Seconds": _series(url, expand(CHECKOUT_P95_SECONDS, window_s), start, end),
        "cpu": {name: _series(url, expand(SVC_CPU, window_s, name), start, end) for name in names},
        "hpaCurrent": _series(url, HPA_CURRENT, start, end, "horizontalpodautoscaler"),
        "hpaDesired": _series(url, HPA_DESIRED, start, end, "horizontalpodautoscaler"),
    }
    return raw


# ---------------------------------------------------------------------------------------------------------------
# Command line

def _load_json(path):
    with open(path) as f:
        return json.load(f)


def _write(path, text):
    os.makedirs(os.path.dirname(os.path.abspath(path)), exist_ok=True)
    with open(path, "w") as f:
        f.write(text)


def _read_checks(args):
    path = args.correctness or os.path.join(os.path.dirname(os.path.abspath(args.meta)), "correctness.json")
    if not os.path.exists(path):
        return None
    data = _load_json(path)
    return data.get("checks") if isinstance(data, dict) else data


def cmd_judge(args):
    if args.scenario != "s1":
        print("judge only scores S1 steps", file=sys.stderr)
        return 2
    profile = load_profile(args.scenario, args.profile, args.profiles)
    result = judge_step(args.prom, args.run_id, profile, args.start, args.step)
    sys.stdout.write(json.dumps(result) + "\n")
    return 3 if result["verdict"] == "fail" else 0


def cmd_collect(args):
    meta = _load_json(args.meta)
    checks = _read_checks(args)
    if checks is None:
        checks = meta.pop("correctness", None) or []
    summary = _load_json(args.summary) if os.path.exists(args.summary) else {}
    raw = collect(args.prom, meta, summary, read_samples(args.samples), checks)
    _write(args.out, json.dumps(raw, indent=1, ensure_ascii=False) + "\n")
    return 0


def cmd_report(args):
    raws = [_load_json(path) for path in args.raw]
    raws.sort(key=lambda r: (r.get("meta") or {}).get("run_id") or "")
    _write(args.out, render_report(raws, args.profile))
    return 0


def cmd_summary(args):
    reports = []
    for path in sorted(glob.glob(os.path.join(args.dir, "*.md"))):
        if os.path.abspath(path) == os.path.abspath(args.out):
            continue
        with open(path) as f:
            block = parse_report_block(f.read())
        if block:
            block["file"] = os.path.basename(path)
            reports.append(block)
    _write(args.out, render_summary(reports))
    return 0


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    sub = parser.add_subparsers(dest="command", required=True)
    judge = sub.add_parser("judge")
    judge.add_argument("--prom", required=True)
    judge.add_argument("--run-id", required=True)
    judge.add_argument("--scenario", required=True)
    judge.add_argument("--profile", required=True)
    judge.add_argument("--start", required=True, type=float)
    judge.add_argument("--step", required=True, type=int)
    judge.add_argument("--profiles", default=PROFILES)
    judge.set_defaults(func=cmd_judge)
    coll = sub.add_parser("collect")
    coll.add_argument("--prom", required=True)
    coll.add_argument("--meta", required=True)
    coll.add_argument("--summary", required=True)
    coll.add_argument("--samples", required=True)
    coll.add_argument("--correctness")
    coll.add_argument("--out", required=True)
    coll.set_defaults(func=cmd_collect)
    report = sub.add_parser("report")
    report.add_argument("raw", nargs="+")
    report.add_argument("--out", required=True)
    report.add_argument("--profile", help="only the runs of this profile")
    report.set_defaults(func=cmd_report)
    summ = sub.add_parser("summary")
    summ.add_argument("--dir", required=True)
    summ.add_argument("--out", required=True)
    summ.set_defaults(func=cmd_summary)
    args = parser.parse_args(argv)
    try:
        return args.func(args)
    except (OSError, RuntimeError, ValueError) as error:
        print("benchctl %s: %s" % (args.command, error), file=sys.stderr)
        return 2


if __name__ == "__main__":
    sys.exit(main())
