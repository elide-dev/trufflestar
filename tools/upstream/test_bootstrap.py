"""Exercise the release replay and macOS build paths without network access."""

from contextlib import redirect_stderr
from io import StringIO
import os
from pathlib import Path
import runpy
import sys
import tarfile
from tempfile import TemporaryDirectory
import unittest
from unittest.mock import patch


class BootstrapTest(unittest.TestCase):
    def setUp(self):
        tmp = TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name).resolve()
        # A runner normally executes this as a separate process.
        with patch.object(sys, "path", list(sys.path)):
            self.ci = runpy.run_path(str(Path(__file__).with_name("bootstrap-ci")))

    def test_qualification_separates_stock_and_bootstrap(self):
        target = "8.9.0"
        candidate = self.root / "bin/bazel-native"
        bootstrap = self.root / "bootstrap/bazel"
        with (
            patch.dict(os.environ, {}, clear=True),
            patch.object(self.ci["release_matrix"], "fetch") as fetch,
            patch.dict(
                self.ci["build_macos"].__globals__, {"unpack": lambda *args: None}
            ),
            patch("subprocess.run") as run,
        ):
            self.ci["build_macos"](self.root, candidate, target)
            fetch.assert_called_once_with(self.root, target)
            self.assertEqual(os.environ["BANDA_QUALIFY_BAZEL"], target)
            self.assertEqual(os.environ["BANDA_BOOTSTRAP_BAZEL"], str(bootstrap))
            self.assertEqual(
                os.environ["BANDA_STOCK_BAZEL"], str(self.root / "bin/bazel")
            )
            build, shutdown = run.call_args_list
            flags = build.args[0]
            for flag in ("--pgo", "--ee", "--optimize-client", "--release-files"):
                self.assertIn(flag, flags)
            self.assertEqual(flags[flags.index("--output") + 1], candidate)
            self.assertEqual(shutdown.args[0], [bootstrap, "shutdown"])

    def test_mac_jdk_bundle_with_leading_dot(self):
        def download(url, checksum, dest):
            with tarfile.open(dest, "w:gz") as out:
                out.addfile(tarfile.TarInfo("./jdk-25.0.2.jdk/Contents/Home/bin/java"))

        with patch.object(self.ci["release_matrix"], "download", side_effect=download):
            self.ci["install_jdk"](self.root, "macos-arm64")
        self.assertTrue(
            (self.ci["jdk_home"](self.root, "macos-arm64") / "bin/java").is_file()
        )

    def test_published_replay_uses_the_selected_release_label(self):
        bench = Path(__file__).with_name("bench")
        argv = [
            str(bench),
            "--jdk",
            "jdk",
            "--stock",
            "stock",
            "--banda",
            "bazel",
            "--output",
            str(self.root / "trial"),
            "--release-tag",
        ]
        with patch.object(sys, "path", list(sys.path)):
            arguments = runpy.run_path(str(bench))["arguments"]
        tag = "v9.4.0-trufflestar.7"
        with patch.object(sys, "argv", [*argv, tag]):
            self.assertEqual(arguments().label, tag[1:])
        for invalid in ("../main", "v9.3.3-trufflestar.5", "v9.4.0-trufflestar.99999"):
            with (
                patch.object(sys, "argv", [*argv, invalid]),
                redirect_stderr(StringIO()) as output,
                self.assertRaises(SystemExit),
            ):
                arguments()
            self.assertIn("expected a pinned release", output.getvalue())

    def test_cosmo_compares_every_project_with_its_native_payload(self):
        bench = Path(__file__).with_name("bench")
        args = [
            str(bench),
            "--jdk",
            "jdk",
            "--banda",
            "bazel",
            "--output",
            str(self.root / "trial"),
            "--compare-cosmo",
            "banda.com",
            "--cosmo-sha256",
            "a" * 64,
        ]
        with patch.object(sys, "path", list(sys.path)), patch.object(sys, "argv", args):
            parsed = runpy.run_path(str(bench))["arguments"]()
        self.assertIn("brotli", parsed.project_lanes)
        self.assertIn("guice", parsed.project_lanes)
        self.assertEqual(set(parsed.projects), set(parsed.project_lanes))
        for lanes in parsed.project_lanes.values():
            self.assertEqual(lanes, ["banda", "cosmo"])

    def test_linux_jdk_has_single_top_level_directory(self):
        def download(url, checksum, dest):
            with tarfile.open(dest, "w:gz") as out:
                out.addfile(tarfile.TarInfo("jdk-25.0.2/bin/java"))

        with patch.object(self.ci["release_matrix"], "download", side_effect=download):
            self.ci["install_jdk"](self.root, "linux-amd64")
        self.assertTrue(
            (self.ci["jdk_home"](self.root, "linux-amd64") / "bin/java").is_file()
        )
