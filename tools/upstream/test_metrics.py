"""Exercise CodSpeed window checks with synthetic markers and task counters."""

import json
from pathlib import Path
import sys
from tempfile import TemporaryDirectory
import unittest
from unittest.mock import patch

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))

import metrics


class MetricsTest(unittest.TestCase):
    def test_only_samples_daemon(self):
        with (
            patch("metrics.resident_bytes", return_value=512) as read,
            patch("metrics.time.monotonic_ns", return_value=17),
        ):
            self.assertEqual(metrics.sample(42), (17, 42, 512))
            read.assert_called_once_with(42)

    def test_exited_daemon_has_no_sample(self):
        with patch("metrics.resident_bytes", return_value=None):
            self.assertIsNone(metrics.sample(42))

    def setUp(self):
        folder = TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        self.profile = Path(folder.name)
        (self.profile / "results").mkdir()
        self.names = [f"dagger / stock / {phase}" for phase in metrics.PHASES]
        self.benches = [
            {"name": name, "stats": {"rounds": 1, "iter_per_round": 1, "median_ns": 10}}
            for name in self.names
        ]
        self.markers = []
        for start in (10, 30, 50):
            self.markers.extend(
                [
                    {"SampleStart": start - 1},
                    {"RoundStart": start},
                    {"RoundEnd": start + 10},
                    {"SampleEnd": start + 11},
                ]
            )
        # Other processes, setup and between-round peaks must stay outside the result.
        self.samples = [
            (1, 41, 990),
            (12, 42, 50),
            (17, 42, 40),
            (25, 42, 980),
            (36, 42, 42),
            (54, 42, 45),
        ]

    def summarize(self):
        (self.profile / "results/run.json").write_text(
            json.dumps({"instrument": {"type": "walltime"}, "benchmarks": self.benches})
        )
        (self.profile / "walltime.metadata").write_text(
            json.dumps(
                {
                    "integration": ["exec-harness", "1.4.1"],
                    "markers": self.markers,
                }
            )
        )
        return metrics.summarize(self.profile, self.samples, 42, self.names)

    def test_server_peak_and_end(self):
        rows = self.summarize()
        self.assertEqual(
            rows["cold"],
            dict(
                elapsed_ns=10,
                server_peak_rss=50,
                server_end_rss=40,
                samples=2,
                max_gap_ns=5,
            ),
        )
        self.assertEqual(rows["warm"]["server_peak_rss"], 42)
        self.assertEqual(rows["hot"]["server_end_rss"], 45)

    def test_missing_phase_or_restarted_server(self):
        for value in [[], [(17, 43, 10)]]:
            with self.subTest(value=value), self.assertRaisesRegex(ValueError, "cold"):
                self.samples = [(12, 42, 5)] + value if value else []
                self.summarize()

    def test_invalid_windows(self):
        valid = self.markers
        for markers in [
            valid[2:],
            valid[:-4],
            valid + [{"RoundStart": 90}],
            valid[:2] + [{"RoundStart": 11}] + valid[2:],
            valid[:2] + [{"RoundEnd": 10}] + valid[3:],
            valid[:5] + [{"RoundStart": 15}, {"RoundEnd": 25}] + valid[7:],
        ]:
            with self.subTest(markers=markers), self.assertRaises(ValueError):
                self.markers = markers
                self.summarize()

    def test_stats_must_match_window_and_phase(self):
        for key in ("rounds", "iter_per_round", "median_ns"):
            with self.subTest(key=key), self.assertRaises(ValueError):
                self.benches[1]["stats"] = {**self.benches[0]["stats"], key: 2}
                self.summarize()
        self.benches[1]["stats"] = self.benches[0]["stats"]
        self.benches.reverse()
        with self.assertRaises(ValueError):
            self.summarize()


if __name__ == "__main__":
    unittest.main()
