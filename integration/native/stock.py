"""Select an upstream Bazel for native builds and comparisons."""

import os
from pathlib import Path
import re
import shutil
import subprocess

from version import VERSION


def stock_bazel(cwd, native=None, *, executable=None, version=VERSION, project=False):
    """Check the launcher in its actual workspace, where Bazelisk selects a version."""
    hint = "Set BANDA_STOCK_BAZEL to the absolute path of upstream Bazel."
    if executable is None:
        executable = os.environ.get("BANDA_STOCK_BAZEL")
        if executable and not Path(executable).is_absolute():
            raise SystemExit(hint)
    name = executable or "bazel"
    found = shutil.which(str(name))
    if not found:
        raise SystemExit(f"Cannot find executable {name}. {hint}")
    # Keep the invoked name for Bazelisk and mise shims, even through a symlink.
    binary = Path(found).absolute()
    if native is not None and binary.samefile(native):
        raise SystemExit(
            f"Stock Bazel and the candidate are the same file: {binary}. {hint}"
        )

    expected = [f"bazel {version}"]
    if project:
        # The pinned sibling projects also support their own Bazelisk versions.
        pin = (Path(cwd) / ".bazelversion").read_text().strip()
        if pin != version and re.fullmatch(r"\d+\.\d+\.\d+(?:rc\d+)?", pin):
            expected.append(f"bazel {pin}")
    actual = subprocess.check_output(
        [str(binary), "--version"], cwd=cwd, text=True
    ).strip()
    if actual not in expected:
        raise SystemExit(
            f"Expected stock {' or '.join(expected)}, got {actual!r} from {binary}. {hint}"
        )
    return str(binary)
