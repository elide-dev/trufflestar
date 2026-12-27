#!/usr/bin/env python3
"""Compare native Banda, direct /bin/sh APE launches and one-time APE installs."""

import argparse
import hashlib
import json
import os
from pathlib import Path
import platform
import re
from statistics import median
import subprocess
import sys
import tempfile
from time import monotonic_ns
from zipfile import ZipFile

sys.path.insert(0, str(Path(__file__).resolve().parents[2]))
sys.path.insert(0, str(Path(__file__).resolve().parents[3] / "integration/native"))

from bench_host import cpu_name, digest
from offline_fixture import configure
from release_matrix import host_name
from upstream.metrics import observe

ROOT = Path(__file__).resolve().parents[3]
TARGET = "//:sample"
LANES = ("native", "cosmo", "installed")


def order(number):
    # Rotate first position every round, then reverse for all six orderings.
    cycle, offset = divmod(number - 1, len(LANES))
    lanes = LANES[::-1] if cycle % 2 else LANES
    return lanes[offset:] + lanes[:offset]


def verify(native, cosmo, tag, checksums, cosmo_sha256, host):
    match = re.fullmatch(r"v(\d+\.\d+\.\d+)-trufflestar\.\d+", tag)
    if not match:
        raise ValueError("Expected a tagged Banda release")
    sums = checksums or ROOT / "banda/releases" / tag / "SHA256SUMS"
    name = f"bazel-{match[1]}-trufflestar-native-{host}"
    pins = [
        sha
        for sha, file in map(str.split, sums.read_text().splitlines())
        if file == name
    ]
    if pins != [digest(native)]:
        raise ValueError(f"Missing or mismatched native pin for {name}")
    if digest(cosmo) != cosmo_sha256:
        raise ValueError("Cosmo bundle checksum mismatch")
    with ZipFile(cosmo) as archive:
        member = "banda/" + host
        if archive.namelist().count(member) != 1:
            raise ValueError(f"Expected one embedded {member}")
        with archive.open(member) as stream:
            if hashlib.file_digest(stream, "sha256").hexdigest() != pins[0]:
                raise ValueError("Cosmo payload differs from the pinned native client")
    return {"native": pins[0], "cosmo": cosmo_sha256}


def measure(argv, cwd, env, expected, pidfile=None, previous=None):
    def run():
        nonlocal start, end
        start = monotonic_ns()
        result = subprocess.run(
            argv, cwd=cwd, env=env, capture_output=True, timeout=180
        )
        end = monotonic_ns()
        if (
            result.returncode
            or result.stdout != (expected + "\n" if expected else "").encode()
        ):
            raise ValueError(
                f"Expected {expected!r}, exit {result.returncode}: "
                + result.stderr[-1500:].decode(errors="replace")
            )

    start = end = 0
    if pidfile is None:
        run()
        return {"elapsed_ns": end - start}
    # Filter the daemon samples to the command's own monotonic clock window.
    samples = observe(pidfile, run)
    pid = int(pidfile.read_text())
    if pid <= 1 or previous not in (None, pid) or any(p != pid for _, p, _ in samples):
        raise ValueError("Query changed daemon PID")
    rss = [v for instant, _, v in samples if start <= instant <= end]
    return dict(
        elapsed_ns=end - start,
        server_pid=pid,
        samples=len(rss),
        server_peak_rss=max(rss, default=None),
    )


def trial(work, args, lane, number, native_pin):
    workspace = work / "workspace"
    workspace.mkdir()
    offline = configure(workspace, "cosmo_bench")
    (workspace / "BUILD.bazel").write_text(
        'filegroup(name = "sample", srcs = ["input.txt"])\n'
    )
    (workspace / "input.txt").touch()
    env = dict(os.environ, JAVA_HOME=str(work / "missing-jdk"), TMPDIR=str(work))
    prefix = [args.native] if lane == "native" else ["/bin/sh", args.cosmo]
    phases = {}
    if lane == "installed":
        installed = work / "bazel"
        phases["install"] = measure(
            [*prefix, "--banda-install", installed], workspace, env, ""
        )
        if installed.is_symlink() or digest(installed) != native_pin:
            raise ValueError("Installed client differs from the pinned native release")
        prefix = [installed]
    base = work / "out"
    pidfile = base / "server/server.pid.txt"
    flags = [
        "--ignore_all_rc_files",
        f"--output_user_root={work}/root",
        f"--output_base={base}",
        "--max_idle_secs=60",
    ]
    command = [
        *prefix,
        *flags,
        "query",
        "--noshow_progress",
        "--lockfile_mode=off",
        "--repository_disable_download",
        "--incompatible_autoload_externally=",
        *offline,
        TARGET,
    ]
    version = measure([*prefix, "--version"], workspace, env, "bazel " + args.tag[1:])
    if base.exists() or (work / "root").exists():
        raise ValueError("Cold query requires empty installation and output roots")
    try:
        cold = measure(command, workspace, env, TARGET, pidfile)
        hot = measure(command, workspace, env, TARGET, pidfile, cold["server_pid"])
    finally:
        # Shutdown is untimed. The verified direct client can also clean up
        # after a failed shell invocation, even if extraction failed.
        if pidfile.exists():
            subprocess.run(
                [args.native, *flags, "shutdown"],
                cwd=workspace,
                env=env,
                timeout=90,
                check=True,
            )
    phases.update(version=version, cold=cold, hot=hot)
    return dict(round=number, lane=lane, phases=phases)


def summary(trials, rounds):
    runs = {(t["round"], t["lane"]): t["phases"] for t in trials}
    pairs = {(n, lane) for n in range(1, rounds + 1) for lane in LANES}
    if len(runs) != len(trials) or runs.keys() != pairs:
        raise ValueError("Missing or duplicate paired trials")
    result = {}
    for phase in ("version", "cold", "hot"):

        def values(lane):
            return [runs[n, lane][phase] for n in range(1, rounds + 1)]

        def peak(lane):
            rss = [v.get("server_peak_rss") for v in values(lane)]
            return median(rss) if all(rss) else None

        a, b, c = [[v["elapsed_ns"] for v in values(lane)] for lane in LANES]
        result[phase] = dict(
            native_ms=median(a) / 1e6,
            cosmo_ms=median(b) / 1e6,
            installed_ms=median(c) / 1e6,
            paired_delta_ms=median(y - x for x, y in zip(a, b, strict=True)) / 1e6,
            installed_paired_delta_ms=median(y - x for x, y in zip(a, c, strict=True))
            / 1e6,
            cosmo_over_native=median(y / x for x, y in zip(a, b, strict=True)),
            installed_over_native=median(y / x for x, y in zip(a, c, strict=True)),
            native_server_peak_rss=peak("native"),
            cosmo_server_peak_rss=peak("cosmo"),
            installed_server_peak_rss=peak("installed"),
        )
    return result


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    for name in ("native", "cosmo", "output"):
        parser.add_argument("--" + name, required=True, type=Path)
    parser.add_argument("--cosmo-sha256", required=True)
    parser.add_argument("--checksums", type=Path)
    parser.add_argument("--tag", required=True)
    parser.add_argument("--rounds", type=int, default=6)
    args = parser.parse_args()
    if args.rounds < 1 or args.output.exists():
        parser.error("Choose a positive round count and a new output file")
    args.native = args.native.resolve(strict=True)
    args.cosmo = args.cosmo.resolve(strict=True)
    host = host_name()
    hashes = verify(
        args.native, args.cosmo, args.tag, args.checksums, args.cosmo_sha256, host
    )
    trials = []
    for number in range(1, args.rounds + 1):
        for lane in order(number):
            with tempfile.TemporaryDirectory(prefix="banda-cosmo-") as tmp:
                trials.append(
                    trial(Path(tmp).resolve(), args, lane, number, hashes["native"])
                )
    data = dict(
        tag=args.tag,
        host=host,
        cpu=cpu_name(),
        kernel=platform.release(),
        sha256=hashes,
        target=TARGET,
        timer="monotonic_ns",
        launcher="/bin/sh",
        cold="fresh install and output base",
        rss_scope="server only",
        rounds=args.rounds,
        trials=trials,
        install_ms=median(
            t["phases"]["install"]["elapsed_ns"]
            for t in trials
            if t["lane"] == "installed"
        )
        / 1e6,
        summary=summary(trials, args.rounds),
    )
    args.output.parent.mkdir(parents=True, exist_ok=True)
    with args.output.open("x") as stream:
        json.dump(data, stream, indent=2)
        stream.write("\n")
    print(json.dumps(data["summary"], indent=2))


if __name__ == "__main__":
    main()
