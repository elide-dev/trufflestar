"""Offline idle-window and CodSpeed checks. Never start a daemon or profiler."""

from contextlib import contextmanager
from importlib.machinery import SourceFileLoader
from importlib.util import module_from_spec, spec_from_loader
import json
from pathlib import Path
import sys
import tempfile
from types import SimpleNamespace
import unittest
from unittest.mock import patch

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE))
spec = spec_from_loader("idle", SourceFileLoader("idle", str(HERE / "idle")))
idle = module_from_spec(spec)
spec.loader.exec_module(idle)
ON, OFF = idle.FLAGS


class IdleTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.folder = Path(temp.name)
        self.servers = {}
        self.logs = {}
        for pid, flag in enumerate(idle.FLAGS, 100):
            work = self.folder / flag
            server = work / "output/server"
            server.mkdir(parents=True)
            (server / "server.pid.txt").write_text(str(pid))
            self.servers[flag] = (work, pid)
            self.logs[flag] = work / "output/java.log"
            self.logs[flag].write_text("[Idle GC] from a previous command\n")

    def window(self, *markers):
        def resume():
            with self.logs[ON].open("a") as log:
                log.write("251231 23:59:59.777:I [Idle GC] from earlier\n")
                log.write("260101 00:00:15.777:I [Idle GC] after idle window\n")
            for flag in markers:
                with self.logs[flag].open("a") as log:
                    log.write("260101 00:00:10.123:I [Idle GC] used: 100MB -> 90MB\n")

        counters = [(100, 300, 95), (90, 50, 80), (70, 500, 55), (91, 50, 82)]
        with (
            patch.object(idle.time, "sleep") as sleep,
            patch.object(
                idle.time,
                "time_ns",
                side_effect=[1767225600 * 10**9, 1767225612 * 10**9],
            ),
            patch.object(idle, "darwin_task", side_effect=counters),
        ):
            rows, _ = idle.idle_window(self.servers, resume)
            sleep.assert_called_once_with(12)
            return rows

    def test_window_excludes_old_markers(self):
        rows = self.window(ON)
        self.assertEqual(rows[ON]["resident_bytes_delta"], -30)
        self.assertEqual(rows[ON]["phys_footprint_after"], 55)
        self.assertEqual(rows[ON]["idle_instructions"], 200)
        self.assertEqual(rows[OFF]["idle_instructions"], 0)
        for markers in ((), (OFF,), (ON, OFF), (ON, ON)):
            with self.assertRaisesRegex(ValueError, "Idle GC"):
                self.window(*markers)

    def test_missing_counters_or_restarted_server(self):
        work, pid = self.servers[ON]
        with patch.object(idle, "darwin_task", return_value=(100, 0, 10)):
            with self.assertRaisesRegex(ValueError, "counters"):
                idle.snapshot(work, pid)
            with self.assertRaisesRegex(ValueError, "changed"):
                idle.snapshot(work, pid + 1)

    def test_resume_uses_one_command_per_pid(self):
        (self.folder / "results").mkdir()
        stats = dict(
            rounds=1, warmup_iters=0, iter_per_round=1, median_ns=10, mean_ns=10
        )
        results = {
            "instrument": {"type": "walltime"},
            "benchmarks": [dict(name=n, uri=n, stats=stats) for n in idle.FLAGS],
        }
        meta = {
            "integration": ["exec-harness"],
            "uri_by_ts": [[21, ON], [41, OFF]],
            "markers": [
                {"SampleStart": 9},
                {"RoundStart": 10},
                {"RoundEnd": 20},
                {"SampleStart": 29},
                {"RoundStart": 30},
                {"RoundEnd": 40},
            ],
        }
        (self.folder / "walltime.metadata").write_text(json.dumps(meta))
        samples = {
            ON: [(0, 2, 5), (11, 2, 10), (21, 2, 70)],
            OFF: [(0, 2, 5), (31, 2, 30), (41, 2, 40)],
        }
        result = self.folder / "results/run.json"
        result.write_text(json.dumps(results))
        rows = idle.summarize(self.folder, samples, single=True)
        self.assertEqual([r["daemon_instructions"] for r in rows], [60, 10])
        stats["warmup_iters"] = 1
        result.write_text(json.dumps(results))
        with self.assertRaisesRegex(ValueError, "without warmup"):
            idle.summarize(self.folder, samples, single=True)

    def test_pair_cleanup_even_on_stale_output(self):
        args = SimpleNamespace(output=self.folder, binary="banda")
        closed = []

        @contextmanager
        def fake_project(args, work, startup):
            flag = startup[-1]
            (work / "daemon").write_text(str(self.servers[flag][1]))
            (work / "expected").write_text("module-0|build-0|paths")
            (work / "bazel-bin").mkdir(exist_ok=True)
            command = ["bash", "script"]
            try:
                yield (
                    work,
                    {"TruffleCEL / BUILD": command, "TruffleCEL / module": command},
                )
            finally:
                closed.append(flag)

        def fake_run(command, **kwargs):
            if command[0] != "codspeed":
                return
            self.assertIn("--skip-upload", command)
            self.assertIn("--enable-profiler", command)
            config = json.loads(command[3].read_text())
            self.assertEqual(
                config["options"],
                {"warmup-time": "0s", "min-rounds": 1, "max-rounds": 1},
            )
            self.assertEqual([b["name"] for b in config["benchmarks"]], [OFF, ON])

        stats = [
            dict(name=f, median_ns=10, daemon_instructions=20, max_sample_gap_ns=3)
            for f in (OFF, ON)
        ]
        with (
            patch.object(idle, "project_cases", fake_project),
            patch.object(
                idle,
                "idle_window",
                side_effect=lambda servers, resume: ({ON: {}, OFF: {}}, resume()),
            ),
            patch.object(idle, "collect", lambda pids, run: run()),
            patch.object(idle.subprocess, "run", side_effect=fake_run) as run,
            patch.object(idle, "summarize", return_value=stats),
            patch.object(idle, "snapshot", return_value=(100, 50, 25)),
        ):
            for flag in idle.FLAGS:
                output = self.folder / flag[2:] / "bazel-bin"
                output.mkdir(parents=True)
                (output / "ts-result.txt").write_text("module-0|build-0|paths")
            with self.assertRaisesRegex(ValueError, "stale module edit"):
                idle.pair(args, self.folder, 1)
            self.assertEqual(run.call_count, 9)
            self.assertEqual(closed, [ON, OFF])


if __name__ == "__main__":
    unittest.main()
