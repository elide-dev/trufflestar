"""CPU floors must match during training, linking, and shipping builds."""

import platform
from pathlib import Path
import runpy
import subprocess
import unittest
from unittest.mock import patch

import client_build
import cpu
import elide_llvm

BUILD = runpy.run_path(str(Path(__file__).with_name("build-bazel")))


class CpuTest(unittest.TestCase):
    def test_darwin_client_and_host_generators_share_header_policy(self):
        with (
            patch.object(platform, "system", return_value="Darwin"),
            patch.object(platform, "machine", return_value="arm64"),
            patch.object(subprocess, "check_output", return_value="/SDK"),
            patch.object(
                client_build.shutil, "which", side_effect=lambda tool, path: tool
            ),
        ):
            flags = client_build._optimized_flags(Path("/llvm"))
            self.assertIn("--features=-layering_check", flags)
            self.assertIn("--host_features=-layering_check", flags)

    def test_haswell_with_guarded_acceleration(self):
        with (
            patch.object(platform, "system", return_value="Linux"),
            patch.object(platform, "machine", return_value="x86_64"),
            patch.object(
                client_build.shutil, "which", side_effect=lambda tool, path: tool
            ),
        ):
            for mode in (
                {},
                {"instrument": True},
                {"profile": "pgo.iprof"},
                {"profiling": True},
            ):
                flags = BUILD["image_options"](**mode)
                self.assertIn("-march=haswell", flags)
                self.assertIn(
                    "-H:RuntimeCheckedCPUFeatures=AVX,AVX2,POPCNT,AVX512F,AVX512BW",
                    flags,
                )
                self.assertFalse(any(f.startswith("-H:CPUFeatures=") for f in flags))
                self.assertNotIn("-march=native", flags)
            for musl in (False, True):
                client = client_build._optimized_flags(Path("/llvm"), static_musl=musl)
                for option in (
                    "-march=x86-64-v3",
                    "-maes",
                    "-mpclmul",
                    "-mtune=haswell",
                ):
                    self.assertIn("--copt=" + option, client)
                    self.assertIn("--native-compiler-options=" + option, flags)
                self.assertIn("--linkopt=-march=x86-64-v3", client)
                self.assertFalse(any("avx512" in f.lower() for f in client))
            self.assertIn(
                "-H:NativeLinkerOption=-march=x86-64-v3",
                elide_llvm.image_flags(Path("/llvm")),
            )

    def test_other_architectures(self):
        for system, arch, svm, native in [
            ("Linux", "aarch64", "armv8.1-a+aes+sha2", "-march=armv8-a+crc+lse+crypto"),
            ("Darwin", "arm64", "apple-m1", "-mcpu=apple-m1"),
            ("Windows", "AMD64", "haswell", "/arch:AVX2"),
        ]:
            with (
                self.subTest(system=system),
                patch.object(platform, "system", return_value=system),
                patch.object(platform, "machine", return_value=arch),
            ):
                self.assertIn("-march=" + svm, cpu.image_flags())
                self.assertIn("--copt=" + native, cpu.client_flags(thinlto=False))
                self.assertIn("--native-compiler-options=" + native, cpu.image_flags())
                if arch != "AMD64":
                    self.assertFalse(any("AVX" in flag for flag in cpu.image_flags()))

    def test_compiler_rejects_unguarded_extensions_and_missing_baseline(self):
        safe = "".join(
            f"#define __{name}__ 1\n"
            for name in ("AVX2", "AES", "PCLMUL", "BMI2", "FMA")
        )
        with (
            patch.object(platform, "system", return_value="Linux"),
            patch.object(platform, "machine", return_value="x86_64"),
            patch.object(subprocess, "check_output", return_value=safe) as preprocess,
        ):
            cpu.verify_compiler(["clang"])
            self.assertEqual(preprocess.call_count, 2)
            for output, expected in [
                (safe + "#define __AVX512BW__ 1\n", "AVX512BW"),
                ("", "AES"),
            ]:
                preprocess.return_value = output
                with self.assertRaisesRegex(SystemExit, expected):
                    cpu.verify_compiler(["clang"])
