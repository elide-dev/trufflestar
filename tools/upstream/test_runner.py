"""Test the upstream protocol with small local fixtures."""

import copy
import io
import json
from pathlib import Path
import sys
import tarfile
import tempfile
import unittest
from zipfile import ZipFile

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))

from bench_host import digest
import report
import runner


class RunnerTest(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name)
        self.spec = dict(repo="test/demo", rev="a", edit="Demo.java", jar="libdemo.jar")

    def test_verified_pristine_snapshots(self):
        archive = self.root / "demo-a.tar.gz"
        source = b"class Demo {}"
        with tarfile.open(archive, "w:gz") as tar:
            file = tarfile.TarInfo("demo-a/Demo.java")
            file.size = len(source)
            tar.addfile(file, io.BytesIO(source))
        self.spec["sha256"] = digest(archive)
        path = runner.archive_for("test", self.spec, self.root)
        first = runner.prepare(self.root / "a", path, self.spec, False)
        (first / "Demo.java").write_bytes(b"edit")
        second = runner.prepare(self.root / "b", path, self.spec, False)
        self.assertEqual((second / "Demo.java").read_bytes(), source)
        archive.write_bytes(b"other")
        with self.assertRaisesRegex(ValueError, "checksum"):
            runner.archive_for("test", self.spec, self.root)

    def test_build_evidence(self):
        jar = self.root / "bazel-bin" / self.spec["jar"]
        jar.parent.mkdir()
        with ZipFile(jar, "w") as f:
            f.writestr("test/Demo.class", b"payload")
        path = self.root / "build.bep"
        output = {"name": jar.name, "digest": digest(jar)}
        events = [
            {"namedSetOfFiles": {"files": [output]}},
            {"finished": {"exitCode": {}}},
            {
                "buildMetrics": {
                    "actionSummary": {
                        "actionsExecuted": "3",
                        "actionData": [{"mnemonic": "Javac", "actionsExecuted": "1"}],
                    }
                }
            },
        ]
        path.write_text("".join(json.dumps(e) + "\n" for e in events))
        row = runner.events(path, jar.name)
        phases = dict(
            cold=row, warm=row, hot={**row, "javac": 0, "non_status_actions": 0}
        )
        self.assertEqual(runner.validate(self.root, self.spec, phases)["classes"], 1)
        for phase, update in (
            ("warm", {"javac": 0}),
            ("hot", {"kotlin": 1}),
            ("hot", {"digest": "changed"}),
        ):
            with (
                self.subTest(phase=phase, update=update),
                self.assertRaises(ValueError),
            ):
                runner.validate(
                    self.root, self.spec, {**phases, phase: {**phases[phase], **update}}
                )
        with self.assertRaises(ValueError):
            runner.events(path, "missing.jar")
        events[1]["finished"]["exitCode"]["code"] = 1
        path.write_text("".join(json.dumps(e) + "\n" for e in events))
        with self.assertRaises(ValueError):
            runner.events(path, jar.name)

    def test_each_target_dispatch_is_verified_independently(self):
        def row(n):
            return {
                "routes": {"elide": n, "stock": 0},
                "target_routes": {"elide": n, "stock": 0},
            }

        rows = {"cold": row(1), "warm": row(1), "hot": row(0)}
        self.assertEqual(runner.dispatch(rows, "elide")[1], {"elide": 2, "stock": 0})
        with self.assertRaisesRegex(ValueError, "control"):
            runner.dispatch(rows, "banda")
        with self.assertRaisesRegex(ValueError, "unchanged"):
            runner.dispatch({**rows, "hot": row(1)}, "elide")
        rows["warm"]["target_routes"]["elide"] = 0
        with self.assertRaisesRegex(ValueError, "warm"):
            runner.dispatch(rows, "elide")

    def test_rotation(self):
        config = {"rounds": 3, "lanes": {"one": runner.LANES, "two": runner.LANES}}
        order = list(runner.schedule(config))
        self.assertEqual(len(order), len(set(order)))
        self.assertEqual([lane for _, lane, _ in order[::6]], list(runner.LANES))
        self.assertEqual([name for name, _, _ in order[:6]], ["one"] * 3 + ["two"] * 3)


class ReportTest(unittest.TestCase):
    def setUp(self):
        self.data = {
            "config": {
                "host": {"platform": "test", "cpu": "cpu"},
                "stock": {"version": "stock"},
                "codspeed": "test",
                "jdk": "test",
                "jobs": 4,
                "rounds": 3,
                "overlay": {"rules_elide": "rev", "elide": "v"},
                "projects": {
                    "x": {
                        "rev": "rev",
                        "repo": "repo",
                        "target": "//:demo",
                        "edit": "Demo.java",
                    }
                },
                "lanes": {"x": ["stock", "banda"]},
            },
            "date": "today",
            "revision": "current",
            "banda": {"version": "new"},
            "trials": [],
        }
        for i, (s, b) in enumerate([(100, 50), (200, 40), (300, 600)], start=1):
            for lane, duration in [("stock", s), ("banda", b)]:
                row = {
                    "elapsed_ns": duration,
                    "tree_peak_rss": 1000,
                    "server_peak_rss": 500,
                }
                self.data["trials"].append(
                    {
                        "project": "x",
                        "lane": lane,
                        "round": i,
                        "phases": {key: row for key in report.PHASES},
                        "output": {
                            "classes": 1,
                            "class_names": "class",
                            "class_bytes": "bytecode",
                        },
                    }
                )

    def test_paired_median_and_trend_compatibility(self):
        previous = copy.deepcopy(self.data)
        previous["revision"] = "prior"
        summary, errors = report.render(self.data, previous)
        self.assertFalse(errors)
        self.assertIn("2.00×", summary)  # A ratio of medians would give 4x.
        self.assertIn("[0.50–5.00]", summary)
        self.assertIn("+0.0%", summary)
        previous["config"]["host"]["cpu"] = "other"
        self.assertIn("Trend omitted", report.render(self.data, previous)[0])

    def test_incomplete_or_mismatched_pairs_are_excluded(self):
        for key in ("class_names", "class_bytes"):
            data = copy.deepcopy(self.data)
            data["trials"][3]["output"][key] = "different"
            self.assertTrue(report.render(data)[1])
        self.data["trials"].pop()
        summary, errors = report.render(self.data)
        self.assertTrue(errors)
        self.assertNotIn("2.00×", summary)

    def test_different_rotation_excludes_history(self):
        self.data["config"]["lanes"]["second"] = ["stock", "banda"]
        previous = copy.deepcopy(self.data)
        lanes = previous["config"]["lanes"]
        lanes["x"] = lanes.pop("x")
        self.assertIn("Trend omitted", report.render(self.data, previous)[0])

    def test_elide_kotlin_requires_equal_public_signatures(self):
        config = self.data["config"]
        config["projects"]["dagger"] = config["projects"].pop("x")
        config["lanes"] = {"dagger": ["stock", "elide"]}
        for row in self.data["trials"]:
            row["project"] = "dagger"
            row["output"]["api"] = "same"
            if row["lane"] == "banda":
                row["lane"] = "elide"
                row["output"]["class_names"] = "without-adapter"
                row["routes"] = row["target_routes"] = {"elide": 2, "stock": 0}
        prior = copy.deepcopy(self.data)
        prior["trials"][1]["routes"] = {"elide": 2, "stock": 1}
        summary, errors = report.render(self.data, prior)
        self.assertFalse(errors)
        self.assertIn("routes elide / elide", summary)
        self.assertIn(" — | — |", summary)
        self.data["trials"][1]["output"]["api"] = "different"
        self.assertIn("API mismatch", report.render(self.data)[1][0])


if __name__ == "__main__":
    unittest.main()
