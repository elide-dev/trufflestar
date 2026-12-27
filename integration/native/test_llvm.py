"""Native links must use compatible Elide libraries when ThinLTO is selected."""

from pathlib import Path
import platform
import subprocess
import tempfile
import unittest
from unittest.mock import patch

import client_build
import elide_llvm
import json_backend
import rpc


class NativeLinkTest(unittest.TestCase):
    def setUp(self):
        work = tempfile.TemporaryDirectory()
        self.addCleanup(work.cleanup)
        self.root = Path(work.name).resolve()

    def test_missing_manifest(self):
        with self.assertRaisesRegex(SystemExit, "Missing .*manifest.json"):
            elide_llvm.validate(self.root)

    def test_json_runfiles(self):
        with self.assertRaisesRegex(SystemExit, "Missing Truffle runtime"):
            json_backend.runtime_jars(self.root)
        runtime = (
            self.root / "maven/org/graalvm/truffle/processed_truffle-runtime-25.jar"
        )
        runtime.parent.mkdir(parents=True)
        runtime.touch()
        self.assertEqual(json_backend.runtime_jars(self.root), [runtime])

    def test_bitcode_required(self):
        with patch.object(subprocess, "check_output", return_value="only .text"):
            with self.assertRaisesRegex(SystemExit, "Missing LLVM IR"):
                elide_llvm.verify_bitcode(self.root, "libc++.a", fat=True)
        with patch.object(
            subprocess, "check_output", side_effect=["foo.o", b"bc", b""]
        ):
            with self.assertRaisesRegex(SystemExit, "Missing ThinLTO summary"):
                elide_llvm.verify_bitcode(self.root, "libz.a", fat=False)

    def test_glibc_runtime_order(self):
        with (
            patch.object(platform, "system", return_value="Linux"),
            patch.object(platform, "machine", return_value="aarch64"),
        ):
            triple = elide_llvm.triple()
            self.assertEqual(triple, "aarch64-unknown-linux-gnu")
            runtime = self.root / "lib" / triple
            runtime.mkdir(parents=True)
            for name in ("libc++.a", "libc++abi.a"):
                (runtime / name).touch()
            library = self.root / "libtruffledata_json.a"
            archive = self.root / "parser with spaces.a"
            json_backend.linux_library(library, archive, self.root)
            self.assertEqual(
                library.read_text(),
                f'INPUT ( "{archive}" "{runtime}/libc++.a" "{runtime}/libc++abi.a" )\n',
            )
            flags = elide_llvm.image_flags(self.root)
            self.assertIn("-H:NativeLinkerOption=-Wl,--fat-lto-objects", flags)
            self.assertIn(f"--native-compiler-path={self.root}/bin/clang", flags)
            self.assertNotIn("-H:-CheckToolchain", flags)

    def test_elide_client_flags(self):
        with (
            patch.object(platform, "system", return_value="Linux"),
            patch.object(platform, "machine", return_value="x86_64"),
            patch.object(
                client_build.shutil, "which", side_effect=lambda tool, path: tool
            ),
        ):
            for musl in (True, False):
                flags = client_build._optimized_flags(self.root, musl)
                self.assertIn("--copt=-DNDEBUG", flags)
                self.assertIn("--linkopt=-Wl,--gc-sections,--as-needed", flags)
                self.assertFalse(any("-dead_strip_dylibs" in flag for flag in flags))
                self.assertIn("--copt=-flto=thin", flags)
                self.assertIn("--linkopt=-flto=thin", flags)
                self.assertIn("--linkopt=-Wl,--fat-lto-objects", flags)
                self.assertIn(
                    "--repo_env=BAZEL_LINKLIBS=-lc++:-lc++abi:-lunwind:-lm", flags
                )

    def test_darwin_client_strips_unused_libraries(self):
        with (
            patch.object(platform, "system", return_value="Darwin"),
            patch.object(platform, "machine", return_value="arm64"),
            patch.object(subprocess, "check_output", return_value="/SDK"),
            patch.object(
                client_build.shutil, "which", side_effect=lambda tool, path: tool
            ),
        ):
            for prefix in (self.root, None):
                flags = client_build._optimized_flags(prefix)
                self.assertIn("--copt=-DNDEBUG", flags)
                self.assertIn(
                    "--linkopt=-Wl,-dead_strip,-dead_strip_dylibs,-no_exported_symbols",
                    flags,
                )

    def test_darwin_inputs(self):
        def fixture(work, module, suffix=".jar"):
            path = work / (module + suffix)
            path.write_bytes(path.name.encode())
            return path

        with (
            patch.object(platform, "system", return_value="Darwin"),
            patch.object(subprocess, "check_output", return_value="/SDK"),
            patch.object(json_backend, "fetch", side_effect=fixture),
            patch.object(elide_llvm, "verify_bitcode") as verify,
        ):
            lib = self.root / "libtruffledata_json.a"
            jars, flags = json_backend.dependencies(
                self.root, "osx-aarch64", toolchain=self.root
            )
            self.assertTrue(lib.read_bytes().endswith(b"-bitcode.a"))
            verify.assert_called_once_with(
                self.root / "bin", self.root / "json-macos-aarch64-bitcode.a", fat=False
            )
            self.assertIn(self.root / "json-cells.jar", jars)
            self.assertIn("-Dtruffledata.json.cells=true", flags)
            self.assertIn(
                "--features=dev.elide.truffledata.json.JsonCellsFeature", flags
            )
            link = elide_llvm.image_flags(self.root)
            self.assertIn("-H:NativeLinkerOption=-flto=thin", link)
            self.assertIn(
                f"-H:NativeLinkerOption=-fuse-ld={self.root}/bin/ld64.lld", link
            )
            jars, flags = json_backend.dependencies(
                self.root, "osx-aarch64", cells=False
            )
            self.assertFalse(lib.read_bytes().endswith(b"-bitcode.a"))
            verify.assert_called_once()
            self.assertNotIn(self.root / "json-cells.jar", jars)
            self.assertFalse(any("cells" in flag.lower() for flag in flags))

    def test_platform_aliases(self):
        for os_name, aliases, expected in [
            ("Linux", ["x86_64", "AMD64"], "linux-x86_64-gnu"),
            ("Linux", ["aarch64", "arm64"], "linux-aarch64-gnu"),
            ("Darwin", ["arm64", "aarch64"], "osx-aarch64"),
        ]:
            for cpu in aliases:
                with (
                    self.subTest(cpu=cpu, os=os_name),
                    patch.object(platform, "system", return_value=os_name),
                    patch.object(platform, "machine", return_value=cpu),
                ):
                    self.assertEqual(json_backend.classifier(False), expected)
                    self.assertEqual(
                        rpc.classifier(False),
                        None if expected == "linux-aarch64-gnu" else expected,
                    )

    def test_no_native_archive(self):
        self.assertEqual(json_backend.dependencies(self.root, None), ([], []))
        self.assertIsNone(json_backend.classifier(True))
        self.assertFalse(list(self.root.iterdir()))


if __name__ == "__main__":
    unittest.main()
