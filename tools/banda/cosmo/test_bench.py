"""Offline checks for Cosmo launch measurements and paired summaries."""

from pathlib import Path
from subprocess import CompletedProcess
from tempfile import TemporaryDirectory
from types import SimpleNamespace
import unittest
from unittest.mock import patch
from zipfile import ZipFile

import bench


class BenchTest(unittest.TestCase):
    def setUp(self):
        temp = TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        self.args = SimpleNamespace(
            native=self.root / "bazel",
            cosmo=self.root / "banda.com",
            tag="v9.4.0-trufflestar.7",
        )
        self.args.native.write_bytes(b"native")

    def test_pins_cover_both_files_and_selected_payload(self):
        sums = self.root / "SHA256SUMS"
        pin = bench.digest(self.args.native)
        sums.write_text(f"{pin}  bazel-9.4.0-trufflestar-native-linux-arm64\n")

        def verify(sha):
            return bench.verify(
                self.args.native,
                self.args.cosmo,
                self.args.tag,
                sums,
                sha,
                "linux-arm64",
            )

        with ZipFile(self.args.cosmo, "w") as bundle:
            bundle.writestr("banda/linux-arm64", b"native")
        sha = bench.digest(self.args.cosmo)
        self.assertEqual(verify(sha), {"native": pin, "cosmo": sha})
        with self.assertRaisesRegex(ValueError, "bundle checksum"):
            verify("wrong")
        with ZipFile(self.args.cosmo, "w") as bundle:
            bundle.writestr("banda/linux-arm64", b"another release")
        with self.assertRaisesRegex(ValueError, "payload differs"):
            verify(bench.digest(self.args.cosmo))
        self.args.native.write_bytes(b"another release")
        with self.assertRaisesRegex(ValueError, "native pin"):
            verify(bench.digest(self.args.cosmo))

    def test_shell_launcher_and_untimed_shutdown_on_restart(self):
        pids = iter([42, 43])

        def invoke(argv, **kwargs):
            if argv[-1] == "shutdown":
                self.assertEqual(argv[0], self.args.native)
                return
            self.assertEqual(argv[:2], ["/bin/sh", self.args.cosmo])
            if argv[-1] == "--version":
                return CompletedProcess(argv, 0, b"bazel 9.4.0-trufflestar.7\n")
            self.assertEqual(argv[-1], "//:sample")
            pid = self.root / "out/server/server.pid.txt"
            pid.parent.mkdir(parents=True, exist_ok=True)
            pid.write_text(str(next(pids)))
            return CompletedProcess(argv, 0, b"//:sample\n")

        with (
            patch.object(bench.subprocess, "run", side_effect=invoke) as run,
            self.assertRaisesRegex(ValueError, "changed daemon PID"),
        ):
            bench.trial(
                self.root, self.args, "cosmo", 1, bench.digest(self.args.native)
            )
        self.assertEqual(run.call_count, 4)
        self.assertEqual(run.call_args.args[0][-1], "shutdown")

    def test_installs_once_then_invokes_verified_copy_directly(self):
        work = self.root / "trial"
        work.mkdir()
        installed = work / "bazel"

        def invoke(argv, **kwargs):
            if "--banda-install" in argv:
                self.assertEqual(
                    argv, ["/bin/sh", self.args.cosmo, "--banda-install", installed]
                )
                installed.write_bytes(self.args.native.read_bytes())
                return CompletedProcess(argv, 0, b"")
            if argv[-1] == "shutdown":
                return
            self.assertEqual(argv[0], installed)
            if argv[-1] == "--version":
                return CompletedProcess(argv, 0, b"bazel 9.4.0-trufflestar.7\n")
            pid = work / "out/server/server.pid.txt"
            pid.parent.mkdir(parents=True, exist_ok=True)
            pid.write_text("42")
            return CompletedProcess(argv, 0, b"//:sample\n")

        with patch.object(bench.subprocess, "run", side_effect=invoke) as run:
            trial = bench.trial(
                work, self.args, "installed", 1, bench.digest(self.args.native)
            )
        self.assertEqual(run.call_count, 5)
        self.assertEqual(list(trial["phases"]), ["install", "version", "cold", "hot"])
        self.assertGreater(trial["phases"]["install"]["elapsed_ns"], 0)

    def test_rejects_damaged_install_before_launch(self):
        def damaged(argv, **kwargs):
            argv[-1].write_bytes(b"changed")
            return CompletedProcess(argv, 0, b"")

        with (
            patch.object(bench.subprocess, "run", side_effect=damaged) as run,
            self.assertRaisesRegex(ValueError, "Installed client"),
        ):
            bench.trial(
                self.root, self.args, "installed", 1, bench.digest(self.args.native)
            )
        self.assertEqual(run.call_count, 1)

    def test_all_six_orders_are_balanced(self):
        orders = [bench.order(n) for n in range(1, 7)]
        self.assertEqual(len(set(orders)), 6)
        for cycle in (orders[:3], orders[3:]):
            for i in range(3):
                self.assertEqual({row[i] for row in cycle}, set(bench.LANES))

    def test_rss_window_and_query_output(self):
        pid = self.root / "pid"
        pid.write_text("42")

        def samples(_, run):
            run()
            return [(9, 42, 100), (15, 42, 20), (21, 42, 200)]

        with (
            patch.object(bench, "observe", side_effect=samples),
            patch.object(bench, "monotonic_ns", side_effect=[10, 20, 30, 40]),
            patch.object(
                bench.subprocess,
                "run",
                return_value=CompletedProcess([], 0, b"//:sample\n", b""),
            ),
        ):
            row = bench.measure([], self.root, {}, "//:sample", pid)
            self.assertEqual(row["server_peak_rss"], 20)
            self.assertEqual(row["samples"], 1)
            self.assertEqual(row["elapsed_ns"], 10)
            with self.assertRaisesRegex(ValueError, "Expected"):
                bench.measure([], self.root, {}, "//:other", pid)

    def test_pair_by_round_not_trial_order(self):
        trials = []
        for number, lane, ms in (
            (1, "native", 1),
            (1, "cosmo", 10),
            (1, "installed", 2),
            (2, "cosmo", 20),
            (2, "installed", 10),
            (2, "native", 20),
        ):
            phases = {
                k: {"elapsed_ns": ms * 1_000_000} for k in ("version", "cold", "hot")
            }
            trials.append(dict(round=number, lane=lane, phases=phases))
        result = bench.summary(trials, 2)["cold"]
        self.assertEqual(result["paired_delta_ms"], 4.5)
        self.assertEqual(result["cosmo_over_native"], 5.5)
        self.assertEqual(result["installed_over_native"], 1.25)
        self.assertEqual(result["installed_ms"], 6)
        self.assertEqual(result["installed_paired_delta_ms"], -4.5)
        self.assertIsNone(result["native_server_peak_rss"])
        with self.assertRaisesRegex(ValueError, "paired trials"):
            bench.summary(trials[:-1], 2)
