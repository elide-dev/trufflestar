"""Bazel compatibility version and TruffleStar release revision."""

import hashlib
import json
import os
from pathlib import Path

HERE = Path(__file__).resolve().parent
BOOTSTRAP = (HERE.parents[1] / ".bazelversion").read_text().strip()
PINS = json.loads((HERE / "bazel-versions.json").read_text())
# Only the manual qualification workflow selects a different upstream server.
VERSION = os.environ.get("BANDA_QUALIFY_BAZEL") or BOOTSTRAP
if BOOTSTRAP not in PINS or VERSION not in PINS:
    raise SystemExit(
        f"Missing Bazel pins for bootstrap {BOOTSTRAP} or target {VERSION}"
    )
REVISION = 10
LABEL = f"{VERSION}-trufflestar.{REVISION}"


def verify_file(path, digest, name):
    checksum = hashlib.sha256()
    with path.open("rb") as stream:
        for block in iter(lambda: stream.read(1024 * 1024), b""):
            checksum.update(block)
    if checksum.hexdigest() != digest:
        raise SystemExit(f"SHA-256 mismatch for {name}")
