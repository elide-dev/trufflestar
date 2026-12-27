"""Run a verified TruffleCEL edit sequence with Banda and CodSpeed."""

from contextlib import contextmanager
from pathlib import Path
import shutil
import subprocess
import sys
import tarfile

from bench_host import digest
from bench_project import FIXTURE, INTERP, REV, SHA
from bench_sample import BUILTIN

# "module-0|build-0|" followed by the 28 sorted paths in //:ci_sources.
EXPECTED = "d229a613073c7d51777ffe4f6ec9e95fdd6ca0480de92390052d7f27ff605fc5"


def project(args, work, startup, profile):
    with project_cases(args, work, startup) as (workspace, cases):
        profile(args, work, workspace, cases)


@contextmanager
def project_cases(args, work, startup):
    """Hold the verified fixture and its server open until the caller finishes."""
    if args.profile_server:
        startup = [*startup, f"--install_base={work}/install"]
    archive = args.project.resolve(strict=True)
    if digest(archive) != SHA:
        sys.exit("Unexpected TruffleCEL archive checksum")
    if not hasattr(tarfile, "data_filter"):
        sys.exit("Use Python with tar extraction filters (3.12 or newer).")
    with tarfile.open(archive) as source:
        source.extractall(work, filter="data")
    workspace = work / f"trufflecel-{REV}"
    bash = shutil.which("bash")
    if not bash or (
        not args.check_only
        and sys.platform == "darwin"
        and Path(bash).resolve() == Path("/bin/bash")
    ):
        sys.exit("Put an unprotected Bash first in PATH for profiling.")
    for filename, template, token in [
        (
            "BUILD.bazel",
            (workspace / "BUILD.bazel").read_text()
            + "\n"
            + (FIXTURE / "overlay.txt").read_text(),
            '"build-0"',
        ),
        ("ts_probe.bzl", (FIXTURE / "ts_probe.bzl").read_text(), "module-0|"),
    ]:
        if template.count(token) != 1:
            sys.exit(f"Ambiguous edit in {filename}")
        (workspace / filename).write_text(template)
        for index in (0, 1):
            (work / f"{filename}.{index}").write_text(
                template.replace(token, token.replace("0", str(index)))
            )
    policy = work / "no-downloads"
    policy.write_text("block *\n")
    flags = ["build", "//:ts_probe", "--jobs=4", "--disk_cache=", "--noshow_progress"]
    offline = [
        *flags,
        "--repository_disable_download",
        f"--downloader_config={policy}",
        "--lockfile_mode=error",
    ]
    output = workspace / "bazel-bin/ts-result.txt"
    pid = work / "output/server/server.pid.txt"

    def invoke(*command):
        return subprocess.check_output(
            [*startup, *command], cwd=workspace, text=True, timeout=180
        ).strip()

    def shutdown(*options):
        # Report cleanup problems without hiding the original preflight or profiler error.
        failed = sys.exc_info()[0] is not None
        try:
            invoke(*options, "shutdown")
        except (OSError, subprocess.SubprocessError) as error:
            if not failed:
                raise
            print(f"Daemon cleanup failed: {error}", file=sys.stderr)

    def exercise(mode, *options):
        return [
            bash,
            str(Path(__file__).with_name("project-build").resolve()),
            mode,
            str(work),
            str(len(startup) + len(options)),
            *startup,
            *options,
            *offline,
        ]

    # Check selection in a disposable traced daemon. Keep stderr tracing out of all samples.
    trace = ["--host_jvm_args=-Dtrufflestar.trace=true"]
    if args.rpc_allocator or args.leak_level:
        trace.append("--host_jvm_args=-Dtrufflestar.rpc.trace=true")
    try:
        probe = subprocess.run(
            [*startup, *trace, *flags, "--lockfile_mode=update"],
            cwd=workspace,
            text=True,
            capture_output=True,
            timeout=180,
        )
        if probe.returncode or not all(
            f"/ts_probe.bzl%{fn}" in probe.stderr for fn in ("<toplevel>", "_emit")
        ):
            sys.exit(
                f"Missing TruffleStar evaluation in preflight\n{probe.stderr[-1200:]}"
            )
    finally:
        shutdown(*trace)

    if args.rpc_allocator or args.leak_level:
        log = (work / "output/java.log").read_text(errors="replace")
        if "Bemo created native command channel" not in log:
            sys.exit("Missing Bemo command channel in preflight")
        if (
            args.leak_level
            and f"Netty leak detection={args.leak_level.upper()} " not in log
        ):
            sys.exit("Unexpected Netty leak detection level in preflight")
        if args.rpc_allocator:
            reports = [
                line
                for line in log.splitlines()
                if "Bemo mimalloc version=" in line
                or "Bemo unmanaged allocations=" in line
            ]
            if args.rpc_allocator == "pooled":
                if reports:
                    sys.exit("Expected Netty pooled buffers in preflight")
            elif (
                not reports
                or f"Bemo {args.rpc_allocator} " not in reports[-1]
                or not reports[-1].endswith(" live_bytes=0")
            ):
                sys.exit("Missing or unbalanced native allocator in preflight")

    if args.bemo_gzip:
        # An unsupported server can accept a property without using it.
        probe = subprocess.run(
            [
                *startup,
                "--batch",
                "--host_jvm_args=-Dtrufflestar.rpc.trace=true",
                *offline,
                f"--profile={work / 'probe.json.gz'}",
            ],
            cwd=workspace,
            capture_output=True,
            text=True,
            timeout=180,
        )
        if probe.returncode or "Bemo compressed JSON profile" not in probe.stderr:
            sys.exit(f"Missing Bemo gzip in preflight\n{probe.stderr[-1200:]}")

    try:
        invoke(*offline)
        if digest(output) != EXPECTED:
            sys.exit("Unexpected TruffleCEL build result")
        expected = output.read_text()
        (work / "expected").write_text(expected)
        daemon = pid.read_text().strip()
        if not daemon.isdecimal() or invoke("info", "server_pid") != daemon:
            sys.exit("Expected one live server")
        if args.profile_server:
            shutdown()
            cases = [("TruffleCEL / foreground daemon cycle", exercise("server"))]
            if args.cold:
                cases = [
                    ("TruffleCEL / cold daemon / workspace", exercise("cold")),
                    (
                        "TruffleCEL / cold daemon / interpreter",
                        exercise("cold", INTERP),
                    ),
                    ("TruffleCEL / cold daemon / built-in", exercise("cold", BUILTIN)),
                ]
            for _, command in cases:
                subprocess.run(command, cwd=workspace, check=True)
            yield workspace, cases
        else:
            (work / "daemon").write_text(daemon)
            cases = []
            for mode in ("unchanged", "BUILD", "module"):
                command = exercise(mode)
                for _ in range(2):
                    subprocess.run(command, cwd=workspace, check=True)
                if output.read_text() != expected:
                    sys.exit(f"Stale output after {mode} preflight")
                cases.append((f"TruffleCEL / {mode}", command))
            yield workspace, cases
            if invoke("info", "server_pid") != daemon:
                sys.exit("The measured build restarted its daemon. Discard this run.")
    finally:
        shutdown()
