"""Test the upstream protocol with small local fixtures."""

import copy
import io
import json
from pathlib import Path
import re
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
    def test_public_central_rewrites_preserve_the_original_download(self):
        lines = runner.DOWNLOADER.read_text().splitlines()
        rules = [line.split() for line in lines if line.startswith("rewrite ")]
        self.assertEqual(len(rules), 2)
        (_, pattern, first), (_, fallback, original) = rules
        self.assertEqual(pattern, fallback)
        self.assertEqual(first, "https://maven.pkg.st/$2")
        self.assertEqual(original, "https://$1/maven2/$2")
        for host in ("repo1.maven.org", "repo.maven.apache.org"):
            path = "example/artifact/1.2.3/artifact-1.2.3.jar"
            match = re.fullmatch(pattern, f"{host}/maven2/{path}")
            self.assertEqual(match.groups(), (host, path))
        for url in (
            "maven.elide.dev/maven2/lib.jar",
            "repo1-maven.org/maven2/lib.jar",
            "repo1.maven.org/maven2/lib.jar?query=1",
            "repo.maven.apache.org/other/lib.jar",
        ):
            self.assertIsNone(re.fullmatch(pattern, url))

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
        events.append(
            {
                "progress": {
                    "stderr": "[elide-javabuilder] timing: compile 67 ms, outputs and deps 2 ms\n"
                }
            }
        )
        path.write_text("".join(json.dumps(e) + "\n" for e in events))
        row = runner.events(path, jar.name)
        self.assertEqual(row["elide_javac_ms"], [{"compile": 67, "outputs_deps": 2}])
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

    def test_worker_protobuf_scope(self):
        consumers = {}
        action = {
            "type": "Javac",
            "label": next(iter(runner.PROTO_LABELS)),
            "commandLine": [
                "external/+http_file+banda_worker_protobuf_4362/file/protobuf-java-4.36.2-ijar.jar"
            ],
        }
        runner.worker_runtime(action, consumers)
        self.assertEqual(consumers, {action["label"]: "4.36.2"})
        for kind in ("Javac", "Turbine", "KotlinCompile", "ElideKotlinc"):
            with self.subTest(kind=kind), self.assertRaisesRegex(ValueError, "leaked"):
                runner.worker_runtime(
                    dict(action, type=kind, label="//:app"), consumers
                )
        with self.assertRaisesRegex(ValueError, "Unknown"):
            runner.worker_runtime(
                dict(
                    action,
                    commandLine=[
                        "banda_worker_protobuf_400/file/protobuf-java-4.0.0.jar"
                    ],
                ),
                consumers,
            )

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
                    "elapsed_ns": duration * 1_000_000,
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
        self.assertIn("| Banda | cold | 1/1 | 0/1 | 0/1 |", summary)
        self.assertNotIn("rules_elide", summary)
        previous["config"]["host"]["cpu"] = "other"
        self.assertIn("Trend omitted", report.render(self.data, previous)[0])

    def test_server_only_rss_including_legacy_inputs(self):
        for t in self.data["trials"]:
            for row in t["phases"].values():
                row["server_peak_rss"] = (
                    30 if t["lane"] == "stock" else 20
                ) * report.MIB
                row["tree_peak_rss"] = 99999 * report.MIB
        summary, errors = report.render(self.data, self.data)
        self.assertFalse(errors)
        self.assertIn("30 → 20 | -10 |", summary)
        self.assertIn("| Banda | hot | 1/1 | 1/1 | 1/1 |", summary)
        self.assertNotIn("99999", summary)
        self.assertNotIn("tree rss", summary.lower())

    def test_no_counts_on_partial_runs(self):
        self.data["trials"].pop()
        summary, errors = report.render(self.data)
        self.assertTrue(errors)
        self.assertNotIn("Targets ahead", summary)

    def test_cosmo_pairs_against_native_payload_and_checks_compiler_parity(self):
        config = self.data["config"]
        config.update(control="banda", stock=None, lanes={"x": ["banda", "cosmo"]})
        for row in self.data["trials"]:
            row["lane"] = "banda" if row["lane"] == "stock" else "cosmo"
            for phase in row["phases"].values():
                phase.update(routes={}, target_routes={})
        summary, errors = report.render(self.data)
        self.assertFalse(errors)
        self.assertIn("native Banda → candidate", summary)
        self.assertIn("| Cosmo | warm | 1/1 |", summary)
        self.assertNotIn("Banda + Elide", summary)
        candidate = self.data["trials"][1]
        candidate["phases"]["warm"]["routes"]["elide"] = 1
        self.assertIn("compiler routes differ", report.render(self.data)[1][0])
        candidate["output"]["class_bytes"] = "different"
        self.assertIn("compiler class bytes differ", report.render(self.data)[1][0])

    def test_threshold_experiment_does_not_trend_against_defaults(self):
        prior = copy.deepcopy(self.data)
        self.data["config"]["banda_first_tier_threshold"] = 5000
        summary, errors = report.render(self.data, prior)
        self.assertFalse(errors)
        self.assertIn("FirstTierCompilationThreshold=5000", summary)
        self.assertIn("Trend omitted", summary)
        self.assertNotIn("Experimental settings", report.render(prior)[0])

    def test_native_outputs_must_match(self):
        self.data["config"]["projects"]["x"]["archive"] = "libtest.a"
        for t in self.data["trials"]:
            t["output"] = {
                "objects": 5,
                "object_names": "test.o",
                "object_bytes": "abc",
            }
        text, errors = report.render(self.data)
        self.assertFalse(errors)
        self.assertIn("5 objects", text)
        for key in ("objects", "object_bytes", "object_names"):
            data = copy.deepcopy(self.data)
            data["trials"][1]["output"][key] = "different"
            self.assertTrue(report.render(data)[1])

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

    def kotlin_trials(self, control="stock"):
        config = self.data["config"]
        config["projects"]["dagger"] = config["projects"].pop("x")
        config["control"] = control
        config["lanes"] = {"dagger": [control, "elide"]}
        for row in self.data["trials"]:
            row["project"] = "dagger"
            row["output"]["api"] = "same"
            row["lane"] = control if row["lane"] == "stock" else "elide"
            elide = row["lane"] != "stock"
            row["routes"] = row["target_routes"] = {
                "elide": 2 if elide else 0,
                "stock": 0 if elide else 2,
            }
            for phase, entry in row["phases"].items():
                routes = {
                    k: n // 2 if phase != "hot" else 0 for k, n in row["routes"].items()
                }
                row["phases"][phase] = dict(entry, routes=routes, target_routes=routes)

    def test_elide_kotlin_allows_different_bytes_across_compilers(self):
        self.kotlin_trials()
        self.data["trials"][1]["output"]["class_bytes"] = "other compiler"
        prior = copy.deepcopy(self.data)
        prior["trials"][1]["routes"] = {"elide": 2, "stock": 1}
        summary, errors = report.render(self.data, prior)
        self.assertFalse(errors)
        self.assertIn("same names, different class bytes", summary)
        self.assertIn("matching public JVM signatures", summary)
        self.assertIn("routes elide / elide", summary)
        self.assertIn(" — | — |", summary)

    def test_elide_kotlin_requires_class_names_and_public_signatures(self):
        self.kotlin_trials()
        for key, reason in (
            ("class_names", "class names differ"),
            ("api", "API mismatch"),
        ):
            with self.subTest(key=key):
                data = copy.deepcopy(self.data)
                data["trials"][3]["output"][key] = "different"
                summary, errors = report.render(data)
                self.assertIn(reason, errors[0])
                self.assertNotIn("2.00×", summary)

    def test_worker_control_requires_identical_class_bytes(self):
        self.kotlin_trials("elide-defaults")
        self.data["trials"][3]["output"]["class_bytes"] = "different"
        summary, errors = report.render(self.data)
        self.assertIn("compiler class bytes differ", errors[0])
        self.assertNotIn("2.00×", summary)

    def test_worker_comparison_rejects_different_compiler_routes(self):
        self.kotlin_trials("elide-defaults")
        self.data["trials"][0]["phases"]["warm"]["target_routes"] = {
            "elide": 0,
            "stock": 1,
        }
        summary, errors = report.render(self.data)
        self.assertIn("warm compiler routes differ", errors[0])
        self.assertNotIn("2.00×", summary)

    def test_worker_control_labels_and_paired_median(self):
        self.kotlin_trials("elide-defaults")
        summary, errors = report.render(self.data)
        self.assertFalse(errors)
        self.assertIn("Elide defaults → candidate medians", summary)
        self.assertNotIn("stock vs", summary)
        self.assertIn("matching class bytes", summary)
        for phase in report.PHASES:
            self.assertIn(
                f"| Tuned Elide | {phase} | 200.0 → 50.0 | 2.00× [0.50–5.00] |",
                summary,
            )


if __name__ == "__main__":
    unittest.main()
