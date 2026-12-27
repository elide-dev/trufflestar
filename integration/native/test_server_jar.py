"""Keep the upstream Starlark interpreter out of Banda's runtime inputs."""

from pathlib import Path
import os
import tempfile
import unittest
from unittest.mock import patch
from zipfile import ZipFile

from server_jar import check_evaluator_symbols, check_resolved_programs, prepare_server


class ServerJarTest(unittest.TestCase):
    def test_remove_only_replaced_classes_including_nests_and_versioned_entries(self):
        package = "net/starlark/java/eval/"
        removed = [
            package + name + ".class"
            for name in (
                "Eval",
                "Eval$1",
                "StarlarkFunction",
                "StarlarkFunction$ArgumentProcessor",
            )
        ]
        removed += ["META-INF/versions/25/" + name for name in removed]
        kept = [
            package + "EvalUtils.class",
            package + "EvalException.class",
            package + "Starlark.class",
            "other/Eval.class",
            "build-data.properties",
        ]
        netty = ["io/netty/Handler.class", "META-INF/native/libnetty_test.so"]
        with tempfile.TemporaryDirectory() as tmp:
            work = Path(tmp)
            upstream = work / "A-server.jar"
            with ZipFile(upstream, "w") as jar:
                for entry in removed + kept + netty:
                    jar.writestr(entry, entry.encode())
            for replace in (False, True):
                candidate = prepare_server(upstream, work, replace_netty=replace)
                with ZipFile(candidate) as jar:
                    self.assertEqual(jar.namelist(), kept if replace else kept + netty)
                    for entry in jar.namelist():
                        self.assertEqual(jar.read(entry), entry.encode())
            with ZipFile(upstream) as original:
                self.assertEqual(original.namelist(), removed + kept + netty)

    @patch("server_jar.subprocess.check_output")
    def test_separate_processes_and_classpaths(self, run):
        run.return_value = "budget 1 cancelled\nbudget 2 done\n"
        check_resolved_programs(["java"], "tests", "A-server.jar", "candidate")
        self.assertEqual(
            [(c.args[0][2], c.args[0][-1]) for c in run.call_args_list],
            [
                ("tests" + os.pathsep + "A-server.jar", "stock"),
                ("tests" + os.pathsep + "candidate", "trufflestar"),
            ],
        )

    @patch("server_jar.subprocess.check_output")
    def test_missing_or_divergent_observations_fail_the_build(self, run):
        for stock, actual in (
            ("", ""),
            ("no budgets", "no budgets"),
            ("budget 1 ok", "budget 1 wrong"),
            ("budget 1 ok\nbudget 2 ok", "budget 1 ok"),
            ("budget 1 ok", "budget 1 ok\nbudget 2 ok"),
        ):
            with self.subTest(stock=stock, actual=actual):
                run.side_effect = [stock, actual]
                with self.assertRaises(RuntimeError):
                    check_resolved_programs(
                        ["java"], "tests", "A-server.jar", "candidate"
                    )

    def test_image_symbols(self):
        symbols = "TruffleEvaluator_execute_abc t 1 2\n_EvalUtils_eval_abc T 2 3\n"
        check_evaluator_symbols(symbols)
        for entry in (
            "_Eval_execFunctionBody_5pLX",
            "Eval_execStatements_abc",
            "Eval_eval_abc",
        ):
            with self.assertRaisesRegex(RuntimeError, "Stock Starlark"):
                check_evaluator_symbols(symbols + entry + " t 5 10\n")
        with self.assertRaisesRegex(RuntimeError, "Missing TruffleEvaluator"):
            check_evaluator_symbols(
                "_TruffleEvaluator_execute_abc U\nTruffleEvaluator d 0 10"
            )


if __name__ == "__main__":
    unittest.main()
