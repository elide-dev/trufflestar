"""Offline checks for Native Image's static Unix JNI configuration."""

import json
from pathlib import Path
import platform
import runpy
import subprocess
import tempfile
import unittest
from unittest.mock import patch
from zipfile import ZipFile

import metadata
import unix_jni

BUILD = runpy.run_path(str(Path(__file__).with_name("build-bazel")))
UNIX = "-H:JNILibraryLinkage=unix_jni:static"
ZSTD = "-H:JNILibraryLinkage=zstd_jni:static"


class StaticJniTest(unittest.TestCase):
    def test_release_flags_for_bindings_and_initializer(self):
        with (
            tempfile.TemporaryDirectory() as tmp,
            patch.object(platform, "system", return_value="Linux"),
            patch.object(platform, "machine", return_value="x86_64"),
            patch("client_build.shutil.which", side_effect=lambda tool, path: tool),
            patch("unix_jni.shutil.copyfile"),
            patch.object(subprocess, "run") as run,
            patch.object(
                unix_jni,
                "write_symbols",
                return_value={
                    "JNI_OnLoad_unix_jni",
                    "Java_com_google_devtools_build_lib_jni_JniLoader_00024ForceLinkingHelper_link",
                    "Java_com_google_devtools_build_lib_unix_NativePosixFiles_stat",
                    "Java_com_google_devtools_build_lib_vfs_bazel_Blake3MessageDigest_hasher_1size",
                },
            ),
        ):
            root = Path(tmp)
            package = root / "src/main/native"
            package.mkdir(parents=True)
            (package / "BUILD").touch()
            unix_jni.build_jni(root, root, root, root)
            bazel, clang, _ = [call.args[0] for call in run.call_args_list]
            self.assertIn("--copt=-DNDEBUG", bazel)
            self.assertIn("-DNDEBUG", clang)

    def test_symbol_list_for_elf_and_mach_o(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            archive = root / "libunix_jni.a"
            for prefix in ("", "_"):
                output = (
                    f"file.o:\n{prefix}Java_foo\n{prefix}JNI_OnLoad_unix_jni\nunused\n"
                )
                with patch.object(subprocess, "check_output", return_value=output):
                    unix_jni.write_symbols(archive, root)
                self.assertEqual(
                    Path(f"{archive}.symbols").read_text(),
                    "JNI_OnLoad_unix_jni\nJava_foo\n",
                )
            with patch.object(subprocess, "check_output", return_value="unrelated\n"):
                with self.assertRaisesRegex(SystemExit, "No JNI entry points"):
                    unix_jni.write_symbols(archive, root)

    def test_exclude_traced_and_wildcard_library_resources(self):
        with tempfile.TemporaryDirectory() as tmp:
            server = Path(tmp) / "A-server.jar"
            with ZipFile(server, "w") as jar:
                jar.writestr("com/github/luben/zstd/Zstd.class", b"")
            output = Path(tmp) / "metadata.json"
            inputs = [
                "main/native/libunix_jni.dylib",
                "main/native/libunix_jni.so",
                "META-INF/native/libnetty_transport_native_epoll.so",
                "libzstd-jni.so",
            ]
            for static, musl in ((False, False), (True, False), (False, True)):
                output.write_text(
                    json.dumps(
                        {
                            "reflection": [],
                            "resources": [{"glob": name} for name in inputs],
                        }
                    )
                )
                metadata.supplement(server, output, static_jni=static, static_musl=musl)
                data = json.loads(output.read_text())
                self.assertIn(
                    {
                        "type": "com.google.devtools.build.lib.platform.SystemSuspensionModule",
                        "jniAccessible": True,
                        "methods": [
                            {"name": "suspendCallback", "parameterTypes": ["int"]}
                        ],
                    },
                    data["reflection"],
                )
                globs = {r["glob"] for r in data["resources"]}
                for name in [*inputs, "main/native/**", "META-INF/native/**"]:
                    self.assertEqual(name in globs, not (static or musl))
                self.assertEqual("macos/libasyncProfiler.so" in globs, not musl)
                self.assertIn("build-data.properties", globs)
                self.assertIn(
                    "com.github.luben.zstd.Zstd",
                    [r["type"] for r in data["reflection"] if r.get("jniAccessible")],
                )

    def test_loaders_and_link_flags_must_agree(self):
        compile_server = BUILD["compile_server"]
        for flags in ([], [UNIX], [ZSTD], [UNIX, ZSTD], [UNIX, ZSTD, "--libc=musl"]):
            with (
                self.subTest(flags=flags),
                tempfile.TemporaryDirectory() as tmp,
                patch.dict(compile_server.__globals__, WINDOWS=False),
                patch.object(platform, "system", return_value="test"),
                patch.object(subprocess, "run") as run,
                patch.object(
                    subprocess, "check_output", return_value="budget 1 identical\n"
                ),
            ):
                w = Path(tmp)
                with ZipFile(w / "A-server.jar", "w") as jar:
                    jar.writestr("build-data.properties", "build.label=9.4.0")
                if len(flags) == 1:
                    with self.assertRaisesRegex(SystemExit, "requires both"):
                        compile_server(w, w, w, w, [], w, flags)
                    continue
                compile_server(w, w, w, w, [], w, flags)
                sources = {
                    Path(arg).name
                    for call in run.call_args_list
                    for arg in call.args[0]
                }
                self.assertEqual("JniLoader.java" in sources, bool(flags))
                self.assertEqual("StaticBazel.java" in sources, bool(flags))
                entry = run.call_args.args[0][-1]
                self.assertEqual(
                    entry.split(".")[-1], "StaticBazel" if flags else "NativeBazel"
                )


if __name__ == "__main__":
    unittest.main()
