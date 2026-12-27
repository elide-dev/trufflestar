"""Exercise CodSpeed window checks with synthetic markers and task counters."""

import json
from pathlib import Path
import sys
from tempfile import TemporaryDirectory
import unittest
from unittest.mock import Mock, patch

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))

import metrics


class RetentionTest(unittest.TestCase):
    def setUp(self):
        self.pidfile = Mock()
        self.pidfile.read_text.return_value = "42\n"
        self.info = Mock(
            return_value=(
                "server_pid: 42\nused-heap-size: 89MB\ncommitted-heap-size: 100MB\n"
                "gc-count: 3\nused-heap-size-after-gc: 20MB\ngc-count: 7\n"
                "committed-heap-size: 35MB\n"
            )
        )
        self.sleep = self.enterContext(patch("metrics.time.sleep"))
        self.rss = self.enterContext(
            patch("metrics.resident_bytes", side_effect=[300, 320, 200])
        )

    def test_single_request_and_delayed_release(self):
        result = metrics.retention(self.pidfile, 42, self.info)
        self.info.assert_called_once_with(*metrics.GC_KEYS)
        self.sleep.assert_called_once_with(12)
        self.assertEqual(result["rss_before_gc"], 300)
        self.assertEqual(result["rss_after_gc"], 320)
        self.assertEqual(result["rss_after_idle"], 200)
        self.assertEqual(result["gc_count_before"], 3)
        self.assertEqual(result["gc_count_after"], 7)
        self.assertEqual(result["used_heap_after_gc"], "20MB")
        self.assertEqual(result["committed_heap_after_gc"], "35MB")

    def test_reject_unconfirmed_collection(self):
        self.info.return_value = self.info.return_value.replace(
            "gc-count: 7", "gc-count: 3"
        )
        with self.assertRaisesRegex(ValueError, "did not advance"):
            metrics.retention(self.pidfile, 42, self.info)
        self.sleep.assert_not_called()

    def test_reject_changed_order(self):
        self.info.return_value = self.info.return_value.replace(
            "gc-count: 3", "gc-time: 30ms"
        )
        with self.assertRaisesRegex(ValueError, "ordered"):
            metrics.retention(self.pidfile, 42, self.info)

    def test_reject_restarted_server(self):
        self.pidfile.read_text.side_effect = ["42", "42", "43"]
        with self.assertRaisesRegex(ValueError, "server changed"):
            metrics.retention(self.pidfile, 42, self.info)

    def test_reject_missing_rss(self):
        self.rss.side_effect = [300, None]
        with self.assertRaisesRegex(ValueError, "Missing daemon RSS"):
            metrics.retention(self.pidfile, 42, self.info)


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
