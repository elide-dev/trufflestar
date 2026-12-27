"""Offline checks for the opt-in Bemo checkout and private allocator."""

import hashlib
import json
from pathlib import Path
import subprocess
import tempfile
import unittest
from unittest.mock import patch

import bemo_source
import elide_llvm
import rpc


class BemoSourceTest(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name).resolve()
        self.archive = self.root / "build/bitcode/libbemo_ffi_thinlto.a"
        self.archive.parent.mkdir(parents=True)
        self.archive.write_bytes(b"archive")
        self.manifest = {
            "schema": 1,
            "archive": self.archive.name,
            "profile": "bitcode",
            "rustflags": "-Clinker-plugin-lto",
            "toolchain": {"llvm": "23.1.6", "elideToolchain": "2026.12.3"},
            "sha256": hashlib.sha256(self.archive.read_bytes()).hexdigest(),
            "target": rpc.TRIPLES["osx-aarch64"],
            "members": {"bitcode": ["bemo.o"]},
            "seamFingerprint": bemo_source.SEAM,
        }
        headers = self.root / "include"
        headers.mkdir()
        for name in ("bemo.h", "elide_transport.h"):
            (headers / name).write_text(name)

    def stage(self, *, revision=bemo_source.REVISION, status="", **changes):
        (self.archive.parent / "manifest.json").write_text(
            json.dumps({**self.manifest, **changes})
        )
        with (
            patch.object(subprocess, "check_output", side_effect=[revision, status]),
            patch.object(elide_llvm, "mimalloc_flags", return_value=["mimalloc"]),
        ):
            return bemo_source.stage(self.root, self.root, "osx-aarch64", self.root)

    def test_stage_source(self):
        flags = self.stage()
        out = self.root / "bemo-source"
        self.assertEqual((out / "libbemo_ffi.a").read_bytes(), b"archive")
        self.assertEqual((out / "bemo.h").read_text(), "bemo.h")
        self.assertEqual((out / "elide_transport.h").read_text(), "elide_transport.h")
        self.assertEqual(
            flags,
            [
                f"-H:CLibraryPath={out}",
                f"--native-compiler-options=-I{out}",
                "mimalloc",
            ],
        )

    def test_require_source_and_manifest(self):
        for change in (
            {"revision": "other"},
            {"status": "M include/bemo.h"},
            {"sha256": "different"},
            {"seamFingerprint": "old"},
            {"target": "x86_64-unknown-linux-gnu"},
            {"members": {"bitcode": []}},
            {"members": {"bitcode": "wrong"}},
            {"archive": "other.a"},
            {"profile": "release"},
            {"rustflags": ""},
            {"toolchain": {"llvm": "23.1.6", "elideToolchain": "other"}},
        ):
            with self.subTest(change=change), self.assertRaises(SystemExit):
                self.stage(**change)

    def test_require_netty_pin(self):
        (self.root / f"netty-codec-http2-{bemo_source.NETTY}-sources.jar").touch()
        with self.assertRaisesRegex(SystemExit, "Checksum mismatch"):
            bemo_source.frame_reader(self.root)

    def test_mimalloc_linkage(self):
        exports = "T _mi_zalloc_aligned\nT _mi_free\nT _mi_version\n"

        def flags(target, *libraries):
            with (
                patch.object(elide_llvm, "verify_bitcode"),
                patch.object(subprocess, "check_output", side_effect=libraries),
            ):
                return elide_llvm.mimalloc_flags(self.root, target, self.archive)

        linux = "linux-x86_64-gnu"
        apple = "osx-aarch64"
        self.assertEqual(flags(linux, exports), [])
        self.assertTrue(flags(apple, exports, "")[0].endswith("/libmimalloc.a"))
        with self.assertRaisesRegex(SystemExit, "both supply"):
            flags(apple, exports, exports)
        with self.assertRaisesRegex(SystemExit, "override"):
            flags(linux, exports + "T malloc\n")
        with self.assertRaisesRegex(SystemExit, "Missing"):
            flags(linux, "T mi_free\n")
        with self.assertRaisesRegex(SystemExit, "supported Bemo host"):
            flags(None)
