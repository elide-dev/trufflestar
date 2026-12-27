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
            self.assertIn("--build_event_publish_all_actions", flags)
            self.assertIn("--extra_toolchains=//banda_upstream_kotlin:dagger", flags)
            package = work / kotlin.PACKAGE
            build = (package / "BUILD.bazel").read_text()
            for setting in (
                'api_version = "2.2"',
                'language_version = "2.2"',
                'jvm_target = "1.8"',
            ):
                self.assertIn(setting, build)
            self.assertIn("@io_bazel_rules_kotlin//kotlin", build)
            self.assertEqual("@rules_elide" in build, elide)
            if elide:
                self.assertIn('elide = "@elide_macos_arm64//:elide"', build)
                self.assertNotIn("@platforms", build)
                self.assertIn("exit 1", (package / "reject-fallback").read_text())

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
        for change in [
            {"success": False},
            {"label": "//other:ir"},
            {"commandLine": action["commandLine"][:-1] + ["2.1"]},
        ]:
            (self.root / "warm.bep").write_text(json.dumps({"action": action | change}))
            with self.assertRaisesRegex(ValueError, "warm"):
                kotlin.verify(self.root, self.target, elide=True)

    @patch("kotlin.subprocess.check_output")
    def test_only_known_synthetic_helper_is_ignored(self, javap):
        jar = self.root / "ir.jar"
        with ZipFile(jar, "w") as out:
            for name in (
                "lib/Example.class",
                "lib/Example$sam$0.class",
                kotlin.PREDICATE,
            ):
                out.writestr(name, b"")
        flags = "flags: (0x1030) ACC_FINAL, ACC_SUPER, ACC_SYNTHETIC"
        javap.side_effect = [flags, b"public signatures"]
        self.assertEqual(
            kotlin.api_digest(jar, self.root),
            hashlib.sha256(b"public signatures").hexdigest(),
        )
        self.assertEqual(
            javap.call_args.args[0][-2:], ["lib.Example$sam$0", "lib.Example"]
        )
        javap.side_effect = ["flags: (0x0031) ACC_PUBLIC, ACC_FINAL, ACC_SUPER"]
        with self.assertRaisesRegex(ValueError, "synthetic"):
            kotlin.api_digest(jar, self.root)


if __name__ == "__main__":
    unittest.main()
