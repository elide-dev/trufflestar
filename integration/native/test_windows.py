"""Exercise Windows qualification inputs and packaging without a compiler."""

import hashlib
import io
import json
from pathlib import Path
import platform
import runpy
import subprocess
import sys
import tempfile
import unittest
from unittest.mock import patch
from zipfile import ZipFile

import client_build
import metadata
import windows


BUILDER = Path(__file__).with_name("build-bazel")
with patch.object(sys, "platform", "win32"):
    BUILD = runpy.run_path(str(BUILDER))


class WindowsTest(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.work = Path(tmp.name)

    def test_opt_in_and_host_checks(self):
        for machine, flags, error in (
            ("AMD64", [], "requires --windows-amd64"),
            ("ARM64", ["--windows-amd64"], "requires a Windows x64 builder"),
            ("AMD64", ["--windows-amd64", "--release-files"], "MSVC client"),
        ):
            with (
                self.subTest(machine=machine, flags=flags),
                patch.object(platform, "machine", return_value=machine),
                patch.object(sys, "argv", ["build-bazel", "--bazel-archive=x", *flags]),
                patch.object(sys, "stderr", new_callable=io.StringIO) as stderr,
                self.assertRaises(SystemExit) as stopped,
            ):
                BUILD["main"]()
            self.assertEqual(stopped.exception.code, 2)
            self.assertIn(error, stderr.getvalue())

    def test_sdk_pins_and_checks_before_extraction(self):
        archive = io.BytesIO()
        with ZipFile(archive, "w") as sdk:
            sdk.writestr("graal/bin/native-image.cmd", b"")
            sdk.writestr("graal/bin/javac.exe", b"")
        data = archive.getvalue()

        def download(command, check):
            self.assertTrue(check)
            self.assertEqual(
                Path(command[-1]).name, "graalvm-ee-25.7.0-elide.17-windows-amd64.zip"
            )
            Path(command[-1]).write_bytes(data)

        with patch.object(subprocess, "run", side_effect=download):
            with self.assertRaisesRegex(SystemExit, "Checksum mismatch"):
                windows.sdk(self.work, True)
            self.assertFalse((self.work / "jdk").exists())
            digest = hashlib.sha256(data).hexdigest()
            with patch.dict(windows.SHA256, ee=digest):
                self.assertEqual(windows.sdk(self.work, True), self.work / "jdk/graal")

    def test_build_then_query_runtime_jars(self):
        names = [
            "bazel-out/bin/libstarlark.jar",
            "bazel-out/bin/libpegparser.jar",
            "external/maven/org/graalvm/truffle/truffle-runtime-25.jar",
        ]
        for name in names:
            path = self.work / name
            path.parent.mkdir(parents=True, exist_ok=True)
            path.touch()
        (self.work / "build-label.txt").write_text(BUILD["VERSION"])
        output = "\n".join([*names, "external/jdk/lib/tools.jar"])
        with (
            patch.object(subprocess, "run") as run,
            patch.object(
                subprocess,
                "check_output",
                side_effect=[str(self.work), str(self.work), output],
            ) as query,
            patch.object(windows, "sdk", return_value=self.work / "sdk"),
        ):
            _, _, jars = BUILD["dependencies"](self.work, bazel="stock-bazel.exe")
        self.assertEqual(run.call_args.args[0][0], "stock-bazel.exe")
        self.assertEqual(query.call_args.args[0][0], "stock-bazel.exe")
        self.assertIn("//:trufflestar", run.call_args.args[0])
        self.assertIn("--workspace_status_command=", run.call_args.args[0])
        self.assertIn("cquery", query.call_args.args[0])
        self.assertEqual(jars, [self.work / name for name in names])
        with patch.object(subprocess, "check_output", return_value=names[0]):
            with self.assertRaisesRegex(SystemExit, "Missing built"):
                windows.runtime_jars(self.work, self.work)

    def test_native_image_argument_file(self):
        jdk = self.work / "Elide SDK"
        args = ["--gc=serial", "-cp", "C:\\test path\\λ.jar;" * 600]
        with patch.object(subprocess, "run") as run:
            windows.native_image(jdk, self.work, args)
        command = run.call_args.args[0]
        self.assertIn(jdk / "bin/native-image.cmd", command)
        self.assertEqual(command[-1], "@native-image.args")
        content = (self.work / "native-image.args").read_text(encoding="utf-8")
        self.assertEqual([json.loads(line) for line in content.splitlines()], args)

    def test_serial_pgo_and_virtual_threads(self):
        with ZipFile(self.work / "A-server.jar", "w") as jar:
            jar.writestr("build-data.properties", "build.label=" + BUILD["VERSION"])
        with (
            patch.object(platform, "system", return_value="Windows"),
            patch.object(subprocess, "run"),
            patch.object(subprocess, "check_output", return_value="budget 1 identical\n"),
            patch.object(windows, "native_image") as image,
        ):
            BUILD["compile_server"](
                self.work,
                self.work / "fork",
                self.work,
                self.work / "jdk",
                [],
                self.work / "config",
                BUILD["image_options"](profile="server.iprof"),
            )
        flags = image.call_args.args[2]
        self.assertIn("--gc=serial", flags)
        self.assertNotIn("--gc=shenandoah", flags)
        self.assertIn("--pgo=server.iprof", flags)
        self.assertIn("-H:+VMContinuationsWithRuntimeCompilation", flags)
        self.assertIn("-H:+LazyDeoptimization", flags)

    def test_jni_registration(self):
        name = "com/google/devtools/build/lib/windows/WindowsProcesses"
        server = self.work / "A-server.jar"
        with ZipFile(server, "w") as jar:
            jar.writestr(name + ".class", b"")
            jar.writestr("main/native/windows/windows_jni.dll", b"MZ")
            jar.writestr("libzstd-jni.so", b"MZ")
        config = self.work / "metadata.json"
        config.write_text('{"reflection": [], "resources": []}')
        with patch.object(sys, "platform", "win32"):
            metadata.supplement(server, config)
        data = json.loads(config.read_text())
        self.assertIn({"glob": "main/native/**"}, data["resources"])
        self.assertIn({"glob": "libzstd-jni.so"}, data["resources"])
        jni = [t["type"] for t in data["reflection"] if t.get("jniAccessible")]
        self.assertIn(name.replace("/", "."), jni)

    def test_launcher_and_server_package(self):
        with (
            patch.object(sys, "platform", "win32"),
            patch.object(subprocess, "run") as run,
        ):
            client = client_build.compile_client(self.work, self.work / "fork", "test")
        self.assertEqual(client.name, "client.exe")
        self.assertIn("opt", run.call_args.args[0])
        header = b"MZ" + bytes(58) + (64).to_bytes(4, "little") + b"PE\0\0"
        amd64 = header + b"\x64\x86"
        with self.assertRaisesRegex(SystemExit, "AMD64"):
            windows.verify_amd64(io.BytesIO(header + b"\x64\xaa"), "arm64")
        client.parent.mkdir(parents=True)
        client.write_bytes(amd64)
        image = self.work / "image"
        image.mkdir()
        (image / "bazel-server.exe").write_bytes(amd64)
        (image / "rpc-notices.txt").touch()
        (image / "helper.dll").touch()
        install = self.work / "install"
        jdk = install / "embedded_tools/jdk/bin"
        jdk.mkdir(parents=True)
        (jdk / "jvm.dll").touch()
        (install / "A-server.jar").touch()
        output = self.work / "banda.exe"
        BUILD["package"](client, image, install, output)
        with output.open("rb") as stream:
            windows.verify_amd64(stream, "client")
        with ZipFile(output) as archive:
            names = archive.namelist()
            self.assertEqual(names[0], "bazel-server.exe")
            self.assertEqual(names[-1], "install_base_key")
            self.assertIn("helper.dll", names)
            self.assertNotIn("A-server.jar", names)
            self.assertNotIn("embedded_tools/jdk/bin/jvm.dll", names)
            with archive.open(names[0]) as stream:
                windows.verify_amd64(stream, "server")


if __name__ == "__main__":
    unittest.main()
