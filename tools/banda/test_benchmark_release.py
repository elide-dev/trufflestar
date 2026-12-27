"""Offline checks for the published benchmark's trust boundary."""

import json
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

import benchmark_release as replay


class ReleaseTest(unittest.TestCase):
    def test_replay_requests_and_reports_retention_for_both_fixtures(self):
        calls = []

        def run(command, check):
            self.assertTrue(check)
            if command[1].name == "bench-build":
                self.assertIn("--retention", command)
                path = command[command.index("--json") + 1]
                host = dict(cpu="cpu", kernel="os", sha256={})
                data = {"metadata": host} if "--release" in command else host
                path.write_text(json.dumps(data))
            calls.append((command[1].name, command[-1].name))

        with (
            tempfile.TemporaryDirectory() as tmp,
            patch.object(replay.matrix, "host_name", return_value="darwin-arm64"),
            patch.object(replay.matrix, "fetch"),
            patch.object(replay.matrix, "download"),
            patch.object(replay, "release", return_value=Path("banda")),
            patch.object(replay.subprocess, "run", side_effect=run),
            patch("builtins.print"),
        ):
            replay.replay(Path(tmp), Path(tmp) / "results", "new", "old")
        self.assertEqual(
            calls,
            [
                (tool, path)
                for path in ("build.json", "edits.json")
                for tool in ("bench-build", "report-bench")
            ],
        )

    def test_rejects_unpinned_and_unrelated_versions(self):
        with patch.object(replay.matrix, "download") as fetch:
            for tag in ("../main", "v8.9.0-trufflestar.7", "v9.4.0-trufflestar.100000"):
                with self.assertRaises((ValueError, FileNotFoundError)):
                    replay.release(Path("."), tag, "darwin-arm64")
            fetch.assert_not_called()

    def test_digest_and_release_label(self):
        tag = "v9.4.0-trufflestar.7"
        asset = "bazel-9.4.0-trufflestar-native-darwin-arm64"
        pin = (replay.HERE / "pins" / tag).read_text().strip()

        def download(url, sha, path):
            path.parent.mkdir(exist_ok=True)
            if url.endswith("SHA256SUMS"):
                self.assertEqual(sha, pin)
                path.write_text(f"{'a' * 64}  {asset}.sbom.json\n{'b' * 64}  {asset}\n")
            else:
                self.assertTrue(url.endswith("/" + asset))
                self.assertEqual(sha, "b" * 64)
                path.touch()

        with (
            tempfile.TemporaryDirectory() as tmp,
            patch.object(replay.matrix, "download", side_effect=download),
            patch.object(replay.subprocess, "check_output", return_value="bazel 9.4.0"),
        ):
            with self.assertRaisesRegex(ValueError, "Wrong build label"):
                replay.release(Path(tmp), tag, "darwin-arm64")
