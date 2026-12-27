"""Select the source adaptations for one explicitly pinned Bazel release."""

import json
from pathlib import Path
import shutil
import subprocess
import sys

from version import VERSION

ROOT = Path(__file__).resolve().parent / "versions" / VERSION
CONFIG = ROOT / "port.json"
OPTIONS = json.loads(CONFIG.read_text()) if CONFIG.is_file() else {}


def patch_file(patch):
    """A port may replace a shared overlay without modifying the shared source."""
    replacement = ROOT / patch.name
    return replacement if replacement.is_file() else patch


def patches(shared):
    for patch in shared:
        if patch.name not in OPTIONS.get("skip", ()):
            yield patch_file(patch)
    for name in ("extra.patch", f"{sys.platform}.patch"):
        extra = ROOT / name
        if extra.is_file():
            yield extra


def java_sources(work, fork, sources, *, tests=False):
    """Patch private copies so repeated PGO and final builds start identically."""
    for source in sources:
        if source.name in OPTIONS.get("omit", ()):
            continue
        patch = ROOT / (source.name + ".patch")
        if not patch.is_file():
            yield source
            continue
        dest = work / "port"
        dest.mkdir(exist_ok=True)
        shutil.copyfile(source, dest / source.name)
        subprocess.run(
            ["patch", "-f", "-F", "0", "-p0", "-i", patch, source.name],
            cwd=dest,
            check=True,
        )
        yield dest / source.name
    if tests:
        return
    for name in OPTIONS.get("extra", ()):
        yield fork / "src/main/java" / name
