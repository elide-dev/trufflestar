"""Offline checks for zstd archive isolation and target selection."""

from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

import unix_zstd


class ZstdNamespaceTest(unittest.TestCase):
    def test_macho_names_include_the_abi_underscore(self):
        output = "\ncommon.o:\n_ZSTD_isError\n\nstream.o:\n_Java_stream\n"
        with patch("unix_zstd.subprocess.check_output", return_value=output):
            self.assertEqual(
                unix_zstd._globals(Path("bin"), ["libzstd_jni.a"]),
                {"_ZSTD_isError", "_Java_stream"},
            )

    def test_only_the_binding_can_satisfy_its_own_references(self):
        original = "_ZDICT_trainFromBuffer"
        private = "_banda_zstd_jni_ZDICT_trainFromBuffer"
        jni = {"_Java_stream", "_JNI_OnLoad_zstd_jni"}

        def check(definitions, references):
            unix_zstd._verify_namespace(
                jni | {original},
                {original: private},
                definitions,
                references,
                {"_ZSTD_decompress"},
            )

        expected = jni | {private}
        check(expected, {private, "_malloc"})
        for definitions, references in (
            (jni | {original}, set()),
            ({private}, set()),
            (expected, {original}),
            (expected, {"_ZSTD_decompress"}),
        ):
            with self.subTest(definitions=definitions, references=references):
                with self.assertRaises(SystemExit):
                    check(definitions, references)

    def test_linux_link_cannot_select_the_sdk_dictionary_trainer(self):
        jni = {"JNI_OnLoad_zstd_jni", "Java_stream"}
        unix_zstd._verify_elf_symbols(jni, {"malloc", "free"})
        with self.assertRaisesRegex(SystemExit, "Unisolated"):
            unix_zstd._verify_elf_symbols(jni | {"ZSTD_isError"}, set())
        with self.assertRaisesRegex(SystemExit, "Unisolated"):
            unix_zstd._verify_elf_symbols(jni, {"ZDICT_trainFromBuffer"})
        with self.assertRaisesRegex(SystemExit, "Unisolated"):
            unix_zstd._verify_elf_symbols(jni, {"ZSTD_trace_compress_begin"})

    def test_linux_compiler_and_symbols(self):
        for arch, musl, compiler, target in (
            ("x86_64", True, "x86_64-unknown-linux-musl-clang", "-march=x86-64-v3"),
            ("x86_64", False, "clang", "-march=x86-64-v3"),
            ("aarch64", False, "clang", "-march=armv8-a+crc+lse+crypto"),
        ):
            with (
                self.subTest(arch=arch, musl=musl),
                tempfile.TemporaryDirectory() as tmp,
                patch("unix_zstd.platform.system", return_value="Linux"),
                patch("unix_zstd.platform.machine", return_value=arch),
                patch("unix_zstd.subprocess.run") as run,
                patch("unix_zstd._globals", return_value=set()),
            ):
                root = Path(tmp)
                asm = root / "amd64.S"
                asm.touch()
                unix_zstd._linux(root, root, root, root, musl)
                cc, isolate, archive = [call.args[0] for call in run.call_args_list]
                self.assertEqual(cc[0].name, compiler)
                self.assertIn("-DNDEBUG", cc)
                self.assertIn("-DZSTD_TRACE=0", cc)
                self.assertIn("-flto=thin", cc)
                self.assertIn(target, cc)
                self.assertEqual(asm in cc, arch == "x86_64")
                self.assertIn("--keep-global-symbol=Java_*", isolate)
                self.assertIn("--keep-global-symbol=JNI_OnLoad_zstd_jni", isolate)
                self.assertEqual(archive[-1], isolate[-1])

    def test_darwin_symbol_scan_and_release_use_same_defines(self):
        with (
            tempfile.TemporaryDirectory() as tmp,
            patch("unix_zstd.platform.system", return_value="Darwin"),
            patch("unix_zstd.platform.machine", return_value="arm64"),
            patch("unix_zstd.subprocess.check_output", return_value="/SDK"),
            patch("unix_zstd.subprocess.run") as run,
            patch(
                "unix_zstd._globals",
                side_effect=[
                    set(),
                    {"_ZDICT_trainFromBuffer"},
                    {"_banda_zstd_jni_ZDICT_trainFromBuffer"},
                    set(),
                ],
            ),
            patch.object(Path, "replace"),
        ):
            root = Path(tmp)
            src = root / "src"
            src.mkdir()
            (src / "binding.c").touch()
            unix_zstd._darwin(root, src, root, root)
            scan, release, _ = [call.args[0] for call in run.call_args_list]
            self.assertIn("-DNDEBUG", scan)
            self.assertIn("-DNDEBUG", release)

    def test_reject_unsupported_host_before_fetching(self):
        with patch("unix_zstd.platform.system", return_value="Darwin"):
            with patch("unix_zstd.platform.machine", return_value="x86_64"):
                with self.assertRaisesRegex(SystemExit, "Apple Silicon"):
                    unix_zstd.build_zstd(None, None, None, None)


if __name__ == "__main__":
    unittest.main()
