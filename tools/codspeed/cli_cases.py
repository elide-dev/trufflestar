"""Expected stdout for the four native TruffleStar profiling workloads."""

from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
WORKSPACE = Path(__file__).resolve().parent / "workspace"
CASES = (
    (
        ROOT,
        "examples/catalog",
        """filegroup(name = "manual_0", srcs = ["docs/README.md"])
filegroup(name = "manual_1", srcs = ["docs/guide/start.md"])
filegroup(name = "manual", srcs = [":manual_0", ":manual_1"])
filegroup(name = "index", srcs = ["docs/README.md"])
""",
    ),
    (WORKSPACE, "loop", 'filegroup(name = "loop_8394000", srcs = [])\n'),
    (WORKSPACE, "manifest", 'filegroup(name = "manifest_3000_999", srcs = [])\n'),
    (WORKSPACE, "hot", 'filegroup(name = "hot_1250025000", srcs = [])\n'),
)
