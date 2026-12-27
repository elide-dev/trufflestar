"""Incremental workspace measurements on a pinned TruffleCEL archive."""

from contextlib import ExitStack, contextmanager
import json
import math
import os
from pathlib import Path
import platform
import shutil
from statistics import median
import subprocess
import tarfile

from bench_host import cpu_name, digest
from bench_metrics import measure
from bench_sample import BUILTIN, VERSION

REV = "b2d861b04420fa6640a98fe9a3390358fb4d76a7"
SHA = "1b2da24e53fe650b1138540a71b7c7a790e4051e9e02fdc1b45d7f49a73fbfa3"
FIXTURE = Path(__file__).with_name("heldout")
WORKSPACE = "--host_jvm_args=-Dtrufflestar.workspace=true"
JIT = [
    "--host_jvm_args=-Dpolyglot.engine.AllowExperimentalOptions=true",
    "--host_jvm_args=-Dpolyglot.engine.CompileImmediately=true",
    "--host_jvm_args=-Dpolyglot.engine.BackgroundCompilation=false",
    "--host_jvm_args=-Dpolyglot.engine.CompileOnly=ts_probe.bzl",
]
INTERP = "--host_jvm_args=-Dpolyglot.engine.Compilation=false"


def summary(rows):
    totals = {}
    for phase, readings in rows.items():
        wall = sorted(m["seconds"] * 1000 for m in readings)
        totals[phase] = {
            "p50_ms": median(wall),
            "p95_ms": wall[math.ceil(0.95 * len(wall)) - 1],
            "max_ms": max(wall),
            "instructions": median(
                sum(m[p]["instructions"] for p in ("client", "server"))
                for m in readings
            ),
            "server_mib": median(m["server"]["peak_rss_bytes"] for m in readings)
            / 2**20,
        }
    return totals


def benchmark(work, args, stock_binary):
    archive = args.held_out.resolve()
    if digest(archive) != SHA:
        raise SystemExit("Unexpected TruffleCEL archive checksum")
    projects = work / "tree-a" if args.paired else work
    with tarfile.open(archive) as source:
        source.extractall(projects, filter="data")
    cwd = projects / f"trufflecel-{REV}"
    build = cwd / "BUILD.bazel"
    initial = build.read_text() + "\n" + (FIXTURE / "overlay.txt").read_text()
    code = (FIXTURE / "ts_probe.bzl").read_text()
    env = dict(os.environ, USE_BAZEL_VERSION=VERSION)
    stock = stock_binary(args.stock, cwd, env)
    native = args.native.resolve()
    version = subprocess.check_output([stock, "--version"], text=True, env=env).strip()
    if version != f"bazel {VERSION}":
        raise SystemExit(f"Expected stock Bazel {VERSION}, got {version}")
    variants = {
        "stock": [stock],
        "default": [native],
        "builtin": [native, BUILTIN],
        "interp": [native, WORKSPACE, INTERP],
        "jit": [native, WORKSPACE, *JIT],
    }
    flags = [
        "build",
        "//:ts_probe",
        "--jobs=4",
        "--disk_cache=",
        "--lockfile_mode=update" if args.paired else "--lockfile_mode=off",
        "--noshow_progress",
    ]
    reference = None
    report = {
        "revision": REV,
        "bazel": VERSION,
        "native_version": subprocess.check_output(
            [native, "--version"], text=True
        ).strip(),
        "os": platform.system(),
        "arch": platform.machine(),
        "cpu": cpu_name(),
        "kernel": platform.release(),
        "sha256": {"stock": digest(stock), "native": digest(native)},
        "observations": {},
        "summary": {},
    }

    if args.baseline_native:
        previous = args.baseline_native[0].resolve()
        variants["baseline"] = [previous]
        report["sha256"]["baseline"] = digest(previous)
        report["baseline_version"] = subprocess.check_output(
            [previous, "--version"], text=True
        ).strip()

    workspaces = dict.fromkeys(variants, cwd)
    if args.paired:
        # Avoid competing edits, output symlinks and file watchers between live daemons.
        workspaces["baseline"] = shutil.copytree(
            cwd, work / "tree-b" / cwd.name, symlinks=True
        )
        report["schedule"] = "alternating cycles, default first on odd cycles"

    @contextmanager
    def server(mode, preflight):
        nonlocal reference
        cwd = workspaces[mode]
        build = cwd / "BUILD.bazel"
        module = cwd / "ts_probe.bzl"
        out = work / mode
        trace = work / "jit.log"
        startup = [*variants[mode], "--ignore_all_rc_files", f"--output_base={out}"]
        if preflight and mode in ("default", "baseline", "interp", "jit"):
            startup += ["--host_jvm_args=-Dtrufflestar.trace=true"]
        if preflight and mode == "jit":
            startup += [
                "--host_jvm_args=-Dpolyglot.engine.TraceCompilationDetails=true",
                f"--host_jvm_args=-Dpolyglot.log.file={trace}",
            ]
        rows = {"unchanged": [], "build_edit": [], "module_edit": []}
        pid_file = out / "server/server.pid.txt"

        def invoke(*command):
            result = subprocess.run(
                [*startup, *command],
                cwd=cwd,
                env=env,
                text=True,
                capture_output=True,
                timeout=180,
            )
            if result.returncode:
                raise RuntimeError(result.stderr[-1800:])
            return result.stderr

        def validate(b, m):
            nonlocal reference
            actual = (cwd / "bazel-bin/ts-result.txt").read_text()
            prefix = f"module-{m}|build-{b}|"
            if reference is None:
                reference = actual.removeprefix(prefix)
                if ".github/" not in reference or "VERSION" not in reference:
                    raise RuntimeError("Expected CI inputs")
            if actual != prefix + reference:
                raise RuntimeError(f"{mode} stale or divergent output for {prefix}")

        build.write_text(initial)
        module.write_text(code)
        try:
            log = invoke(*flags)
            validate(0, 0)
            pid = int(pid_file.read_text())

            def check_trace(log, reload, emitted):
                if mode in ("default", "baseline", "interp", "jit") and (
                    ("/ts_probe.bzl%<toplevel>" in log) != reload
                    or ("/ts_probe.bzl%_emit" in log) != emitted
                ):
                    raise RuntimeError(f"{mode} unexpected module reuse or evaluation")

            if preflight:
                check_trace(log, True, True)

            def cycle(n):
                for phase in rows:
                    if phase == "build_edit":
                        build.write_text(initial.replace('"build-0"', f'"build-{n}"'))
                    if phase == "module_edit":
                        module.write_text(code.replace("module-0|", f"module-{n}|"))
                    if preflight:
                        check_trace(
                            invoke(*flags), phase == "module_edit", phase != "unchanged"
                        )
                    else:
                        result, metrics = measure(
                            [*startup, *flags],
                            cwd=cwd,
                            env=env,
                            output_base=out,
                            daemon=True,
                        )
                        if result.returncode:
                            raise RuntimeError(result.stdout[-1800:])
                        if any(
                            not metrics[p][k]
                            for p in ("server", "client")
                            for k in ("instructions", "peak_rss_bytes")
                        ):
                            raise RuntimeError(
                                f"{mode} {phase} incomplete metrics {metrics['notes']}"
                            )
                        rows[phase].append(metrics)
                    if int(pid_file.read_text()) != pid:
                        raise RuntimeError("Daemon restarted")
                    validate(n - (phase == "unchanged"), n - (phase != "module_edit"))

            yield cycle, rows
        finally:
            invoke("shutdown")
        if preflight and mode == "jit":
            log = trace.read_text()
            if "opt failed" in log or not any(
                "opt done" in line
                and "|Tier 2|" in line
                and "/ts_probe.bzl%_emit" in line
                for line in log.splitlines()
            ):
                raise RuntimeError("Missing successful Tier 2 rule compilation")

    modes = ("default", "baseline") if args.paired else tuple(variants)
    preflight_modes = ("stock", *modes) if args.paired else modes
    for mode in preflight_modes:
        with server(mode, True) as (cycle, _):
            cycle(1)
        print(f"{mode} verified", flush=True)
    flags.append("--repository_disable_download")
    if args.paired:
        # --repository_disable_download alone permits registry metadata traffic.
        policy = work / "no-downloads"
        policy.write_text("block *\n")
        flags.remove("--lockfile_mode=update")
        flags.extend(["--lockfile_mode=error", f"--downloader_config={policy}"])
    # Sequential runs retain the low-memory single-server behavior. Paired runs
    # warm both daemons first and balance which one goes first across cycles.
    groups = [modes] if args.paired else [(m,) for m in modes]
    for group in groups:
        with ExitStack() as stack:
            cycles = {}
            for mode in group:
                cycle, rows = stack.enter_context(server(mode, False))
                cycles[mode] = cycle
                report["observations"][mode] = rows
            for n in range(1, args.runs + 1):
                order = group if n % 2 else reversed(group)
                for mode in order:
                    cycles[mode](n)
        for mode in group:
            report["summary"][mode] = summary(report["observations"][mode])
            print(mode, report["summary"][mode], flush=True)
    args.json.parent.mkdir(parents=True, exist_ok=True)
    args.json.write_text(json.dumps(report, indent=2) + "\n")
