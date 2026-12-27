"""Exercise the isolated Java toolchain overlay without invoking Bazel."""

from pathlib import Path
from tempfile import TemporaryDirectory
from types import SimpleNamespace
import unittest
from unittest.mock import patch

import stack


class StackTest(unittest.TestCase):
    def setUp(self):
        temp = TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        self.module = self.root / "MODULE.bazel"
        self.module.write_text('bazel_dep(name = "rules_java", version = "9.9.0")\n')
        self.build = self.root / stack.PACKAGE / "BUILD.bazel"

    def test_controls_do_not_require_the_overlay(self):
        stock = stack.flags(11, elide=False)
        self.assertIn("--java_language_version=11", stock)
        self.assertIn("--tool_java_language_version=25", stock)
        self.assertIn(
            "--extra_toolchains=@@rules_java++toolchains+local_jdk//:all", stock
        )
        self.assertNotIn("elide", str(stock))
        self.assertEqual(
            stock + ["--extra_toolchains=//banda_upstream_java:elide_definition"],
            stack.flags(11, elide=True),
        )

    def test_tuned_worker_selects_only_the_exec_toolchain(self):
        with patch("stack.host_key", return_value="linux_amd64"):
            stack.prepare(self.root, 11, tuned=True)
        module = self.module.read_text()
        build = self.build.read_text()
        self.assertTrue((self.build.parent / "workers.bzl").is_file())
        self.assertIn('elide = ":native_worker"', build)
        self.assertIn('elide = "@elide_linux_amd64//:elide"', build)
        self.assertIn("resident_workers = 1", build)
        self.assertIn("kotlin = False", build)
        for version, sha256 in stack.WORKER_PROTOBUF.items():
            path = f"com/google/protobuf/protobuf-java/{version}/protobuf-java-{version}.jar"
            self.assertLess(
                module.index("https://maven.pkg.st/" + path),
                module.index(
                    "https://maven-central.storage-download.googleapis.com/maven2/"
                    + path
                ),
            )
            self.assertIn(sha256, module)
            self.assertIn(version, build)
        flags = stack.flags(11, elide=True, tuned=True)
        self.assertIn("--host_features=banda_prebuilt_proto", flags)
        self.assertFalse(any(flag.startswith("--features=") for flag in flags))
        self.assertIn("--extra_toolchains=//banda_upstream_java:exec_java_proto", flags)
        with self.assertRaisesRegex(ValueError, "requires"):
            stack.flags(11, elide=False, tuned=True)

    @patch("stack.host_key", return_value="macos_arm64")
    @patch("subprocess.run")
    @patch("subprocess.check_output")
    def test_install_uses_one_pinned_release(self, check, run, _):
        args = SimpleNamespace(
            repository_cache=None, jdk=self.root, output=self.root, banda="banda"
        )
        check.side_effect = [stack.ELIDE + "+d2261ee4", '{"version": 1}', ""]
        root = stack.install_release(self.root, args)
        self.assertEqual(root.name, "rules_elide++elide+elide_macos_arm64")
        self.assertIn("--repo=@elide_macos_arm64", run.call_args.args[0])
        self.assertIn("--batch", run.call_args.args[0])
        self.assertIn(stack.RULES, self.module.read_text())
        self.assertEqual(
            [call.args[0][1:] for call in check.call_args_list],
            [["--version"], ["javac", "--capabilities"], ["java", "--", "-version"]],
        )
        check.side_effect = ["1.7.0-rc.2"]
        with self.assertRaisesRegex(ValueError, "release"):
            stack.install_release(self.root, args)

    def test_resident_retry_is_not_a_worker_measurement(self):
        with self.assertRaisesRegex(ValueError, "one-shot"):
            stack.routes("[elide-javabuilder] resident worker failed (EOF)")

    def test_java_10_maven_compatibility(self):
        google = 'bazel_dep(name = "google_bazel_common")\n'
        guice = 'bazel_dep(name = "rules_jvm_external", version = "7.2")\n' + google
        # Flogger uses a transitive rules_jvm_external 7.1.
        for source in [guice, google]:
            self.assertIn(
                'single_version_override(module_name = "rules_jvm_external", version = "7.3")',
                stack._module(source),
            )
        closure = 'bazel_dep(name = "google_bazel_common", version = "0.0.1")\n'
        self.assertNotIn("single_version_override", stack._module(closure))

    @patch("platform.system", return_value="Linux")
    @patch("platform.machine", return_value="x86_64")
    def test_ordinary_project(self, *_):
        original = self.module.read_text()
        stack.prepare(self.root, 8)
        module = self.module.read_text()
        self.assertTrue(module.startswith(original))
        self.assertIn(stack.RULES, module)
        self.assertIn(stack.ELIDE, module)
        self.assertIn("sha256-aRoQD5xsSJW65Dy3fiI+2bibdFAXhKGMMrvtu27MoI0=", module)
        build = self.build.read_text()
        self.assertIn("@elide_linux_amd64//:elide", build)
        self.assertIn('target_version = "8"', build)
        self.assertIn("pass_system = True", build)
        self.assertIn("log_routes = True", build)
        self.assertNotIn("resident_workers", build)
        self.assertNotIn("banda_worker_protobuf", module)
        self.assertFalse((self.build.parent / "workers.bzl").exists())

    @patch("platform.system", return_value="Darwin")
    @patch("platform.machine", return_value="arm64")
    def test_existing_registration(self, *_):
        self.module.write_text(
            """bazel_dep(name = "rules_elide", version = "0.7.0")
archive_override(
    module_name = "rules_elide",
    urls = ["old.tar.gz"],
)
elide = use_extension("@rules_elide//elide:extensions.bzl", "elide")
elide.install(version = "1.7.0-rc.2")
use_repo(elide, "elide_macos_arm64", "elide_linux_arm64", "elide_toolchains")
register_toolchains("@elide_toolchains//:all")
bazel_dep(name = "rules_graalvm", version = "0.12.0")
"""
        )
        stack.prepare(self.root, 25)
        module = self.module.read_text()
        self.assertEqual(module.count("archive_override("), 1)
        self.assertEqual(module.count("elide.use("), 1)
        self.assertEqual(module.count("register_toolchains("), 1)
        self.assertNotIn("old.tar.gz", module)
        self.assertIn('"elide_linux_arm64"', module)
        self.assertIn('"rules_graalvm"', module)
        self.assertIn("@elide_macos_arm64//:elide", self.build.read_text())

    @patch("platform.system", return_value="Linux")
    @patch("platform.machine", return_value="x86_64")
    def test_unknown_registration_leaves_project_unchanged(self, *_):
        original = 'bazel_dep(name = "rules_elide", version = "0.7.0")\n'
        self.module.write_text(original)
        with self.assertRaisesRegex(ValueError, "unrecognized"):
            stack.prepare(self.root, 21)
        self.assertEqual(self.module.read_text(), original)
        self.assertFalse(self.build.exists())

    def test_routes_ignore_early_announcement_and_stock_retry(self):
        log = """[elide-javabuilder] ELIDE
[elide-javabuilder] timing: compile 0 ms, outputs and deps 0 ms
[elide-javabuilder] ELIDE
[elide-javabuilder] STOCK: retrying a reduced-classpath failure
[elide-javabuilder] STOCK: native methods need javac -h
"""
        self.assertEqual(stack.routes(log), {"elide": 1, "stock": 2})
        self.assertEqual(stack.routes(""), {"elide": 0, "stock": 0})

    def test_target_routes_distinguish_java_actions_from_dependencies(self):
        log = """INFO: From Building other/libcompiler.jar (2 source files):
[elide-javabuilder] ELIDE
[elide-javabuilder] timing: compile 0 ms, outputs and deps 0 ms
INFO: From Building libcompiler-class.jar (767 source files) and running annotation processors:
[elide-javabuilder] STOCK: native methods need javac -h
INFO: From Building libcompiler-class.jar (767 source files) and running annotation processors:
[elide-javabuilder] ELIDE
[elide-javabuilder] STOCK: confirming a possible strict-deps violation
"""
        self.assertEqual(
            stack.target_routes(log, "libcompiler.jar"), {"elide": 0, "stock": 2}
        )
        self.assertEqual(
            stack.target_routes(log, "other/libcompiler.jar"), {"elide": 1, "stock": 0}
        )
        self.assertEqual(
            stack.target_routes(log, "missing.jar"), {"elide": 0, "stock": 0}
        )


if __name__ == "__main__":
    unittest.main()
