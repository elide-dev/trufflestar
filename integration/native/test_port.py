"""Qualification overlays should never alter the bootstrap source tree."""

from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

import port


class PortTest(unittest.TestCase):
    def test_platform_order_and_overrides(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            shared = [Path("upstream") / f"{name}.patch" for name in ("a", "b", "c")]
            for name in ("a", "extra", "darwin", "linux"):
                (root / f"{name}.patch").touch()
            with (
                patch.object(port, "ROOT", root),
                patch.object(port, "OPTIONS", {"skip": ["c.patch"]}),
                patch.object(port.sys, "platform", "linux"),
            ):
                self.assertEqual(
                    list(port.patches(shared)),
                    [
                        root / "a.patch",
                        shared[1],
                        root / "extra.patch",
                        root / "linux.patch",
                    ],
                )

    def test_java_patching_starts_from_original_on_each_pass(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            source = root / "Main.java"
            source.write_text("class Main {}\n")
            (root / "Main.java.patch").write_text(
                "--- Main.java\n+++ Main.java\n@@ -1 +1 @@\n-class Main {}\n+final class Main {}\n"
            )
            opts = {"omit": ["Skip.java"], "extra": ["x/Extra.java"]}
            with patch.object(port, "ROOT", root), patch.object(port, "OPTIONS", opts):
                for _ in range(2):
                    patched, extra = port.java_sources(
                        root, root, [source, root / "Skip.java"]
                    )
                    self.assertEqual(patched.read_text(), "final class Main {}\n")
                    self.assertEqual(source.read_text(), "class Main {}\n")
                    self.assertEqual(extra, root / "src/main/java/x/Extra.java")
                self.assertEqual(
                    list(port.java_sources(root, root, [], tests=True)), []
                )
