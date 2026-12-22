"""Unit tests of benchctl.py: pure functions and fake Prometheus answers, no network.

Run: python3 -m unittest discover -s scripts/bench/tests -v
"""
import copy
import json
import os
import re
import sys
import tempfile
import unittest
from unittest import mock

HERE = os.path.dirname(os.path.abspath(__file__))
FIXTURES = os.path.join(HERE, "fixtures")
sys.path.insert(0, os.path.dirname(HERE))

import benchctl  # noqa: E402

PROBE = {"warmupVus": 5, "warmupSeconds": 60, "startVus": 5, "stepVus": 5, "steps": 3,
         "rampSeconds": 15, "holdSeconds": 60}

PASSING = {"checkout_non5xx": 1.0, "checkout_under250ms": 0.99, "reservation_under1s": 0.99,
           "http_error_rate": 0.001, "browse_under250ms": 0.99}


def load(name):
    with open(os.path.join(FIXTURES, name)) as f:
        return json.load(f)


def fake_prom_query(url, expr, at):
    """Answers like Prometheus from fixtures/prom-s1.json, matching expressions by substrings."""
    for rule in load("prom-s1.json")["rules"]:
        if all(part in expr for part in rule["contains"]):
            return rule["result"]
    return []


def fake_prom_range(url, expr, start, end, step):
    return []


def step(n, vus, verdict, finished=True, rps_total=None):
    return {"step": n, "vus": vus, "verdict": verdict, "finished": finished,
            "rps_total": rps_total if rps_total is not None else vus * 0.4,
            "rps": {"browse": vus * 0.3, "cart": vus * 0.06, "buy": vus * 0.04}}


def section(markdown, number):
    """Text of section `## <number>.` up to the next `## `."""
    match = re.search(r"^## %d\..*?(?=^## |\Z)" % number, markdown, re.S | re.M)
    return match.group(0) if match else ""


class VerdictTests(unittest.TestCase):

    def test_verdict_allPassing_passes(self):
        self.assertEqual(benchctl.verdict(PASSING), ("pass", []))

    def test_verdict_checkout5xxAt99_4_fails(self):
        values = dict(PASSING, checkout_non5xx=0.994)
        self.assertEqual(benchctl.verdict(values), ("fail", ["checkout_non5xx"]))

    def test_verdict_browseUnder250At94_fails(self):
        values = dict(PASSING, browse_under250ms=0.94)
        self.assertEqual(benchctl.verdict(values), ("fail", ["browse_under250ms"]))

    def test_verdict_noCheckouts_isNullNotFail(self):
        values = dict(PASSING, checkout_non5xx=None, checkout_under250ms=None, reservation_under1s=None)
        self.assertEqual(benchctl.verdict(values), ("pass", []))

    def test_verdict_allNull_isNoData(self):
        values = {key: None for key in PASSING}
        self.assertEqual(benchctl.verdict(values), ("no-data", []))

    def test_verdict_errorRateAt1Percent_fails(self):
        values = dict(PASSING, http_error_rate=0.01)
        self.assertEqual(benchctl.verdict(values), ("fail", ["http_error_rate"]))


class CapacityTests(unittest.TestCase):

    def test_capacity_breaksAtStep4_returnsStep3(self):
        steps = [step(0, 5, "warmup"), step(1, 50, "pass"), step(2, 100, "pass"), step(3, 150, "pass"),
                 step(4, 200, "fail"), step(5, 250, "pass")]
        result = benchctl.capacity(steps)
        self.assertEqual(result["step"], 3)
        self.assertEqual(result["vus"], 150)
        self.assertAlmostEqual(result["rps_total"], 60.0)
        self.assertAlmostEqual(result["rps"]["browse"], 45.0)

    def test_capacity_breaksAtStep1_returnsNone(self):
        steps = [step(0, 5, "warmup"), step(1, 50, "fail"), step(2, 100, "pass")]
        self.assertIsNone(benchctl.capacity(steps))

    def test_capacity_skipsUnfinishedLastStep(self):
        steps = [step(0, 5, "warmup"), step(1, 50, "pass"), step(2, 100, "pass"),
                 step(3, 150, "pass", finished=False)]
        self.assertEqual(benchctl.capacity(steps)["step"], 2)

    def test_capacity_noDataStep_endsTheChain(self):
        steps = [step(1, 50, "pass"), step(2, 100, "no-data"), step(3, 150, "pass")]
        self.assertEqual(benchctl.capacity(steps)["step"], 1)


class WindowTests(unittest.TestCase):

    def test_stepWindows_probeProfile_matchesDurations(self):
        windows = benchctl.step_windows(PROBE, 1000.0)
        self.assertEqual(len(windows), 4)
        warmup = windows[0]
        self.assertEqual((warmup.step, warmup.vus, warmup.ramp_start, warmup.start, warmup.end),
                         (0, 5, 1000.0, 1015.0, 1075.0))
        expected = [(1, 5, 1075.0, 1090.0, 1150.0), (2, 10, 1150.0, 1165.0, 1225.0),
                    (3, 15, 1225.0, 1240.0, 1300.0)]
        self.assertEqual([(w.step, w.vus, w.ramp_start, w.start, w.end) for w in windows[1:]], expected)
        self.assertTrue(all(w.end - w.start == 60 for w in windows))

    def test_judge_waitsUntilStepEndPlus15s(self):
        window = benchctl.step_windows(PROBE, 1000.0)[2]
        self.assertEqual(benchctl.judge_at(window), window.end + 15)


class BottleneckTests(unittest.TestCase):

    def services(self):
        return copy.deepcopy(load("raw-s1.json")["services"])

    def test_bottleneck_cpuAt95PercentOfLimit_isFirst(self):
        services = self.services()
        # postgres also qualifies, by rule 5 (infrastructure CPU), which ranks after rule 1.
        services["postgres"]["steps"][3]["cpuCores"] = 1.2
        services["postgres"]["steps"][2]["cpuCores"] = 0.6
        result = benchctl.bottleneck_candidates(services, 3)
        self.assertEqual([c["service"] for c in result], ["order", "postgres"])
        self.assertEqual(result[0]["rule"], 1)
        self.assertEqual(result[1]["rule"], 5)

    def test_bottleneck_nothingHot_isUndetermined(self):
        self.assertEqual(benchctl.bottleneck_candidates(self.services(), 1), [])

    def test_bottleneck_sameRule_ordersByExcess(self):
        services = self.services()
        services["catalog"]["steps"][3]["cpuCores"] = 0.99
        result = benchctl.bottleneck_candidates(services, 3)
        self.assertEqual([c["service"] for c in result[:2]], ["catalog", "order"])


class MedianTests(unittest.TestCase):

    def run_with(self, vus, rps, p95_browse):
        raw = copy.deepcopy(load("raw-s1.json"))
        target = raw["steps"][2]
        target["vus"], target["rps_total"], target["p95"]["browse"] = vus, rps, p95_browse
        return raw

    def test_medianRuns_threeRuns_takesMiddle(self):
        raws = [self.run_with(200, 80.0, 9.0), self.run_with(100, 40.0, 5.0), self.run_with(150, 60.0, 7.0)]
        median = benchctl.median_runs(raws)["median"]
        self.assertEqual(median["vus"], 150)
        self.assertEqual(median["rps_total"], 60.0)
        self.assertEqual(median["p95"]["browse"], 7.0)

    def test_medianRuns_twoRuns_averagesMiddle(self):
        raws = [self.run_with(100, 40.0, 5.0), self.run_with(150, 60.0, 7.0)]
        median = benchctl.median_runs(raws)["median"]
        self.assertEqual(median["vus"], 125)
        self.assertEqual(median["rps_total"], 50.0)
        self.assertEqual(median["p95"]["browse"], 6.0)

    def below_start(self):
        raw = copy.deepcopy(load("raw-s1.json"))
        raw["steps"][1]["verdict"], raw["steps"][1]["failed"] = "fail", ["http_error_rate"]
        return raw

    def failed_correctness(self, vus):
        raw = self.run_with(vus, 200.0, 9.0)
        raw["correctness"] = {"ok": False, "checks": [{"name": "x", "ok": False, "detail": "oversold"}]}
        return raw

    def test_medianRuns_oneFailedCorrectness_hasNoMedian(self):
        result = benchctl.median_runs([self.failed_correctness(500), self.run_with(100, 40.0, 5.0),
                                       self.run_with(150, 60.0, 7.0)])
        self.assertIsNone(result["median"])
        self.assertIsNone(result["runs"][0]["capacity"])

    def test_medianRuns_twoBelowStartOneAt100_isBelowStart(self):
        result = benchctl.median_runs([self.below_start(), self.below_start(), self.run_with(100, 40.0, 5.0)])
        self.assertTrue(result["median"]["belowStart"])
        self.assertIsNone(result["median"]["vus"])
        self.assertEqual(result["median"]["runs"], 3)

    def test_medianRuns_oneBelowStartOfThree_takesMiddle(self):
        result = benchctl.median_runs([self.below_start(), self.run_with(150, 60.0, 7.0),
                                       self.run_with(100, 40.0, 5.0)])
        median = result["median"]
        self.assertFalse(median["belowStart"])
        self.assertEqual((median["vus"], median["rps_total"], median["runs"]), (100, 40.0, 3))

    def test_medianRuns_oneBelowStartOfTwo_isBelowStart(self):
        result = benchctl.median_runs([self.below_start(), self.run_with(100, 40.0, 5.0)])
        self.assertTrue(result["median"]["belowStart"])


    def stopped(self, vus, reason):
        raw = self.run_with(vus, 200.0, 9.0)
        raw["meta"]["stopReason"] = reason
        return raw

    def test_medianRuns_interruptedAndTwoCompleted_countsOnlyCompleted(self):
        result = benchctl.median_runs([self.stopped(500, "interrupted"), self.run_with(100, 40.0, 5.0),
                                       self.run_with(150, 60.0, 7.0)])
        median = result["median"]
        self.assertEqual((median["vus"], median["rps_total"], median["runs"], median["excluded"]), (125, 50.0, 2, 1))
        self.assertEqual(result["runs"][0]["excludedWhy"], "stop")

    def test_medianRuns_k6Error_isNotCounted(self):
        result = benchctl.median_runs([self.stopped(500, "k6-error"), self.run_with(100, 40.0, 5.0)])
        self.assertEqual((result["median"]["vus"], result["median"]["runs"]), (100, 1))

    def test_medianRuns_interruptedWithFailedCorrectness_stillHasNoMedian(self):
        raw = self.failed_correctness(500)
        raw["meta"]["stopReason"] = "interrupted"
        result = benchctl.median_runs([raw, self.run_with(100, 40.0, 5.0), self.run_with(150, 60.0, 7.0)])
        self.assertIsNone(result["median"])
        self.assertEqual(result["reason"], "correctness")

    def test_medianRuns_onlyInterrupted_hasNoMedian(self):
        result = benchctl.median_runs([self.stopped(100, "interrupted")])
        self.assertIsNone(result["median"])
        self.assertEqual(result["reason"], "none-counted")

    def test_medianRuns_stepOneNoData_isNotCountedNorBelowStart(self):
        raw = copy.deepcopy(load("raw-s1.json"))
        raw["steps"][1]["verdict"], raw["steps"][1]["failed"] = "no-data", []
        result = benchctl.median_runs([raw, self.run_with(100, 40.0, 5.0)])
        self.assertEqual(result["runs"][0]["excludedWhy"], "no-data")
        self.assertFalse(result["median"]["belowStart"])
        self.assertEqual(result["median"]["vus"], 100)


class ReportTests(unittest.TestCase):

    def test_renderReport_hasSevenSectionsInOrder(self):
        report = benchctl.render_report([load("raw-s1.json")])
        positions = [report.find("\n## %d." % n) for n in range(1, 8)]
        self.assertTrue(all(p >= 0 for p in positions), positions)
        self.assertEqual(positions, sorted(positions))

    def test_renderReport_containsXychartWithSloLine(self):
        report = benchctl.render_report([load("raw-s1.json")])
        charts = section(report, 5)
        self.assertEqual(charts.count("xychart-beta"), 3)
        self.assertRegex(charts, r"line \[250, 250, 250\]")
        # CPU per service is a table, with the reason given once.
        self.assertEqual(report.count("chú thích"), 1)
        self.assertIn("| order |", charts)

    def test_renderReport_failedCorrectness_hasNoCapacityNumber(self):
        raw = load("raw-s1.json")
        raw["steps"][2]["vus"] = 35
        raw["correctness"] = {"ok": False, "checks": [
            {"name": "stock-conserved", "ok": False, "detail": "product p1 oversold by 2"}]}
        report = benchctl.render_report([raw])
        conclusion = section(report, 1)
        self.assertIn("thất bại", conclusion)
        self.assertNotIn("35", conclusion)
        self.assertIn("product p1 oversold by 2", section(report, 6))
        self.assertNotIn("35 VU", section(report, 7))

    def test_renderReport_oneOfThreeFailedCorrectness_hasNoCapacityNumber(self):
        runs = [load("raw-s1.json") for _ in range(3)]
        for k, raw in enumerate(runs):
            raw["meta"]["run_id"] = "run%d" % (k + 1)
            raw["steps"][2]["vus"] = 35
        runs[1]["correctness"] = {"ok": False, "checks": [{"name": "x", "ok": False, "detail": "oversold"}]}
        report = benchctl.render_report(runs)
        conclusion = section(report, 1)
        self.assertIn("không có con số", conclusion)
        self.assertNotIn("35", conclusion)
        self.assertNotRegex(section(report, 7), r"Trung vị.*35")
        block = benchctl.parse_report_block(report)
        self.assertIsNone(block["capacity"])
        self.assertFalse(block["correctnessOk"])

    def test_renderReport_mostRunsBelowStart_saysBelowStart(self):
        runs = [load("raw-s1.json") for _ in range(3)]
        for k, raw in enumerate(runs):
            raw["meta"]["run_id"] = "run%d" % (k + 1)
        for raw in runs[:2]:
            raw["steps"][1]["verdict"], raw["steps"][1]["failed"] = "fail", ["http_error_rate"]
        report = benchctl.render_report(runs)
        conclusion = section(report, 1)
        self.assertIn("dưới mức bắt đầu", conclusion)
        self.assertNotIn("10 VU", conclusion)
        block = benchctl.parse_report_block(report)
        self.assertIsNone(block["capacity"])
        self.assertTrue(block["belowStart"])

    def test_renderReport_stepOneFails_saysBelowStartingLevel(self):
        raw = load("raw-s1.json")
        raw["steps"][1]["verdict"], raw["steps"][1]["failed"] = "fail", ["http_error_rate"]
        conclusion = section(benchctl.render_report([raw]), 1)
        self.assertIn("dưới mức bắt đầu", conclusion)

    def runs(self, n):
        runs = [load("raw-s1.json") for _ in range(n)]
        for k, raw in enumerate(runs):
            raw["meta"]["run_id"] = "run%d" % (k + 1)
        return runs

    def test_renderReport_probeAndFullSameDay_reportsOnlyTheProfile(self):
        probe, full = self.runs(2)
        probe["steps"][2]["vus"] = 35
        full["meta"]["profile"] = "full"
        report = benchctl.render_report([probe, full], profile="full")
        self.assertNotIn("run1", report)
        self.assertIn("run2", section(report, 7))
        self.assertNotIn("35", section(report, 1))
        block = benchctl.parse_report_block(report)
        self.assertEqual((block["profile"], block["runs"]), ("full", 1))
        with self.assertRaises(ValueError):
            benchctl.render_report([probe], profile="full")

    def test_renderReport_interruptedAndTwoCompleted_listsAllButCountsTwo(self):
        runs = self.runs(3)
        runs[0]["meta"]["stopReason"] = "interrupted"
        runs[0]["steps"][2]["vus"] = 35
        report = benchctl.render_report(runs)
        self.assertIn("1/3 lần chạy không được tính vào trung vị", section(report, 1))
        self.assertNotIn("35 VU", section(report, 1))
        runs_section = section(report, 7)
        self.assertRegex(runs_section, r"run1 \| 35 \(không tính vào trung vị\)")
        self.assertIn("**Trung vị** (2 lần) | 10 ", runs_section)
        self.assertIn(benchctl.EXCLUDED_TEXT, runs_section)
        self.assertEqual(benchctl.parse_report_block(report)["capacity"]["runs"], 2)

    def test_renderReport_noDataRunAndCountedBelowStart_representsTheCountedRun(self):
        r1, r2 = self.runs(2)
        r1["steps"][1]["verdict"], r1["steps"][1]["failed"] = "no-data", []
        r2["steps"][1]["verdict"], r2["steps"][1]["failed"] = "fail", ["http_error_rate"]
        med = benchctl.median_runs([r1, r2])
        self.assertTrue(med["median"]["belowStart"])
        self.assertIs(benchctl._representative([r1, r2], med), r2)
        self.assertIn("lần chạy `run2`", benchctl.render_report([r1, r2]))

    def test_renderReport_stepOneNoData_saysNotEnoughData(self):
        raw = load("raw-s1.json")
        raw["steps"][1]["verdict"], raw["steps"][1]["failed"] = "no-data", []
        report = benchctl.render_report([raw])
        self.assertIn("không có con số", section(report, 1))
        self.assertNotIn("dưới mức bắt đầu", section(report, 1))
        self.assertIn("không đủ số liệu", section(report, 7))
        block = benchctl.parse_report_block(report)
        self.assertTrue(block["noCountedRuns"])
        self.assertFalse(block["belowStart"])
        block["file"] = "r.md"
        summary = benchctl.render_summary([block])
        self.assertIn("không lần chạy nào được tính", summary)
        self.assertNotIn("dưới mức bắt đầu", summary)

    def test_renderReport_unfinishedStep_isMarkedAndNotScored(self):
        raw = load("raw-s1.json")
        raw["steps"][3]["finished"], raw["steps"][3]["verdict"] = False, "unfinished"
        report = benchctl.render_report([raw])
        self.assertIn("dở dang", section(report, 3))
        self.assertIn("10 VU", section(report, 1))

    def test_renderReport_hasConditionsAndBottleneck(self):
        report = benchctl.render_report([load("raw-s1.json")])
        conditions = section(report, 2)
        for needle in ("7bcfe71", "16", "v5.8.3", "v1.33.1-k3s1", "512Mi", "TRACING_SAMPLING", "70%",
                       "99,5%", "1250", "stockPerProduct"):
            self.assertIn(needle, conditions)
        conclusion = section(report, 1)
        self.assertIn("order", conclusion)
        self.assertIn("checkout_under250ms", conclusion)

    def test_renderReport_s2_replacesStepsWithWaves(self):
        raw = load("raw-s1.json")
        raw["meta"]["scenario"] = "s2"
        raw["meta"]["profileParams"] = {"waves": [20, 40], "quota": 10, "saleSeconds": 45, "gapSeconds": 20,
                                        "retryEverySeconds": 1}
        raw["steps"] = []
        raw["waves"] = [
            {"wave": 1, "buyers": 20, "start": 1797950015, "end": 1797950060, "rps": 30.0, "p95Winner": 120.0,
             "p95Loser": 15.0, "hpaDesiredMax": 1, "hpaCurrentMax": 1},
            {"wave": 2, "buyers": 40, "start": 1797950080, "end": 1797950125, "rps": 60.0, "p95Winner": 300.0,
             "p95Loser": 25.0, "hpaDesiredMax": 2, "hpaCurrentMax": 2}]
        raw["hpa"] = {"firstAbove1": 1797950100, "secondsToScale": 85, "maxCurrent": 2}
        report = benchctl.render_report([raw])
        positions = [report.find("\n## %d." % n) for n in range(1, 8)]
        self.assertEqual(positions, sorted(positions))
        self.assertIn("## 3. Theo đợt sale", report)
        self.assertIn("K2", report)
        self.assertIn("85 s", section(report, 1))

    def test_renderReport_embedsSummaryBlock(self):
        report = benchctl.render_report([load("raw-s1.json")])
        block = benchctl.parse_report_block(report)
        self.assertEqual(block["scenario"], "s1")
        self.assertEqual(block["capacity"]["vus"], 10)


class SummaryTests(unittest.TestCase):

    def test_renderSummary_answersBothQuestions(self):
        raw1 = load("raw-s1.json")
        raw2 = copy.deepcopy(raw1)
        raw2["meta"]["layer"] = "layer2"
        reports = [dict(benchctl.parse_report_block(benchctl.render_report([raw])), file=name)
                   for raw, name in ((raw1, "2026-12-22-s1-layer1.md"), (raw2, "2026-12-22-s1-layer2.md"))]
        summary = benchctl.render_summary(reports)
        self.assertIn("bao nhiêu user", summary)
        self.assertIn("service nào", summary)
        for needle in ("10 VU", "7bcfe71", "16 nhân", "70%", "99,5%", "layer1", "layer2", "order",
                       "2026-12-22-s1-layer1.md"):
            self.assertIn(needle, summary)


    def test_renderSummary_failedCorrectness_hasNoCapacityNumber(self):
        block = benchctl.parse_report_block(benchctl.render_report([load("raw-s1.json")]))
        block.update(file="2026-12-22-s1-layer1.md", correctnessOk=False)
        summary = benchctl.render_summary([block])
        self.assertNotIn("10 VU", summary)
        self.assertIn("không có con số", summary)

    def test_renderSummary_noReports_saysNoRunYetAndHowToRun(self):
        summary = benchctl.render_summary([])
        self.assertIn("Chưa có lần đo nào", summary)
        self.assertIn("scripts/bench/bench.sh", summary)
        self.assertNotIn("| Report |", summary)


class PrometheusTests(unittest.TestCase):

    def test_judgeStep_fakePrometheus_failsOnCheckoutLatency(self):
        with mock.patch.object(benchctl, "prom_query", side_effect=fake_prom_query) as query, \
                mock.patch.object(benchctl.time, "time", return_value=10 ** 10):
            result = benchctl.judge_step("http://prom", "run-1", PROBE, 1000.0, 2)
        self.assertEqual(result["step"], 2)
        self.assertEqual(result["vus"], 10)
        self.assertEqual(result["verdict"], "fail")
        self.assertEqual(result["failed"], ["checkout_under250ms"])
        self.assertAlmostEqual(result["values"]["http_error_rate"], 0.002)
        exprs = [call.args[1] for call in query.call_args_list]
        self.assertTrue(all("$" not in e for e in exprs), exprs)
        self.assertTrue(any('[60s]' in e and 'step="2"' in e and 'run_id="run-1"' in e for e in exprs))
        self.assertTrue(all(call.args[2] == 1225.0 for call in query.call_args_list))

    def test_judgeStep_noSamples_isNoData(self):
        with mock.patch.object(benchctl, "prom_query", return_value=[]), \
                mock.patch.object(benchctl.time, "time", return_value=10 ** 10):
            result = benchctl.judge_step("http://prom", "run-1", PROBE, 1000.0, 1)
        self.assertEqual(result["verdict"], "no-data")

    def test_collect_fakePrometheus_writesStepsServicesAndNoToken(self):
        with tempfile.TemporaryDirectory() as tmp:
            out = os.path.join(tmp, "raw.json")
            with mock.patch.object(benchctl, "prom_query", side_effect=fake_prom_query), \
                    mock.patch.object(benchctl, "prom_range", side_effect=fake_prom_range):
                code = benchctl.main(["collect", "--prom", "http://prom",
                                      "--meta", os.path.join(FIXTURES, "meta-s1.json"),
                                      "--summary", os.path.join(FIXTURES, "s1-summary.json"),
                                      "--samples", os.path.join(FIXTURES, "samples.jsonl"),
                                      "--correctness", os.path.join(FIXTURES, "correctness-s1.json"),
                                      "--out", out])
            self.assertEqual(code, 0)
            with open(out) as f:
                text = f.read()
        raw = json.loads(text)
        self.assertEqual(set(raw), {"meta", "steps", "services", "series", "k6", "correctness"})
        self.assertNotIn("eyJ", text)
        self.assertEqual([s["step"] for s in raw["steps"]], [0, 1, 2, 3])
        self.assertEqual([s["verdict"] for s in raw["steps"]], ["warmup", "fail", "fail", "unfinished"])
        self.assertFalse(raw["steps"][3]["finished"])
        self.assertEqual(raw["steps"][1]["p95"]["browse"], 6.719609699999998)
        self.assertAlmostEqual(raw["steps"][1]["rps_total"], 4.5)
        self.assertEqual(raw["steps"][2]["checkoutP95Ms"], 310.0)
        self.assertEqual(raw["services"]["order"]["kind"], "app")
        self.assertEqual(raw["services"]["postgres"]["kind"], "infra")
        order2 = raw["services"]["order"]["steps"][2]
        self.assertEqual((order2["cpuCores"], order2["cpuLimitCores"], order2["hikariPending"]), (0.95, 1.0, None))
        self.assertEqual(raw["k6"]["checkouts_ok"], 106)
        self.assertTrue(raw["correctness"]["ok"])
        self.assertEqual(raw["meta"]["measured"]["k6Cpu"]["max"], 0.4)
        self.assertEqual(raw["steps"][1]["machine"]["k6CpuAvg"], 0.25)

    def judge_cli(self, **patch):
        with mock.patch.object(benchctl, "prom_query", **patch), \
                mock.patch.object(benchctl.time, "time", return_value=10 ** 10), \
                mock.patch("sys.stdout"), mock.patch("sys.stderr"):
            return benchctl.main(["judge", "--prom", "http://prom", "--run-id", "r", "--scenario", "s1",
                                  "--profile", "probe", "--start", "1000", "--step", "1"])

    def test_judgeCli_pass_exits0(self):
        def healthy(url, expr, at):
            return [{"metric": {}, "value": [0, "0" if "expected_response" in expr else "1"]}]
        self.assertEqual(self.judge_cli(side_effect=healthy), 0)

    def test_judgeCli_noData_exits0(self):
        self.assertEqual(self.judge_cli(return_value=[]), 0)

    def test_judgeCli_prometheusDown_exits2(self):
        self.assertEqual(self.judge_cli(side_effect=OSError("connection refused")), 2)

    def test_judge_cli_exitCodes(self):
        with mock.patch.object(benchctl, "prom_query", side_effect=fake_prom_query), \
                mock.patch.object(benchctl.time, "time", return_value=10 ** 10), \
                mock.patch("sys.stdout") as stdout:
            code = benchctl.main(["judge", "--prom", "http://prom", "--run-id", "r", "--scenario", "s1",
                                  "--profile", "probe", "--start", "1000", "--step", "2"])
        self.assertEqual(code, 3)
        printed = "".join(call.args[0] for call in stdout.write.call_args_list)
        self.assertEqual(json.loads(printed)["verdict"], "fail")


if __name__ == "__main__":
    unittest.main()
