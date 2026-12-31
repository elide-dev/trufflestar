"""Replay published Banda and stock Bazel in a fresh, private benchmark directory."""

import argparse
import json
import os
from pathlib import Path
import re
import subprocess
import sys
import tempfile

HERE = Path(__file__).resolve().parent
TOOLS = HERE.parent
sys.path.insert(0, str(TOOLS.parent / "integration/native"))
sys.path.insert(0, str(TOOLS))

from bench_project import REV, SHA  # noqa: E402
import release_matrix as matrix  # noqa: E402
from version import BOOTSTRAP, LABEL  # noqa: E402


def release(work, tag, host):
    if not re.fullmatch(r"v" + re.escape(BOOTSTRAP) + r"-trufflestar\.[0-9]+", tag):
        raise ValueError("The release and stock Bazel must have the same base")
    pin = (HERE / "pins" / tag).read_text().strip()
    url = f"https://github.com/elide-dev/trufflestar/releases/download/{tag}"
    sums = work / tag / "SHA256SUMS"
    matrix.download(f"{url}/SHA256SUMS", pin, sums)
    name = f"bazel-{BOOTSTRAP}-trufflestar-native-{host}"
    (digest,) = [
        line.split()[0]
        for line in sums.read_text().splitlines()
        if line.endswith("  " + name)
    ]
    binary = sums.parent / "bazel"
    matrix.download(f"{url}/{name}", digest, binary)
    binary.chmod(0o755)
    if (
        subprocess.check_output([binary, "--version"], text=True).strip()
        != "bazel " + tag[1:]
    ):
        raise ValueError(f"Wrong build label for {tag}")
    return binary


def replay(work, output, tag, baseline):
    host = matrix.host_name()
    if host not in ("linux-x86_64", "darwin-arm64"):
        raise ValueError(f"Unsupported release benchmark host {host}")
    matrix.fetch(work, BOOTSTRAP, binary_only=True)
    stock = work / "bin/bazel"
    native = release(work, tag, host)
    previous = release(work, baseline, host)
    fixture = work / "trufflecel.tar.gz"
    matrix.download(
        f"https://codeload.github.com/elide-dev/trufflecel/tar.gz/{REV}", SHA, fixture
    )
    output.mkdir(parents=True, exist_ok=False)
    for name, count, options in (
        ("build", 8, ["--release"]),
        ("edits", 30, ["--held-out", fixture]),
    ):
        path = output / (name + ".json")
        subprocess.run(
            [
                sys.executable,
                TOOLS / "bench-build",
                *options,
                "--runs",
                str(count),
                "--require-metrics",
                "--retention",
                "--stock",
                stock,
                "--native",
                native,
                "--baseline-native",
                previous,
                "--json",
                path,
            ],
            check=True,
        )
        report = json.loads(path.read_text())
        subprocess.run([sys.executable, TOOLS / "report-bench", path], check=True)
        if name == "build":
            report = report["metadata"]
        print(host, report["cpu"], report["kernel"], report["sha256"], flush=True)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("output", type=Path)
    parser.add_argument("--tag", default="v" + LABEL)
    parser.add_argument("--baseline", default="v9.4.0-trufflestar.10")
    args = parser.parse_args()
    if args.tag == args.baseline:
        parser.error("Select distinct Banda releases")
    with tempfile.TemporaryDirectory(prefix="banda-replay-") as directory:
        work = Path(directory)
        home = work / "home"
        home.mkdir()
        # Preserve the runner's tool lookup, but discard inherited Bazel, compiler,
        # and user settings. Every invocation gets new install and output roots.
        keep = {
            k: os.environ[k] for k in ("PATH", "USER", "LOGNAME") if k in os.environ
        }
        os.environ.clear()
        os.environ.update(
            keep,
            HOME=str(home),
            XDG_CACHE_HOME=str(home / ".cache"),
            TMPDIR=directory,
            LANG="en_US.UTF-8" if sys.platform == "darwin" else "C.UTF-8",
            GIT_CONFIG_NOSYSTEM="1",
            GIT_TERMINAL_PROMPT="0",
        )
        replay(work, args.output.resolve(), args.tag, args.baseline)


if __name__ == "__main__":
    main()
