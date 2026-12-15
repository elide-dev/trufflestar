import json
from pathlib import Path
from tempfile import TemporaryDirectory
import unittest
import zipfile

from stage import PLATFORMS, digest, stage


class StageTest(unittest.TestCase):
    def setUp(self):
        work = TemporaryDirectory()
        self.addCleanup(work.cleanup)
        self.root = Path(work.name)
        self.tag = "v9.3.3-trufflestar.3"
        lines = []
        for target in PLATFORMS:
            self.file = self.root / f"bazel-9.3.3-trufflestar-native-{target}"
            with zipfile.ZipFile(self.file, "w") as archive:
                archive.writestr("build-label.txt", self.tag[1:])
            lines.append(f"{digest(self.file)}  {self.file.name}\n")
        (self.root / "internal.symbols.tar.gz").write_text("excluded")
        self.sums = self.root / "SHA256SUMS"
        self.sums.write_text("".join(lines))
        (self.root / self.tag).write_text(digest(self.sums))

    def publish(self, output="stage"):
        return stage(self.tag, self.root, self.root / output, self.root)

    def test_deterministic(self):
        approvals = self.publish()
        self.assertEqual(approvals, self.publish("retry"))
        self.assertEqual(len(approvals), 4)
        self.assertEqual(len(list((self.root / "stage/banda/v1/objects").glob("*/*"))), 4)
        for name, key in approvals.items():
            path = self.root / "stage" / key
            self.assertEqual(path.stem, digest(path))
            artifact, = json.loads(path.read_text())["artifacts"]
            self.assertEqual(artifact["id"], name)
            self.assertEqual(digest(self.root / "stage" / artifact["objectKey"]), artifact["sha256"])

    def test_tamper(self):
        self.file.write_bytes(b"changed")
        with self.assertRaisesRegex(ValueError, "Checksum"):
            self.publish()
        self.sums.write_text("replacement")
        with self.assertRaisesRegex(ValueError, "Unapproved"):
            self.publish("again")
