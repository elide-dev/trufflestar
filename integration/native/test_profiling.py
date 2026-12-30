"""Check local profiling options without building Bazel or Native Image."""

from pathlib import Path
import io
import platform
import runpy
import subprocess
import sys
import tempfile
import unittest
from unittest.mock import patch
from zipfile import ZipFile

import client_build


BUILDER = Path(__file__).with_name("build-bazel")
BUILD = runpy.run_path(str(BUILDER))


class ProfilingTest(unittest.TestCase):
    def test_training_failure_keeps_bounded_server_diagnostics(self):
        with (
            tempfile.TemporaryDirectory() as directory,
            patch("sys.stderr", new_callable=io.StringIO) as stderr,
        ):
            work = Path(directory)
            log = work / "pgo-root/base/server/jvm.out"
            log.parent.mkdir(parents=True)
            log.write_bytes(b"old line\n" * 1000 + b"\xffstartup error")
            BUILD["report_training_failure"](work)
            self.assertIn("startup error", stderr.getvalue())
            self.assertIn("(base)", stderr.getvalue())
            self.assertLessEqual(len(stderr.getvalue().splitlines()), 51)

    def test_g1_requires_a_tenured_collector_before_training(self):
        with (
            tempfile.TemporaryDirectory() as directory,
            patch.object(subprocess, "run") as run,
        ):
            work = Path(directory)
            run.return_value.returncode = 1
            with self.assertRaisesRegex(SystemExit, "G1 preflight failed"):
                BUILD["check_g1"](work, work / "fork", work / "jdk")
            javac, image, probe = [call.args[0] for call in run.call_args_list]
            self.assertTrue(
                any(
                    str(p).endswith("GarbageCollectionMetricsUtils.java") for p in javac
                )
            )
            self.assertIn("--gc=G1", image)
            self.assertEqual(image[image.index("-cp") + 1], str(work / "g1-probe"))
            self.assertEqual(probe, [work / "g1-probe/check-g1"])

    def test_collector_in_plain_and_pgo_images(self):
        compile_server = BUILD["compile_server"]
        for g1 in (False, True):
            for stage in ({}, {"instrument": True}, {"profile": "server.iprof"}):
                with (
                    self.subTest(g1=g1, stage=stage),
                    tempfile.TemporaryDirectory() as tmp,
                    patch.dict(compile_server.__globals__, WINDOWS=False),
                    patch.object(platform, "system", return_value="test"),
                    patch.object(subprocess, "run") as run,
                    patch.object(
                        subprocess, "check_output", return_value="budget 1 identical\n"
                    ),
                ):
                    work = Path(tmp)
                    with ZipFile(work / "A-server.jar", "w") as jar:
                        jar.writestr("build-data.properties", "build.label=9.4.0")
                    flags = BUILD["image_options"](g1=g1, profiling=True, **stage)
                    compile_server(work, work, work, work, [], work, flags)
                    args = list(map(str, run.call_args.args[0]))
                    cp = args[args.index("-cp") + 1]
                    self.assertIn(str(work / "server.jar"), cp)
                    self.assertNotIn("A-server.jar", cp)
                    self.assertNotIn("server-tests", cp)
                    self.assertEqual(
                        [flag for flag in args if flag.startswith("--gc=")],
                        ["--gc=G1" if g1 else "--gc=shenandoah"],
                    )
                    self.assertEqual("-H:+VMContinuations" in args, not g1)
                    self.assertEqual("-H:ShenandoahGCMode=adaptive-svm" in args, not g1)
                    self.assertEqual("-R:TLABSize=32768" in args, not g1)
                    self.assertEqual("-R:MaxHeapSize=512m" in args, not g1)
                    self.assertEqual(
                        "-R:ShenandoahGCHeuristics=compact" in args, not g1
                    )
                    self.assertFalse(
                        any("ShenandoahActiveHeapTarget" in arg for arg in args)
                    )
                    self.assertEqual(
                        "-H:+VMContinuationsWithRuntimeCompilation" in args, not g1
                    )
                    self.assertIn("-H:+LazyDeoptimization", args)
                    self.assertIn("-da", args)
                    self.assertIn("-dsa", args)
                    self.assertFalse({"-ea", "-esa"}.intersection(args))
                    self.assertIn("-H:-SupportCompileInIsolates", args)

    def test_serial_keeps_default_heap_and_tlab(self):
        options = BUILD["image_options"]
        with patch.dict(options.__globals__, WINDOWS=True):
            self.assertIn("--gc=serial", options())
            self.assertFalse(any("ShenandoahGCMode" in arg for arg in options()))
            for name in ("TLABSize", "MaxHeapSize", "ShenandoahGCHeuristics"):
                self.assertFalse(any(name in arg for arg in options()))

    def test_quick_image(self):
        for quick in (False, True):
            flags = BUILD["image_options"](quick=quick, obfuscate=True)
            self.assertEqual("-Ob" in flags, quick)
            self.assertEqual("-O2" in flags, not quick)
            self.assertEqual("--enable-monitoring=heapdump,jcmd" in flags, quick)
            self.assertEqual("-H:+BlindConstants" in flags, not quick)

    def test_reuse_matching_launcher_only(self):
        with tempfile.TemporaryDirectory() as tmp:
            work = Path(tmp)
            for label in ("other", BUILD["LABEL"]):
                package = work / "package"
                package.write_bytes(b"launcher")
                with ZipFile(package, "a") as archive:
                    archive.writestr("bazel-server", b"old server")
                    archive.writestr("build-label.txt", label)
                if label == "other":
                    with self.assertRaisesRegex(SystemExit, "Expected a Banda"):
                        BUILD["reuse_client"](package, work)
                else:
                    client = BUILD["reuse_client"](package, work)
                    self.assertEqual(client.read_bytes(), b"launcher")

    def test_g1_hosts(self):
        for host, cpu, libc, supported in (
            ("darwin", "arm64", "", True),
            ("darwin", "x86_64", "", False),
            ("linux", "x86_64", "glibc", True),
            ("linux", "aarch64", "glibc", True),
            ("linux", "x86_64", "musl", False),
            ("win32", "AMD64", "", False),
        ):
            with (
                self.subTest(host=host, cpu=cpu, libc=libc),
                patch.object(sys, "platform", host),
                patch.object(platform, "machine", return_value=cpu),
                patch.object(platform, "libc_ver", return_value=(libc, "")),
            ):
                self.assertEqual(BUILD["g1_host_supported"](), supported)

    def test_g1_requires_local_pgo_profiling(self):
        for options in (
            ["--profiling"],
            ["--pgo"],
            ["--pgo", "--release-files"],
            ["--pgo", "--profiling", "--static-musl"],
        ):
            with self.subTest(options=options):
                result = subprocess.run(
                    [
                        sys.executable,
                        BUILDER,
                        "--bazel-archive=x",
                        "--experimental-g1",
                        *options,
                    ],
                    text=True,
                    capture_output=True,
                )
                self.assertEqual(result.returncode, 2)
                self.assertIn("--experimental-g1 requires", result.stderr)

    def test_server_preserves_pgo_and_names(self):
        for options, expected in (
            ({}, "-O2"),
            ({"instrument": True}, "--pgo-instrument"),
            ({"profile": "server.iprof"}, "--pgo=server.iprof"),
        ):
            with self.subTest(options=options):
                flags = BUILD["image_options"](
                    profiling=True, obfuscate=True, **options
                )
                self.assertIn(expected, flags)
                self.assertIn("-H:+PreserveFramePointer", flags)
                self.assertIn("-H:-DeleteLocalSymbols", flags)
                self.assertIn("-H:-StripDebugInfo", flags)
                self.assertNotIn("-H:AdvancedObfuscation=export-mapping", flags)
                self.assertNotIn("-H:+BlindConstants", flags)

    def test_default_ee_options(self):
        flags = BUILD["image_options"](profile="server.iprof", obfuscate=True)
        self.assertIn("-H:AdvancedObfuscation=export-mapping", flags)
        self.assertIn("-H:+BlindConstants", flags)
        self.assertNotIn("-H:+PreserveFramePointer", flags)
        self.assertNotIn("-H:-DeleteLocalSymbols", flags)

    def test_optimized_client(self):
        opts = ["--copt=-O3", "--copt=-flto=thin", "--linkopt=-Wl,--strip-all"]
        with patch.object(client_build, "_optimized_flags", return_value=opts):
            with patch.object(subprocess, "run") as run:
                client_build.compile_client(
                    Path("out"), Path("fork"), "test", optimize=True, profiling=True
                )
        flags = run.call_args.args[0]
        self.assertIn("--copt=-O3", flags)
        self.assertIn("--copt=-flto=thin", flags)
        self.assertIn("--strip=never", flags)
        self.assertIn("--copt=-fno-omit-frame-pointer", flags)
        self.assertIn("--copt=-mno-omit-leaf-frame-pointer", flags)
        self.assertNotIn("--linkopt=-Wl,--strip-all", flags)

    def test_opt_in_fixed_address(self):
        with patch.object(platform, "system", return_value="Darwin"):
            with self.assertRaisesRegex(SystemExit, "Linux"):
                BUILD["fixed_address_flags"]()
        with patch.object(platform, "system", return_value="Linux"):
            for arch in ("x86_64", "aarch64"):
                with patch.object(platform, "machine", return_value=arch):
                    flags = BUILD["fixed_address_flags"]()
                    self.assertIn("--native-compiler-options=-fno-pie", flags)
                    self.assertIn("-H:NativeLinkerOption=-no-pie", flags)
        with patch.object(client_build, "_optimized_flags", return_value=[]):
            with patch.object(subprocess, "run") as run:
                client_build.compile_client(
                    Path("out"), Path("fork"), "test", optimize=True, no_pie=True
                )
                options = run.call_args.args[0]
                self.assertIn("--linkopt=-no-pie", options)
                self.assertIn(r"--per_file_copt=src/main/cpp/.*\.cc$@-fno-pie", options)

    def test_fixed_address_checks_both_packaged_executables(self):
        def header(kind):
            return b"\x7fELF\x02\x01" + bytes(10) + kind.to_bytes(2, "little")

        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / "banda"
            for client, server in [(2, 2), (3, 2), (2, 3)]:
                path.write_bytes(header(client))
                with ZipFile(path, "a") as package:
                    package.writestr("bazel-server", header(server))
                if client == server:
                    BUILD["verify_fixed_address"](path)
                else:
                    with self.assertRaisesRegex(
                        SystemExit, "client" if client == 3 else "server"
                    ):
                        BUILD["verify_fixed_address"](path)

    def test_require_text_symbols(self):
        check = BUILD["check_profile_symbols"]
        with patch.object(subprocess, "check_output") as nm:
            nm.return_value = "_TruffleEvaluator_execute t 10 20\n"
            check("bazel-server", "TruffleEvaluator")
            nm.return_value = "_ZN5blaze4Main T 10 20\n"
            check("client", "blaze")
            nm.return_value = "blaze U 0 0\nblaze d 10 20\nmain T 30 40\n"
            with self.assertRaisesRegex(SystemExit, "Missing blaze text symbols"):
                check("client", "blaze")

    def test_release_files_conflict(self):
        result = subprocess.run(
            [BUILDER, "--bazel-archive=x", "--ee", "--profiling", "--release-files"],
            text=True,
            capture_output=True,
        )
        self.assertEqual(result.returncode, 2)
        self.assertIn("not allowed with argument", result.stderr)


if __name__ == "__main__":
    unittest.main()
