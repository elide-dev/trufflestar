"""Bazel compatibility version and TruffleStar release revision."""

from pathlib import Path

VERSION = (Path(__file__).resolve().parents[2] / ".bazelversion").read_text().strip()
REVISION = 7
LABEL = f"{VERSION}-trufflestar.{REVISION}"
