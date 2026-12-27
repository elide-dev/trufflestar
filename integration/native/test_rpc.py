"""Offline selection and integrity checks for the Bemo native classifiers."""

import hashlib
import json
from pathlib import Path
import subprocess
from tempfile import TemporaryDirectory
import unittest
from unittest.mock import call, patch
from zipfile import ZipFile

import rpc


class RpcDependenciesTest(unittest.TestCase):
    def setUp(self):
        tmp = TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.work = Path(tmp.name)
        directory = self.work / "rpc"
        directory.mkdir()
        self.lock = self.work / "rpc.lock.json"
        here = patch.object(rpc, "HERE", self.work)
        here.start()
        self.addCleanup(here.stop)
        for name in ("truffledata-core-0.30.0", "bemo-native-image-0.7.0"):
            (directory / f"{name}.jar").touch()
        for target in rpc.PLATFORMS.values():
            self.package(target, False)
            self.package(target, True)
        self.pin()

    def package(self, platform, thinlto, **changes):
        variant = platform + ("-thinlto" if thinlto else "")
        payload = variant.encode()
        jar = self.work / "rpc" / f"bemo-native-image-0.7.0-{variant}.jar"
        prefix = f"META-INF/native/{platform}/"
        name = "libbemo_ffi_thinlto.a" if thinlto else "libbemo_ffi.a"
        with ZipFile(jar, "w") as bundle:
            for file in (name, "bemo.h", "elide_transport.h"):
                bundle.writestr(prefix + file, payload)
            if thinlto:
                manifest = {
                    "schema": 1,
                    "target": rpc.TRIPLES[platform],
                    "archive": name,
                    "profile": "bitcode",
                    "members": {"bitcode": ["bemo.o"]},
                    "sha256": hashlib.sha256(payload).hexdigest(),
                    **changes,
                }
                bundle.writestr(prefix + "manifest.json", json.dumps(manifest))

    def pin(self):
        entries = [
            [jar.as_uri(), hashlib.sha256(jar.read_bytes()).hexdigest()]
            for jar in (self.work / "rpc").glob("*.jar")
        ]
        self.lock.write_text(json.dumps(entries))

    def test_select_only_requested_variant(self):
        for target in rpc.PLATFORMS.values():
            for thinlto in (True, False):
                with self.subTest(target=target, thinlto=thinlto):
                    jars, flags = rpc.dependencies(self.work, target, thinlto=thinlto)
                    self.assertEqual(
                        {jar.stem for jar in jars},
                        {"truffledata-core-0.30.0", "bemo-native-image-0.7.0"},
                    )
                    stage = Path(flags[0].removeprefix("-H:CLibraryPath="))
                    self.assertIn(f"--native-compiler-options=-I{stage}", flags)
                    for file in ("libbemo_ffi.a", "bemo.h", "elide_transport.h"):
                        value = target + ("-thinlto" if thinlto else "")
                        self.assertEqual((stage / file).read_bytes(), value.encode())

    def test_source_overlay_skips_maven_archive(self):
        jars, flags = rpc.dependencies(
            self.work, "osx-aarch64", thinlto=True, external_native=True
        )
        self.assertEqual(len(jars), 2)
        self.assertEqual(flags, [])
        self.assertFalse((self.work / "rpc/META-INF").exists())

    def test_no_bemo_for_unavailable_targets(self):
        jars, flags = rpc.dependencies(self.work, None, thinlto=True)
        self.assertEqual([jar.stem for jar in jars], ["truffledata-core-0.30.0"])
        self.assertEqual(flags, [])

    def test_reject_unapproved_jar(self):
        self.package("osx-aarch64", True, sha256="unapproved")
        with self.assertRaisesRegex(SystemExit, "SHA-256 mismatch"):
            rpc.dependencies(self.work, "osx-aarch64", thinlto=True)

    def test_pkgst_serves_central_first(self):
        target = self.work / "test.jar"
        with patch.object(rpc, "download") as fetch:
            rpc.pinned_jar(rpc.CENTRAL + "io/netty/test.jar", "expected", target)
        fetch.assert_called_once_with(
            "https://maven.pkg.st/io/netty/test.jar", "expected", target
        )

    def test_central_fallback_preserves_the_lock(self):
        name = "io/netty/test.jar"
        target = self.work / "test.jar"
        failure = subprocess.CalledProcessError(22, "curl")
        with patch.object(
            rpc, "download", side_effect=[failure, failure, None]
        ) as fetch:
            rpc.pinned_jar(rpc.CENTRAL + name, "expected", target)
        self.assertEqual(
            fetch.call_args_list,
            [
                call(rpc.PKGST + name, "expected", target),
                call(rpc.MIRROR + name, "expected", target),
                call(rpc.CENTRAL + name, "expected", target),
            ],
        )
        with patch.object(rpc, "download", side_effect=failure) as fetch:
            with self.assertRaises(subprocess.CalledProcessError):
                rpc.pinned_jar("https://maven.elide.dev/test.jar", "expected", target)
        fetch.assert_called_once_with(
            "https://maven.elide.dev/test.jar", "expected", target
        )

    def test_reject_corrupt_mirror_without_fallback_or_partial_file(self):
        target = self.work / "test.jar"

        def corrupt(command, check):
            Path(command[command.index("-o") + 1]).write_bytes(b"bad")

        with patch("subprocess.run", side_effect=corrupt) as fetch:
            with self.assertRaisesRegex(SystemExit, "SHA-256 mismatch"):
                rpc.pinned_jar(rpc.CENTRAL + "test.jar", "expected", target)
        fetch.assert_called_once()
        self.assertFalse(target.exists())

    def test_missing_variant_does_not_fall_back(self):
        entries = json.loads(self.lock.read_text())
        ordinary = [entry for entry in entries if not entry[0].endswith("-thinlto.jar")]
        self.lock.write_text(json.dumps(ordinary))
        with self.assertRaisesRegex(SystemExit, "Missing Bemo"):
            rpc.dependencies(self.work, "osx-aarch64", thinlto=True)

    def test_reject_incompatible_manifest(self):
        for change in (
            {"sha256": "mismatch"},
            {"members": {"bitcode": []}},
            {"target": "x86_64-unknown-linux-gnu"},
            {"archive": "libbemo_ffi.a"},
        ):
            with self.subTest(change=change):
                self.package("osx-aarch64", True, **change)
                self.pin()
                with self.assertRaisesRegex(SystemExit, "Invalid ThinLTO manifest"):
                    rpc.dependencies(self.work, "osx-aarch64", thinlto=True)
