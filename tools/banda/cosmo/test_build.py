"""Offline checks for malformed Banda manifests and mixed release archives."""

from hashlib import sha256
from pathlib import Path
import sys
from tempfile import TemporaryDirectory
import unittest
from unittest.mock import patch
from zipfile import ZipFile

import check
from build import inputs, LICENSES, store_loader


def elf(machine):
    return b"\x7fELF\x02\x01" + bytes(12) + machine.to_bytes(2, "little")


class BundleTest(unittest.TestCase):
    def setUp(self):
        directory = TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        self.root = Path(directory.name)
        self.tag = "v9.4.0-trufflestar.6"
        self.license = self.root / LICENSES
        self.license.write_text("notices")
        self.binary = self.root / "bazel-9.4.0-trufflestar-native-linux-x86_64"
        self.sums = self.root / "SHA256SUMS"
        self.package()

    def package(
        self, client=62, server=62, label="9.4.0-trufflestar.6", name="bazel-server"
    ):
        pe = b"MZ" + bytes(58) + (64).to_bytes(4, "little") + b"PE\0\0\x64\x86"
        windows = self.binary.suffix == ".exe"
        self.binary.write_bytes(pe if windows else elf(client))
        with ZipFile(self.binary, "a") as archive:
            archive.writestr(name, pe if windows else elf(server))
            archive.writestr("build-label.txt", label)
            archive.writestr("install_base_key", "key")
        self.sums.write_text(
            "".join(
                f"{sha256(file.read_bytes()).hexdigest()}  {file.name}\n"
                for file in (self.license, self.binary)
            )
        )

    def read(self, require_all=False):
        return inputs(self.tag, self.root, self.sums, require_all)

    def test_incomplete(self):
        self.assertEqual(self.read()["banda/linux-x86_64"], self.binary.read_bytes())
        with self.assertRaisesRegex(ValueError, "windows-arm64"):
            self.read(require_all=True)

    def test_loader_is_one_exact_block_inside_a_self_extracting_archive(self):
        path = self.root / "bundle.com"
        path.write_bytes(b"launcher" * 127)
        with ZipFile(path, "a") as archive:
            for i, size in enumerate((9072, 9249, 38696)):
                target = f"host-{i}"
                payload = bytes([i + 1]) * size
                block = store_loader(archive, target, payload)
                self.assertEqual(archive.read("loaders/" + target), payload)
                with path.open("rb") as stream:
                    stream.seek(block * size)
                    self.assertEqual(stream.read(size), payload)

    def test_wrong_target(self):
        for options in (dict(client=183), dict(server=183)):
            self.package(**options)
            with self.assertRaisesRegex(ValueError, "Wrong native OS or CPU"):
                self.read()

    def test_server_filename_matches_client(self):
        self.package(name="bazel-server.exe")
        with self.assertRaisesRegex(ValueError, "Missing bazel-server "):
            self.read()
        self.binary = self.root / "bazel-9.4.0-trufflestar-native-windows-x86_64.exe"
        self.package()
        with self.assertRaisesRegex(ValueError, r"Missing bazel-server\.exe "):
            self.read()
        self.package(name="bazel-server.exe")
        self.assertIn("banda/windows-x86_64", self.read())

    def test_relative_loader(self):
        argv = ["check.py", "banda.com", "--tag", self.tag, "--loader", "bin/ape"]
        with patch.object(sys, "argv", argv), patch.object(check, "check") as run:
            check.main()
        self.assertEqual(run.call_args.args[2], Path("bin/ape").resolve())

    def test_wrong_label(self):
        self.package(label="9.4.0-trufflestar.5")
        with self.assertRaisesRegex(ValueError, "Wrong build label"):
            self.read()

    def test_checksum(self):
        self.binary.write_bytes(b"changed")
        with self.assertRaisesRegex(ValueError, "Checksum mismatch"):
            self.read()
        self.sums.write_text(self.sums.read_text() * 2)
        with self.assertRaisesRegex(ValueError, "duplicate checksum"):
            self.read()
