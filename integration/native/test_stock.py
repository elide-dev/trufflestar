"""Offline checks for selecting stock Bazel when Banda is installed as bazel."""

import os
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest
from unittest.mock import patch

from stock import stock_bazel
from version import VERSION


class StockBazelTest(unittest.TestCase):
    def test_release_checks_refuse_an_alias_before_any_bazel_command(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            native = root / "native"
            native.touch(mode=0o755)
            os.link(native, root / ("bazel.exe" if os.name == "nt" else "bazel"))
            env = dict(os.environ, PATH=directory, BANDA_STOCK_BAZEL="")
            integration = Path(__file__).resolve().parents[1]
            for script, args in (
                ("bazel/check-query", ["--binary", native, "--compare-stock"]),
                ("bazel/check-workspace", ["--binary", native]),
                ("native/commands/check", [native]),
                ("native/remote/check", [native]),
            ):
                with self.subTest(script=script):
                    result = subprocess.run(
                        [sys.executable, integration / script, *args],
                        capture_output=True,
                        text=True,
                        env=env,
                    )
                    self.assertNotEqual(result.returncode, 0)
                    self.assertIn("same file", result.stderr)
                    self.assertIn("BANDA_STOCK_BAZEL", result.stderr)

    def test_check_wrapper_in_the_selected_workspace(self):
        with (
            tempfile.TemporaryDirectory() as directory,
            patch.object(subprocess, "check_output") as version,
        ):
            work = Path(directory)
            wrapper = Path(sys.executable).absolute()
            with patch.dict(os.environ, BANDA_STOCK_BAZEL=str(wrapper)):
                version.return_value = f"bazel {VERSION}-trufflestar.7\n"
                with self.assertRaisesRegex(SystemExit, "Expected stock"):
                    stock_bazel(work)
                version.assert_called_once_with(
                    [str(wrapper), "--version"], cwd=work, text=True
                )
                (work / ".bazelversion").write_text(f"{VERSION}-trufflestar.7\n")
                with self.assertRaisesRegex(SystemExit, "Expected stock"):
                    stock_bazel(work, project=True)
                version.return_value = "bazel 9.2.0\n"
                (work / ".bazelversion").write_text("9.2.0\n")
                self.assertEqual(stock_bazel(work, project=True), str(wrapper))
                with self.assertRaisesRegex(SystemExit, "Expected stock"):
                    stock_bazel(work)

    def test_explicit_executable_and_release_candidate(self):
        with (
            patch.dict(os.environ, BANDA_STOCK_BAZEL="relative"),
            patch.object(subprocess, "check_output", return_value="bazel 10.0.0rc5\n"),
        ):
            with self.assertRaisesRegex(SystemExit, "absolute"):
                stock_bazel(Path.cwd())
            self.assertEqual(
                stock_bazel(Path.cwd(), executable=sys.executable, version="10.0.0rc5"),
                str(Path(sys.executable).absolute()),
            )
