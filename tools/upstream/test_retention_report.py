"""Check paired server RSS reporting separately from timed build phases."""

import copy
from pathlib import Path
import sys
import unittest

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))

import report


def fixture(control="stock", candidate="banda"):
    config = {
        "host": {"platform": "test", "cpu": "cpu"},
        "stock": {"version": "stock"},
        "control": control,
        "codspeed": "test",
        "jobs": 4,
        "rounds": 3,
        "retention": {"idle_seconds": 12},
        "projects": {
            "demo": {
                "repo": "repo",
                "rev": "rev",
                "target": "//:demo",
                "edit": "demo.c",
                "archive": "libdemo.a",
            }
        },
        "lanes": {"demo": [control, candidate]},
    }
    trials = []
    for i, (a, b) in enumerate(((100, 110), (200, 120), (300, 350)), 1):
        for lane, idle in ((control, a), (candidate, b)):
            trials.append(
                {
                    "project": "demo",
                    "lane": lane,
                    "round": i,
                    "phases": {
                        phase: {
                            "elapsed_ns": 1_000_000,
                            "server_peak_rss": 900 * report.MIB,
                        }
                        for phase in report.PHASES
                    },
                    "output": {
                        "objects": 1,
                        "object_names": "demo.o",
                        "object_bytes": "hash",
                    },
                    "retention": {
                        "rss_before_gc": (idle + 50) * report.MIB,
                        "rss_after_gc": (idle + 20) * report.MIB,
                        "rss_after_idle": idle * report.MIB,
                        "gc_count_before": 0,
                        "idle_ns": 12_000_000_000,
                        "gc_count_after": 1,
                        "used_heap_after_gc": "9MB",
                    },
                }
            )
    return {
        "config": config,
        "date": "today",
        "revision": "current",
        "banda": {"version": "new"},
        "trials": trials,
    }


class RetentionReportTest(unittest.TestCase):
    def test_paired_idle_difference_can_reverse_the_difference_of_medians(self):
        data = fixture()
        text, errors = report.render(data)
        self.assertFalse(errors)
        self.assertIn("12 seconds idle", text)
        self.assertIn(
            "| demo | Banda | 200.0 → 120.0 | +10.0 | 900.0 → 900.0 | 250.0 → 170.0 | 220.0 → 140.0 | -50.0 → -50.0 |",
            text,
        )
        self.assertIn("Banda had lower post-GC RSS on 0/1 targets", text)
        self.assertIn("900 → 900 | +0 |", text)

    def test_post_gc_leads_and_peak_is_median_of_trial_maxima(self):
        data = fixture()
        for row in data["trials"]:
            phase = report.PHASES[row["round"] - 1]
            row["phases"][phase]["server_peak_rss"] = 1000 * report.MIB
        text, errors = report.render(data)
        self.assertFalse(errors)
        self.assertLess(text.index("### Post-GC RSS"), text.index("### Targets ahead"))
        self.assertIn("**Banda · 120.0 MiB** vs 200.0 MiB", text)
        self.assertIn("| 1000.0 → 1000.0 |", text)

    def test_cosmo_uses_native_banda_and_configured_idle_time(self):
        data = fixture("banda", "cosmo")
        data["config"]["retention"]["idle_seconds"] = 6
        for trial in data["trials"]:
            if trial["lane"] == "cosmo":
                trial["retention"]["rss_after_idle"] = 80 * report.MIB
        text, errors = report.render(data)
        self.assertFalse(errors)
        self.assertIn("native Banda → candidate medians", text)
        self.assertIn("6 seconds idle", text)
        self.assertIn("Cosmo had lower post-GC RSS on 1/1 targets", text)

    def test_multiple_candidates_use_the_same_control_and_ignore_ties(self):
        data = fixture()
        config = data["config"]
        config.update(jdk="25", overlay={"rules_elide": "rev", "elide": "v"})
        del config["projects"]["demo"]["archive"]
        config["lanes"]["demo"].append("elide")
        for trial in data["trials"][:]:
            trial["output"] = {"classes": 1, "class_names": "name", "class_bytes": "b"}
            if trial["lane"] == "stock":
                tuned = dict(trial, lane="elide", target_routes={}, routes={})
                data["trials"].append(tuned)
            else:
                trial["retention"]["rss_after_idle"] = 80 * report.MIB
        text, errors = report.render(data)
        self.assertFalse(errors)
        self.assertIn("Banda had lower post-GC RSS on 1/1 targets", text)
        self.assertIn("Banda + Elide had lower post-GC RSS on 0/1 targets", text)
        self.assertIn("200.0 → 200.0 | +0.0 |", text)

    def test_missing_or_unconfirmed_samples_exclude_the_entire_comparison(self):
        for index in (2, 3):
            for invalid in (
                None,
                {"rss_before_gc": 0},
                {"rss_after_gc": -1},
                {"rss_after_idle": None},
                {"rss_after_idle": True},
                {"idle_ns": 11_999_999_999},
                {"gc_count_before": -1},
                {"gc_count_after": "2"},
                {"gc_count_after": 0},
                {"gc_count_before": 2},
            ):
                with self.subTest(index=index, invalid=invalid):
                    data = fixture()
                    trial = data["trials"][index]
                    if invalid is None:
                        del trial["retention"]
                    else:
                        trial["retention"].update(invalid)
                    text, errors = report.render(data)
                    self.assertIn(f"{trial['lane']} round 2", errors[0])
                    self.assertNotIn("Targets ahead", text)
                    self.assertNotIn("12 seconds idle", text)
                    self.assertNotIn("| Banda | cold", text)

    def test_valid_rows_remain_visible_but_partial_suites_are_not_scored(self):
        data = fixture()
        data["failures"] = ["incomplete"]
        text, _ = report.render(data)
        self.assertIn("| demo | Banda |", text)
        self.assertNotIn("lower post-GC RSS", text)
        self.assertNotIn("Targets ahead", text)

    def test_legacy_reports_ignore_unconfigured_samples_and_do_not_trend(self):
        previous = fixture()
        del previous["config"]["retention"]
        legacy = copy.deepcopy(previous)
        for trial in legacy["trials"]:
            del trial["retention"]
        self.assertEqual(report.render(previous), report.render(legacy))
        text, errors = report.render(legacy)
        self.assertFalse(errors)
        self.assertNotIn("garbage collection", text)
        self.assertIn("Trend omitted", report.render(fixture(), legacy)[0])


if __name__ == "__main__":
    unittest.main()
