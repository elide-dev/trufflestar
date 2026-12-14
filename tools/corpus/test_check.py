"""Exercise the corpus gate without a Bazel build or changes to the real baseline."""

from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
import unittest


def row(name, go=True, peg=True, lowered=False):
    return f"{name}\t{'a' * 64}\t{go}\t{peg}\t{lowered}\n".lower()


HEADER = "case\tsha256\tgo\tpeg\tlowered\n"


class GateTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        tools = Path(temp.name) / "tools"
        self.directory = tools / "corpus"
        self.directory.mkdir(parents=True)
        self.baseline = self.directory / "baseline.tsv"
        self.command = self.directory / "check"
        shutil.copy2(Path(__file__).with_name("check"), self.command)
        probe = tools / "probe"
        probe.write_text('#!/bin/sh\ntest "$1" = "--cases" && cat observed.tsv\n')
        probe.chmod(0o755)
        self.observed = Path(temp.name) / "observed.tsv"

    def invoke(self, before, after, promote=False):
        self.baseline.write_text(HEADER + before)
        self.observed.write_text(HEADER + after)
        result = subprocess.run(
            [sys.executable, self.command, *(["--promote"] if promote else [])],
            text=True,
            capture_output=True,
        )
        if result.returncode:
            self.assertEqual(self.baseline.read_text(), HEADER + before)
        return result

    def test_gain_needs_explicit_promotion(self):
        before = row("a") + row("b", go=False)
        after = row("a", lowered=True) + row("b", go=False, peg=False)
        result = self.invoke(before, after)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("--promote", result.stderr)
        result = self.invoke(before, after, promote=True)
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(self.baseline.read_text(), HEADER + after)

    def test_gain_cannot_mask_a_loss(self):
        result = self.invoke(
            row("a", lowered=True) + row("b"),
            row("a") + row("b", lowered=True),
            promote=True,
        )
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("a no longer lowers", result.stderr)

    def test_no_demotion_drift_or_new_invalid_acceptance(self):
        for before, after, reason in [
            (row("a"), row("a", peg=False), "now rejects"),
            (row("a", go=False, peg=False), row("a", go=False), "now accepts"),
            (
                row("a", go=False),
                row("a", go=False, lowered=True),
                "lowered despite rejection",
            ),
            (row("a"), row("a", go=False), "Go decision changed"),
            (row("a"), row("a").replace("a" * 64, "b" * 64), "fixture bytes"),
            (row("a"), row("a") + row("a"), "duplicate case ID"),
            (row("a") + row("b"), row("a"), "b missing"),
            (row("a"), row("a") + row("b"), "b added"),
        ]:
            with self.subTest(before=before, after=after):
                result = self.invoke(before, after, promote=True)
                self.assertNotEqual(result.returncode, 0)
                self.assertIn(reason, result.stderr)


if __name__ == "__main__":
    unittest.main()
