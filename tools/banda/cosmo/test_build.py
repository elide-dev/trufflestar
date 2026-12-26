"""Offline checks for malformed Banda manifests and mixed release archives."""

from hashlib import sha256
from pathlib import Path
from tempfile import TemporaryDirectory
import unittest
from zipfile import ZipFile

from build import inputs, LICENSES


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

    def package(self, client=62, server=62, label="9.4.0-trufflestar.6"):
        self.binary.write_bytes(elf(client))
        with ZipFile(self.binary, "a") as archive:
            archive.writestr("bazel-server", elf(server))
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

    def test_wrong_target(self):
        for options in (dict(client=183), dict(server=183)):
            self.package(**options)
            with self.assertRaisesRegex(ValueError, "Wrong native OS or CPU"):
                self.read()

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
