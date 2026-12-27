"""Exercise the generated compiler launcher without Bazel or an Elide install."""

import ast
import os
from pathlib import Path
import subprocess
from tempfile import TemporaryDirectory
import unittest


WORKER_OPTIONS = (
    "-XX:JITCompilerThreadCount=2 -XX:JITCompilerInvocationThreshold=100 "
    "-XX:MaxHeapSize=536870912"
)


class WorkerLauncherTest(unittest.TestCase):
    def setUp(self):
        temp = TemporaryDirectory(prefix="worker test ")
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name).resolve()
        binary = Path("rules_elide++elide+elide_linux_amd64/bin/elide")
        self.exec_path = self.root / "external" / binary
        self.runfiles = self.root / "launcher.runfiles"
        self.runfile = self.runfiles / binary
        # Read the actual literal, without evaluating the Starlark rules.
        module = ast.parse(Path(__file__).with_name("workers.bzl").read_text())
        template = next(
            ast.literal_eval(node.value)
            for node in module.body
            if isinstance(node, ast.Assign) and node.targets[0].id == "_LAUNCHER"
        )
        self.launcher = self.root / "worker.sh"
        self.launcher.write_text(
            template % (self.exec_path.relative_to(self.root), binary)
        )
        self.launcher.chmod(0o755)
        self.exec_path.parent.mkdir(parents=True)
        self.exec_path.write_text(
            "#!/usr/bin/env bash\n"
            'printf \'%s\\0\' "$0" "${ELIDE_JVMTOOLS_VM_OPTIONS-}" "$@"\n'
            "exit 37\n"
        )
        self.exec_path.chmod(0o755)

    def check_launch(self, args, expected, *, options="", runfiles=False):
        env = {"PATH": os.environ["PATH"]}
        if runfiles:
            env["RUNFILES_DIR"] = str(self.runfiles)
        result = subprocess.run(
            [self.launcher, *args],
            cwd=self.root,
            env=env,
            capture_output=True,
            timeout=5,
        )
        binary = self.runfile if runfiles else self.exec_path
        self.assertEqual(result.returncode, 37, result.stderr)
        self.assertEqual(result.stderr, b"")
        # Extra launcher output would corrupt the worker's protobuf stream.
        self.assertEqual(
            result.stdout,
            b"\0".join(os.fsencode(arg) for arg in [binary, options, *expected, ""]),
        )

    def test_persistent_javac(self):
        args = ["--safe-close", "javac", "--persistent_worker"]
        self.check_launch(args, [*args, "--classpath-cache"], options=WORKER_OPTIONS)

    def test_persistent_kotlinc_from_runfiles(self):
        self.runfile.parent.mkdir(parents=True)
        self.exec_path.rename(self.runfile)
        args = ["--safe-close", "kotlinc", "--persistent_worker"]
        self.check_launch(args, args, options=WORKER_OPTIONS, runfiles=True)

    def test_rejects_kotlin_one_shot_retry(self):
        result = subprocess.run(
            [self.launcher, "kotlinc", "--jdeps", "demo.jdeps", "--", "Demo.kt"],
            cwd=self.root,
            capture_output=True,
            timeout=5,
        )
        self.assertEqual(result.returncode, 1)
        self.assertIn(b"Unexpected one-shot", result.stderr)
        self.assertEqual(result.stdout, b"")

    def test_java_builder_shim(self):
        args = [
            "-cp",
            "shim files/a.jar:shim files/b.jar",
            "elide.java.builder.Main",
            "--elide=/worker path",
            "--resident_worker",
            "--persistent_worker",
        ]
        jvm = ["-XX:+UseSerialGC", "-XX:TieredStopAtLevel=1", "-Xms16m", "-Xmx256m"]
        self.check_launch(["java", "--", *args], ["java", "--", *jvm, *args])

    def test_other_commands_pass_through(self):
        for args in [
            [],
            ["javac", "--capabilities"],
            ["javac", "--", "-cp", "", "Source file.java"],
            ["--safe-close", "other", "--persistent_worker"],
            ["java", "--", "-cp", "lib/*", "other.Main", "elide.java.builder.Main"],
        ]:
            with self.subTest(args=args):
                self.check_launch(args, args)


if __name__ == "__main__":
    unittest.main()
