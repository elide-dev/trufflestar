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
from bench_metrics import measure, resident_bytes, server_log_timings
from bench_sample import BUILTIN, VERSION
from upstream.metrics import GC_KEYS, IDLE_SECONDS, retention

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
HEAP_KEYS = (
    "used-heap-size",
    "committed-heap-size",
    "max-heap-size",
    "gc-count",
    "gc-time",
)
RETENTION_CONFIG = {
    "idle_seconds": IDLE_SECONDS,
    "info_keys": GC_KEYS,
    "rss_unit": "bytes",
}


def heap_diagnostics(invoke, pid):
    """Measure retention once, after the last timed build in both workspaces."""
    rss = resident_bytes(pid)
    info = dict(
        line.split(": ", 1) for line in invoke("info", *HEAP_KEYS).stdout.splitlines()
    )
    retained = invoke("info", "used-heap-size-after-gc").stdout.strip()
    return {
        "rss_bytes": rss,
        "info": {key: info[key] for key in HEAP_KEYS},
        "used-heap-size-after-gc": retained,
        "rss_after_gc_bytes": resident_bytes(pid),
    }


def replace_targets(invoke, formatter, flags, verify=False):
    """Displace TruffleEvaluator's 512 cached targets outside the edit measurements."""

    def query(calls):
        # Separate lambda sites have distinct resolver identities. Calling one
        # function in a comprehension would exercise only one cached target.
        body = ",".join(f"(lambda: {i})()" for i in range(calls))
        formatter.write_text(f"def format(target):\n    return len([{body}])\n")
        result = invoke(
            "cquery", *flags[1:], "--output=starlark", f"--starlark:file={formatter}"
        )
        if result.stdout.strip() != str(calls):
            raise RuntimeError("Unexpected cquery formatter output")
        if verify and result.stderr.count(f"{formatter.name}%lambda") != calls:
            raise RuntimeError("Expected one Truffle target per lambda")

    if verify:
        query(512)
        return

    # Prime cquery first. Report both heap sizes, including the replacement
    # programs themselves, and run the same probe on the built-in evaluator.
    def samples():
        # The first GC can race background cquery cleanup. Keep all readings.
        return [
            invoke("info", "used-heap-size-after-gc").stdout.strip() for _ in range(3)
        ]

    query(0)
    before = samples()
    query(512)
    after = samples()
    return {"before": before, "after": after}


def summary(rows):
    totals = {}
    for phase, readings in rows.items():
        wall = sorted(m["seconds"] * 1000 for m in readings)
        rss = [m["server"]["peak_rss_bytes"] / 2**20 for m in readings]
        totals[phase] = {
            "p50_ms": median(wall),
            "p95_ms": wall[math.ceil(0.95 * len(wall)) - 1],
            "max_ms": max(wall),
            "instructions": median(
                sum(m[p]["instructions"] for p in ("client", "server"))
                for m in readings
            ),
            "server_mib": median(rss),
            "server_max_mib": max(rss),
            "server_last_mib": rss[-1],
        }
    return totals


def gc_events(path, offset):
    """Count events emitted within the RPC interval, without storing log text."""
    with path.open("rb") as stream:
        stream.seek(offset)
        chunk = stream.read()
    return {
        "triggers": chunk.count(b"[gc] Trigger:"),
        "mark_starts": chunk.count(b") Pause Init Mark "),
        "final_updates": chunk.count(b") Pause Final Update Refs "),
    }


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
    if args.retention:
        report["retention"] = dict(RETENTION_CONFIG, samples={})

    if args.baseline_native:
        previous = args.baseline_native[0].resolve()
        variants["baseline"] = [previous]
        report["sha256"]["baseline"] = digest(previous)
        report["baseline_version"] = subprocess.check_output(
            [previous, "--version"], text=True
        ).strip()

    workspaces = dict.fromkeys(variants, cwd)
    peer = "baseline" if args.baseline_native else "stock"
    if args.paired:
        # Avoid competing edits, output symlinks and file watchers between live daemons.
        workspaces[peer] = shutil.copytree(
            cwd, work / "tree-b" / cwd.name, symlinks=True
        )
        report["schedule"] = "alternating cycles, default first on odd cycles"
        if args.diagnose:
            report["diagnostic"] = True
            report["heap"] = {}
            variants["baseline_builtin"] = [previous, BUILTIN]
            workspaces["baseline_builtin"] = workspaces["baseline"]

    if args.trace_gc:
        report["trace_gc"] = True
        for mode, startup in variants.items():
            if mode != "stock":
                startup.append("--host_jvm_args=-XX:+PrintGC")
    if args.replant_symlinks:
        report["replant_symlinks"] = args.replant_symlinks
        for mode, startup in variants.items():
            side = "baseline" if mode.startswith("baseline") else "native"
            if mode != "stock" and side == args.replant_symlinks:
                startup.append("--host_jvm_args=-Dtrufflestar.reuseSymlinks=false")
    if args.native_tlab_kib or args.baseline_tlab_kib:
        report["tlab_kib"] = {
            "native": args.native_tlab_kib,
            "baseline": args.baseline_tlab_kib,
        }
        for mode, startup in variants.items():
            side = "baseline" if mode.startswith("baseline") else "native"
            size = report["tlab_kib"][side]
            if mode != "stock" and size:
                startup.append(f"--host_jvm_args=-XX:TLABSize={size}k")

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
            return result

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
            log = invoke(*flags).stderr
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
                            invoke(*flags).stderr,
                            phase == "module_edit",
                            phase != "unchanged",
                        )
                    else:
                        output = [] if args.diagnose else None
                        if args.trace_gc:
                            gc_log = out / "server/jvm.out"
                            offset = gc_log.stat().st_size
                        result, metrics = measure(
                            [*startup, *flags],
                            cwd=cwd,
                            env=env,
                            output_base=out,
                            daemon=True,
                            trace=output,
                        )
                        if args.trace_gc:
                            metrics["gc"] = gc_events(gc_log, offset)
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
                        if output is not None:
                            metrics["client_output_ms"] = dict(output)
                        rows[phase].append(metrics)
                    if int(pid_file.read_text()) != pid:
                        raise RuntimeError("Daemon restarted")
                    validate(n - (phase == "unchanged"), n - (phase != "module_edit"))

            if (
                args.trace_gc
                and not preflight
                and b"Using Shenandoah" not in (out / "server/jvm.out").read_bytes()
            ):
                raise RuntimeError(
                    "Expected a Shenandoah GC log on both native daemons"
                )
            yield cycle, rows
            if args.retention and not preflight:
                report["retention"]["samples"][mode] = retention(
                    pid_file, pid, lambda *keys: invoke("info", *keys).stdout
                )
            if args.diagnose and not preflight:
                report["heap"][mode] = heap_diagnostics(invoke, pid)
                report["heap"][mode]["replace_targets"] = replace_targets(
                    invoke, out / "replace.bzl", flags
                )
                if int(pid_file.read_text()) != pid:
                    raise RuntimeError("Daemon restarted during heap diagnostics")
            elif args.diagnose and mode in ("default", "baseline"):
                replace_targets(invoke, out / "replace.bzl", flags, verify=True)
        finally:
            invoke("shutdown")
        if args.diagnose and not preflight:
            # The server buffers log writes. Read once after shutdown, skipping
            # the single warmup build and requiring exactly one record per RPC.
            commands = server_log_timings(out / "java.log")[1:]
            measured = (
                row
                for cycle_rows in zip(*rows.values(), strict=True)
                for row in cycle_rows
            )
            for row, timing in zip(measured, commands, strict=True):
                row["command_thread"] = timing
        if preflight and mode == "jit":
            log = trace.read_text()
            if "opt failed" in log or not any(
                "opt done" in line
                and "|Tier 2|" in line
                and "/ts_probe.bzl%_emit" in line
                for line in log.splitlines()
            ):
                raise RuntimeError("Missing successful Tier 2 rule compilation")

    groups = [("default", peer)] if args.paired else [(m,) for m in variants]
    if args.diagnose:
        groups.append(("builtin", "baseline_builtin"))
    # Always establish the reference with stock first, including when stock
    # is also the peer measured in the paired run.
    preflight_modes = ["stock"]
    preflight_modes.extend(
        mode for group in groups for mode in group if mode != "stock"
    )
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
