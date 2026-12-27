"""Offline checks for the manual version matrix, including the RC channel."""

import hashlib
import os
from pathlib import Path
import runpy
import subprocess
import tempfile
import unittest
from unittest.mock import patch

import release_matrix as matrix
import version

HERE = Path(__file__).resolve().parent


class ReleaseMatrixTest(unittest.TestCase):
    def test_opt_in(self):
        self.assertEqual(version.BOOTSTRAP, "9.4.0")
        self.assertEqual(matrix.plan()["versions"], [version.BOOTSTRAP])
        with self.assertRaises(ValueError):
            matrix.plan(line="7")
        plan = matrix.plan(expanded=True)
        versions = plan["versions"]
        self.assertEqual([v.split(".")[0] for v in versions], ["7", "8", "9", "10"])
        self.assertRegex(versions[-1], r"^10\.\d+\.\d+rc[1-9]\d*$")
        self.assertEqual(
            plan["native"]["include"],
            [{"version": v, "target": t} for v in versions for t in matrix.LINUX],
        )
        self.assertEqual(
            matrix.plan(True, "10", "linux-arm64")["native"]["include"],
            [{"version": versions[-1], "target": "linux-arm64"}],
        )

    def test_pins(self):
        for key, pin in version.PINS.items():
            with self.subTest(version=key):
                self.assertRegex(key, r"^\d+\.\d+\.\d+(rc[1-9]\d*)?$")
                self.assertRegex(pin["commit"], r"^[0-9a-f]{40}$")
                self.assertEqual(
                    set(pin["sha256"]),
                    {
                        "linux-x86_64",
                        "linux-arm64",
                        "darwin-arm64",
                        "darwin-x86_64",
                        "windows-x86_64",
                    },
                )
                for digest in [pin["source_sha256"], *pin["sha256"].values()]:
                    self.assertRegex(digest, r"^[0-9a-f]{64}$")

    def test_download_paths(self):
        self.assertEqual(
            matrix.binary_url("10.0.0rc5", "windows-x86_64"),
            "https://releases.bazel.build/10.0.0/rc5/bazel-10.0.0rc5-windows-x86_64.exe",
        )
        self.assertEqual(
            matrix.binary_url("7.7.3", "linux-x86_64"),
            "https://releases.bazel.build/7.7.3/release/bazel-7.7.3-linux-x86_64",
        )

    def test_wrong_digest_never_installed(self):
        def write(command, check):
            Path(command[-2]).write_bytes(b"upstream")

        with (
            tempfile.TemporaryDirectory() as tmp,
            patch.object(subprocess, "run", write),
        ):
            file = Path(tmp) / "bin/bazel"
            with self.assertRaisesRegex(SystemExit, "SHA-256 mismatch"):
                matrix.download("url", "0" * 64, file)
            self.assertFalse(file.exists())
            matrix.download("url", hashlib.sha256(b"upstream").hexdigest(), file)
            self.assertEqual(file.read_bytes(), b"upstream")

    def test_selected_stock_is_separate_from_bootstrap(self):
        selected = matrix.plan(True, "10")["versions"][0]
        with (
            tempfile.TemporaryDirectory() as tmp,
            patch("builtins.print"),
            patch.object(matrix, "host_name", return_value="linux-x86_64"),
            patch.object(
                matrix, "download", side_effect=lambda url, digest, path: path.touch()
            ) as fetch,
            patch.object(
                subprocess,
                "check_output",
                side_effect=[f"bazel {selected}", f"bazel {version.BOOTSTRAP}"],
            ),
        ):
            root = Path(tmp)
            for name in ("bin", "bootstrap"):
                (root / name).mkdir()
            matrix.fetch(root, selected)
            stock, bootstrap, source = [c.args for c in fetch.call_args_list]
            self.assertEqual(stock[2], root / "bin/bazel")
            self.assertEqual(bootstrap[2], root / "bootstrap/bazel")
            self.assertIn(selected, stock[0])
            self.assertIn(version.BOOTSTRAP, bootstrap[0])
            self.assertTrue(source[0].endswith(version.PINS[selected]["commit"]))
            self.assertEqual(source[1], version.PINS[selected]["source_sha256"])

    def test_version_label_rejects_unpinned_targets(self):
        with patch.dict(os.environ, BANDA_QUALIFY_BAZEL="latest"):
            with self.assertRaisesRegex(SystemExit, "Missing Bazel pins"):
                runpy.run_path(str(HERE / "version.py"))
        selected = matrix.plan(True, "8")["versions"][0]
        with patch.dict(os.environ, BANDA_QUALIFY_BAZEL=selected):
            values = runpy.run_path(str(HERE / "version.py"))
            self.assertEqual(values["BOOTSTRAP"], version.BOOTSTRAP)
            self.assertEqual(
                values["LABEL"], f"{selected}-trufflestar.{version.REVISION}"
            )

    def test_target_install_outside_bootstrap_workspace(self):
        install = runpy.run_path(str(HERE / "build-bazel"))["target_install"]
        with (
            tempfile.TemporaryDirectory() as tmp,
            patch.object(
                subprocess, "check_output", return_value="/install\n"
            ) as command,
        ):
            root = Path(tmp)
            self.assertEqual(install(root), Path("/install"))
            args = command.call_args.args[0]
            self.assertIn("--batch", args)
            self.assertIn("--ignore_all_rc_files", args)
            self.assertEqual(args[-2:], ["info", "install_base"])
            self.assertEqual(command.call_args.kwargs["cwd"], root / "stock")

    def test_different_version_requires_verified_bootstrap(self):
        command = runpy.run_path(str(HERE / "build-bazel"))["bootstrap_command"]
        with (
            patch.dict(command.__globals__, VERSION="8.9.0"),
            patch.dict(os.environ, BANDA_BOOTSTRAP_BAZEL=str(HERE / "stock")),
            patch.object(
                subprocess, "check_output", return_value="bazel 8.9.0"
            ) as output,
        ):
            with self.assertRaisesRegex(SystemExit, "to build TruffleStar"):
                command()
            output.return_value = f"bazel {version.BOOTSTRAP}"
            self.assertEqual(command(), [str(HERE / "stock")])

    def test_preflight_rejects_mismatched_archive(self):
        with tempfile.TemporaryDirectory() as tmp:
            archive = Path(tmp) / "source.tar.gz"
            archive.write_bytes(b"other version")
            result = subprocess.run(
                [
                    str(HERE / "build-bazel"),
                    "--check-patches",
                    "--bazel-archive",
                    archive,
                ],
                capture_output=True,
                text=True,
            )
            self.assertNotEqual(result.returncode, 0)
            self.assertIn(
                f"SHA-256 mismatch for Bazel {version.VERSION} sources", result.stderr
            )
