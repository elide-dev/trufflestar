"""Check Dagger toolchain and action evidence without invoking Bazel."""

import hashlib
import json
from pathlib import Path
from tempfile import TemporaryDirectory
import unittest
from unittest.mock import patch
from zipfile import ZipFile

import kotlin
import stack


class KotlinTest(unittest.TestCase):
    def setUp(self):
        temp = TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        self.target = "//example:ir"

    @patch("platform.system", return_value="Darwin")
    @patch("platform.machine", return_value="arm64")
    def test_matching_settings(self, *_):
        for elide in (False, True):
            work = self.root / str(elide)
            work.mkdir()
            module = work / "MODULE.bazel"
            module.write_text('module(name = "dagger")\n')
            if elide:
                stack.prepare(work, 11)
            before = module.read_bytes()
            flags = kotlin.prepare(work, elide=elide)
            self.assertEqual(module.read_bytes(), before)
            self.assertIn("--extra_toolchains=//banda_upstream_kotlin:dagger", flags)
            package = work / kotlin.PACKAGE
            build = (package / "BUILD.bazel").read_text()
            for setting in (
                'api_version = "2.2"',
                'language_version = "2.2"',
                'jvm_target = "1.8"',
                'kotlinc_options = ":matched_opts"',
                'name = "matched_opts"',
                'x_lambdas = "class"',
                'x_sam_conversions = "class"',
            ):
                self.assertEqual(build.count(setting), 1)
            self.assertIn('"kt_kotlinc_options"', build)
            self.assertIn("@io_bazel_rules_kotlin//kotlin", build)
            self.assertEqual("@rules_elide" in build, elide)
            if elide:
                self.assertIn('elide = "@elide_macos_arm64//:elide"', build)
                self.assertNotIn("@platforms", build)
                self.assertIn("exit 1", (package / "reject-fallback").read_text())

    @patch("stack.host_key", return_value="macos_arm64")
    def test_tuned_kotlin_selects_the_shared_launcher(self, _):
        (self.root / "MODULE.bazel").write_text('module(name = "dagger")\n')
        stack.prepare(self.root, 11, tuned=True, kotlin=True)
        kotlin.prepare(self.root, elide=True, tuned=True)
        build = (self.root / kotlin.PACKAGE / "BUILD.bazel").read_text()
        self.assertIn('elide = "//banda_upstream_java:native_worker"', build)
        self.assertIn("native_tools = True", build)
        self.assertIn("resident_workers = 1", build)
        self.assertIn(
            "kotlin = True", (self.root / stack.PACKAGE / "BUILD.bazel").read_text()
        )

    def events(self, launcher):
        action = {
            "type": "KotlinCompile",
            "label": self.target,
            "success": True,
            "commandLine": [
                "bazel-out/darwin_arm64-opt-exec/bin/" + launcher,
                "--kotlin_jvm_target",
                "1.8",
                "--kotlin_api_version",
                "2.2",
                "--kotlin_language_version",
                "2.2",
                "--kotlin_passthrough_flags",
                "-Xlambdas=class",
                "-Xsam-conversions=class",
            ],
        }
        for phase in ("cold", "warm"):
            (self.root / f"{phase}.bep").write_text(
                json.dumps({"action": action}) + "\n"
            )
        (self.root / "hot.bep").write_text('{"finished": {"overallSuccess": true}}\n')
        return action

    def test_route_and_phase(self):
        for elide, launcher in (
            (True, "banda_upstream_kotlin/elide_launcher.sh"),
            (False, "external/rules_kotlin+/src/main/kotlin/build"),
        ):
            self.events(launcher)
            result = kotlin.verify(self.root, self.target, elide=elide)
            self.assertEqual(result["elide" if elide else "stock"], 2)
            with self.assertRaises(ValueError):
                kotlin.verify(self.root, self.target, elide=not elide)
            (self.root / "hot.bep").write_bytes((self.root / "cold.bep").read_bytes())
            with self.assertRaisesRegex(ValueError, "hot"):
                kotlin.verify(self.root, self.target, elide=elide)

    def test_bad_compile(self):
        action = self.events("banda_upstream_kotlin/elide_launcher.sh")
        args = action["commandLine"]
        for change in [
            {"success": False},
            {"label": "//other:ir"},
            {"commandLine": [a if a != "2.2" else "2.1" for a in args]},
        ]:
            (self.root / "warm.bep").write_text(json.dumps({"action": action | change}))
            with self.assertRaisesRegex(ValueError, "warm"):
                kotlin.verify(self.root, self.target, elide=True)

    def test_missing_or_conflicting_codegen(self):
        for elide, launcher in (
            (True, "banda_upstream_kotlin/elide_launcher.sh"),
            (False, "external/rules_kotlin+/src/main/kotlin/build"),
        ):
            action = self.events(launcher)
            args = action["commandLine"]
            for flag in ("-Xlambdas=", "-Xsam-conversions="):
                missing = [a for a in args if not a.startswith(flag)]
                for bad in (missing, missing + [flag + "indy"], args + [flag + "indy"]):
                    (self.root / "cold.bep").write_text(
                        json.dumps({"action": action | {"commandLine": bad}})
                    )
                    with self.assertRaisesRegex(ValueError, f"cold: .*{flag}class"):
                        kotlin.verify(self.root, self.target, elide=elide)

    @patch("kotlin.subprocess.check_output")
    def test_includes_synthetic_helpers(self, javap):
        jar = self.root / "ir.jar"
        helper = (
            "dagger/hilt/processor/internal/root/ir/"
            "ComponentTreeDepsIrCreator$sam$java_util_function_Predicate$0"
        )
        with ZipFile(jar, "w") as out:
            for name in (
                "lib/Example.class",
                "lib/Example$sam$0.class",
                helper + ".class",
            ):
                out.writestr(name, b"")
        javap.return_value = b"public signatures"
        self.assertEqual(
            kotlin.api_digest(jar, self.root),
            hashlib.sha256(b"public signatures").hexdigest(),
        )
        javap.assert_called_once()
        self.assertEqual(
            javap.call_args.args[0][-3:],
            [helper.replace("/", "."), "lib.Example$sam$0", "lib.Example"],
        )


if __name__ == "__main__":
    unittest.main()
