"""Check native build evidence and real compiler outputs without starting Bazel."""

import hashlib
import json
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest

import native


class NativeTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        self.spec = dict(target="//foo:lib", edit="foo/bar.c", archive="foo/libfoo.a")
        self.archive = self.root / "bazel-bin" / self.spec["archive"]
        self.archive.parent.mkdir(parents=True)
        self.compile = dict(
            type="CppCompile",
            label=self.spec["target"],
            success=True,
            commandLine=["cc", "-c", self.spec["edit"]],
        )
        self.pack = dict(
            type="CppArchive",
            label=self.spec["target"],
            success=True,
            primaryOutput={"uri": "file:///bazel-out/k8-fastbuild/bin/foo/libfoo.a"},
        )
        self.write("cold", {**self.compile, "label": "//dep"}, self.compile, self.pack)
        self.write("warm", self.compile, self.pack)
        self.write("hot")
        self.rows = {
            "cold": {"digest": "before"},
            "warm": {"digest": "after"},
            "hot": {"digest": "after", "non_status_actions": 0},
        }

    def write(self, phase, *actions):
        (self.root / f"{phase}.bep").write_text(
            "".join(json.dumps({"action": action}) + "\n" for action in actions)
        )

    def verify(self):
        return native.verify(self.root, self.root, self.spec, self.rows)

    def test_requires_exact_target_source_and_archive(self):
        for changed in (
            ({**self.compile, "label": "//dep"}, self.pack),
            ({**self.compile, "commandLine": ["cc", "other/bar.c"]}, self.pack),
            ({**self.compile, "success": False}, self.pack),
            (self.compile, {**self.pack, "primaryOutput": {"uri": "/bin/libfoo.a"}}),
            (self.compile,),
        ):
            with (
                self.subTest(changed=changed),
                self.assertRaisesRegex(ValueError, "warm"),
            ):
                self.write("warm", *changed)
                self.verify()

    def test_rejects_unchanged_build_work(self):
        self.write("hot", self.compile)
        with self.assertRaisesRegex(ValueError, "Unexpected work"):
            self.verify()
        self.write("hot")
        self.rows["hot"]["non_status_actions"] = 1
        with self.assertRaisesRegex(ValueError, "Unexpected work"):
            self.verify()

    def test_requires_edit_then_stable_artifact(self):
        self.archive.write_bytes(b"changed")
        with self.assertRaisesRegex(ValueError, "preserve"):
            self.verify()
        self.rows["cold"]["digest"] = "after"
        with self.assertRaisesRegex(ValueError, "did not change"):
            self.verify()

    @unittest.skipUnless(
        shutil.which("cc") and shutil.which("ar"), "requires cc and ar"
    )
    def test_actual_incremental_archive(self):
        source = self.root / "bar.c"
        source.write_text("int bar(void) { return 42; }\n")
        invoke = Path(__file__).with_name("invoke")
        for phase in ("cold", "warm"):
            subprocess.run(
                ["bash", invoke, phase, source, "cc", "-c", source, "-o", "bar.o"],
                cwd=self.root,
                check=True,
            )
            subprocess.run(
                ["ar", "rcs", self.archive, "bar.o"], cwd=self.root, check=True
            )
            self.rows[phase]["digest"] = hashlib.sha256(
                self.archive.read_bytes()
            ).hexdigest()
            if phase == "cold":
                with self.assertRaisesRegex(ValueError, "Missing edited object"):
                    native._objects(self.archive, self.spec["edit"])
        self.rows["hot"]["digest"] = self.rows["warm"]["digest"]
        self.assertEqual(self.verify()["objects"], 1)
        self.assertEqual([r["cpp_compile"] for r in self.rows.values()], [2, 1, 0])
        self.assertEqual([r["cpp_archive"] for r in self.rows.values()], [1, 1, 0])
