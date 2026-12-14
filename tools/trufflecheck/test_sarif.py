"""Regression controls for the compiler-to-code-scanning handoff."""

from pathlib import Path
import tempfile
import unittest

from sarif import analyze


URI = "src/main/java/dev/trufflestar/Example.java"
RULE = "TruffleNodeChildren"


def events(stderr="", success=False):
    target = {
        "id": {"targetCompleted": {"label": "//:starlark"}},
        "completed": {"success": True},
    }
    failure = {"action": {"label": "//:starlark", "type": "Javac", "exitCode": 1}}
    return [
        {"progress": {"stderr": stderr[:24]}},
        {"progress": {"stderr": stderr[24:]}},
        target if success else failure,
        {"finished": {"exitCode": {"name": "SUCCESS" if success else "BUILD_FAILURE"}}},
        {"lastMessage": True},
    ]


class SarifTest(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name)
        (self.root / "BUILD.bazel").write_text(f'["-Xep:{RULE}:ERROR"]\n')
        (self.root / URI).parent.mkdir(parents=True)
        (self.root / URI).write_text("// one\nNode x;\nNode x;\n")

    def test_clean_run_requires_successful_language_target(self):
        clean = events(success=True)
        run = analyze(clean, 0, self.root)["runs"][0]
        self.assertEqual(run["results"], [])
        self.assertEqual(run["tool"]["driver"]["name"], "Trufflecheck")
        self.assertEqual(run["tool"]["driver"]["rules"][0]["id"], RULE)
        for incomplete in (clean[:-1], clean[3:], []):
            with self.assertRaises(ValueError):
                analyze(incomplete, 0, self.root)

    def test_action_failure_and_stable_fingerprints(self):
        def diagnostic(line):
            return f"{self.root}/{URI}:{line}: error: [{RULE}] missing @Child\n"

        text = diagnostic(2) + diagnostic(3)
        run = analyze(events(text + text), 1, self.root)["runs"][0]
        self.assertEqual(len(run["results"]), 2)
        first, second = run["results"]
        self.assertEqual(first["ruleId"], RULE)
        self.assertEqual(first["level"], "error")
        location = first["locations"][0]["physicalLocation"]
        self.assertEqual(location["artifactLocation"]["uri"], URI)
        self.assertEqual(location["region"]["startLine"], 2)
        self.assertNotEqual(first["partialFingerprints"], second["partialFingerprints"])
        moved = analyze(events(diagnostic(3)), 1, self.root)["runs"][0]["results"][0]
        self.assertEqual(first["partialFingerprints"], moved["partialFingerprints"])

    def test_failed_or_partial_scans_never_report_clean(self):
        wrong = events(f"{URI}:2: error: [{RULE}] missing @Child\n")
        wrong[2]["action"]["label"] = "//:other"
        for failure in (
            wrong,
            events(),
            events("ordinary javac error"),
            events()[:-1],
            [],
        ):
            self.assertIsNone(analyze(failure, 1, self.root))

    def test_ignore_unrelated_output(self):
        text = (
            f"external/Other.java:2: error: [{RULE}] ignored\n"
            f"{URI}:1: warning: [Other] ignored\n"
            f"{URI}:2:12: warning: [{RULE}] missing child\n"
            f"{URI}:3: Note: [{RULE}] note\n"
        )
        results = analyze(events(text), 1, self.root)["runs"][0]["results"]
        self.assertEqual([r["level"] for r in results], ["warning", "note"])


if __name__ == "__main__":
    unittest.main()
