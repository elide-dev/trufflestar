"""Isolated upstream builds, verified through Bazel's Build Event Protocol."""

import hashlib
import json
import os
import re
from pathlib import Path
import shlex
import shutil
import subprocess
import sys
import tarfile
import tempfile
from zipfile import ZipFile

from bench_host import digest
import kotlin
import metrics
import pkgst
import stack

HERE = Path(__file__).resolve().parent
DOWNLOADER = HERE.parents[1] / "bazel/maven-downloader.cfg"
PROJECTS = json.loads((HERE / "projects.json").read_text())
LANES = ("stock", "banda", "elide")


def archive_for(name, spec, cache):
    cache.mkdir(parents=True, exist_ok=True)
    path = cache / f"{spec['repo'].split('/')[1]}-{spec['rev']}.tar.gz"
    if not path.exists():
        url = f"https://codeload.github.com/{spec['repo']}/tar.gz/{spec['rev']}"
        with tempfile.NamedTemporaryFile(dir=cache) as tmp:
            subprocess.run(
                [
                    "curl",
                    "--fail",
                    "--silent",
                    "--show-error",
                    "--location",
                    "--retry",
                    "3",
                    url,
                    "-o",
                    tmp.name,
                ],
                check=True,
            )
            if digest(Path(tmp.name)) != spec["sha256"]:
                raise ValueError(f"{name}: upstream checksum mismatch")
            shutil.copyfile(tmp.name, path)
    if digest(path) != spec["sha256"]:
        raise ValueError(f"{name}: invalid archive checksum")
    return path


def prepare(work, archive, spec, elide, *, tuned=False):
    sources = work / "src"
    with tarfile.open(archive) as source:
        source.extractall(sources, filter="data")
    workspace = sources / f"{spec['repo'].split('/')[1]}-{spec['rev']}"
    edit = workspace / spec["edit"]
    if (
        not edit.is_file()
        or edit.is_symlink()
        or not edit.resolve().is_relative_to(workspace.resolve())
    ):
        raise ValueError("Missing or unsafe incremental input")
    if elide:
        stack.prepare(
            workspace,
            spec["java"],
            tuned=tuned,
            kotlin=spec.get("mnemonic") == "KotlinCompile",
        )
    return workspace


PROTO_LABELS = {
    "@@rules_elide+//elide/kotlin/builder/proto:" + name
    for name in ("deps_proto", "worker_protocol_proto")
}


def worker_runtime(action, consumers):
    """Only compiler bootstrap actions may consume the imported protobuf runtime."""
    kind = action.get("type")
    if kind not in ("Javac", "Turbine", "ElideKotlinc", "KotlinCompile"):
        return
    for arg in action.get("commandLine", []):
        if "banda_worker_protobuf_" not in arg:
            continue
        label = action.get("label", "")
        if kind == "ElideKotlinc" and label in {
            "@@rules_elide+//elide/private/worker:lib",
            "@@rules_elide+//elide/java/builder:lib",
            "@@rules_elide+//elide/kotlin/builder:lib",
        }:
            continue
        if label not in PROTO_LABELS or kind not in ("Javac", "Turbine"):
            raise ValueError(f"Compiler protobuf runtime leaked into {label}")
        if kind == "Javac":
            version = re.search(r"protobuf-java-([0-9.]+)(?:-ijar)?\.jar", arg)
            if not version or version[1] not in stack.WORKER_PROTOBUF:
                raise ValueError("Unknown compiler protobuf runtime")
            consumers[label] = version[1]


def events(path, artifact):
    result = None
    outputs = set()
    success = False
    progress = []
    consumers = {}
    with path.open() as stream:
        for line in stream:
            event = json.loads(line)
            if "action" in event:
                worker_runtime(event["action"], consumers)
            if "progress" in event:
                progress.append(event["progress"].get("stderr", ""))
            for entry in event.get("namedSetOfFiles", {}).get("files", []):
                if entry.get("name") == artifact and entry.get("digest"):
                    outputs.add(entry["digest"])
            if "finished" in event:
                success = event["finished"].get("exitCode", {}).get("code", 0) == 0
            if "buildMetrics" in event:
                result = event["buildMetrics"].get("actionSummary", {})
                timing = event["buildMetrics"].get("timingMetrics", {})
    if result is None or not success or len(outputs) != 1:
        raise ValueError(
            f"Incomplete build events or missing {artifact} in {path.name}"
        )
    counts = {
        row["mnemonic"]: int(row.get("actionsExecuted", 0))
        for row in result.get("actionData", [])
    }
    log = "".join(progress)
    return dict(
        elide_javac_ms=[
            {"compile": int(compile_ms), "outputs_deps": int(prepare_ms)}
            for compile_ms, prepare_ms in re.findall(
                r"\[elide-javabuilder\] timing: compile (\d+) ms, outputs and deps (\d+) ms",
                log,
            )
        ],
        worker_runtime=consumers,
        routes=stack.routes(log),
        target_routes=stack.target_routes(log, artifact),
        actions=int(result.get("actionsExecuted", 0)),
        non_status_actions=sum(
            n for k, n in counts.items() if k != "BazelWorkspaceStatusAction"
        ),
        analysis_ms=int(timing.get("analysisPhaseTimeInMs", 0)),
        execution_ms=int(timing.get("executionPhaseTimeInMs", 0)),
        critical_path=timing.get("criticalPathTime"),
        javac=counts.get("Javac", 0),
        kotlin=counts.get("KotlinCompile", 0),
        digest=outputs.pop(),
    )


def dispatch(rows, lane, kotlin_routes=None):
    """Require compiler evidence for each measured compile, never on a no-op."""
    if lane == "elide-defaults":
        lane = "elide"
    for phase, row in rows.items():
        if lane != "elide" and any(row["routes"].values()):
            raise ValueError(f"{phase}: control used the Elide compiler")
        if kotlin_routes is not None and phase != "hot":
            # kotlin.verify checked one successful KotlinCompile in each phase.
            key = "elide" if lane == "elide" else "stock"
            row["routes"][key] += 1
            row["target_routes"][key] += 1
        if phase == "hot" and any(row["routes"].values()):
            raise ValueError("Unexpected compiler route on unchanged build")
        if (
            phase != "hot"
            and lane == "elide"
            and sum(row["target_routes"].values()) != 1
        ):
            raise ValueError(
                f"{phase}: missing or ambiguous dispatch for requested target"
            )

    def total(field):
        return {
            key: sum(row[field][key] for row in rows.values())
            for key in ("elide", "stock")
        }

    target = total("target_routes")
    if kotlin_routes is not None and kotlin_routes != target:
        raise ValueError("Inconsistent Kotlin compiler evidence")
    return total("routes"), target


def validate(workspace, spec, rows):
    action = "kotlin" if spec.get("mnemonic") == "KotlinCompile" else "javac"
    if (
        not rows["cold"][action]
        or not rows["warm"][action]
        or rows["hot"]["javac"]
        or rows["hot"]["kotlin"]
        or rows["hot"]["non_status_actions"]
    ):
        raise ValueError(f"Expected {action} on cold and warm only")
    jar = workspace / "bazel-bin" / spec["jar"]
    if (
        rows["warm"]["digest"] != rows["hot"]["digest"]
        or digest(jar) != rows["hot"]["digest"]
    ):
        raise ValueError("Unchanged rebuild did not preserve the requested output")
    with ZipFile(jar) as archive:
        classes = sorted(n for n in archive.namelist() if n.endswith(".class"))
        expected = Path(spec["edit"]).stem + ".class"
        if (
            not any(n.split("/")[-1] == expected for n in classes)
            or archive.testzip() is not None
        ):
            raise ValueError(f"Invalid output or missing {expected}")
        payload = hashlib.sha256()
        for name in classes:
            payload.update(
                name.encode() + b"\0" + hashlib.sha256(archive.read(name)).digest()
            )
    return dict(
        classes=len(classes),
        class_names=hashlib.sha256("\n".join(classes).encode()).hexdigest(),
        class_bytes=payload.hexdigest(),
    )


def profile(folder, workspace, base, prefix, options, spec, label, env):
    bash = shutil.which("bash")
    if not bash or (
        sys.platform == "darwin" and Path(bash).resolve() == Path("/bin/bash")
    ):
        raise ValueError("Put Homebrew Bash before /bin/bash on macOS")
    benchmarks = []
    for phase in metrics.PHASES:
        command = [
            bash,
            str(HERE / "invoke"),
            phase,
            spec["edit"],
            *prefix,
            "build",
            *options,
            "--nofetch",
            "--repository_disable_download",
            "--experimental_record_metrics_for_all_mnemonics",
            f"--build_event_json_file={folder}/{phase}.bep",
            spec["target"],
        ]
        benchmarks.append({"name": f"{label} / {phase}", "exec": shlex.join(command)})
    config = folder / "codspeed.yml"
    config.write_text(
        json.dumps(
            {
                "options": {
                    "working-directory": str(workspace),
                    "warmup-time": "0s",
                    "min-rounds": 1,
                    "max-rounds": 1,
                },
                "benchmarks": benchmarks,
            }
        )
    )
    output = folder / "profile"
    pidfile = base / "server/server.pid.txt"
    if pidfile.exists():
        raise ValueError("Cold build started with a live server")

    def run():
        with (folder / "run.log").open("wb") as log:
            subprocess.run(
                [
                    "codspeed",
                    "run",
                    "--config",
                    config,
                    "--mode",
                    "walltime",
                    "--enable-profiler",
                    "--skip-setup",
                    "--skip-upload",
                    "--profile-folder",
                    output,
                ],
                stdout=log,
                stderr=subprocess.STDOUT,
                check=True,
                env=env,
            )

    samples = metrics.observe(pidfile, run)
    if not (output / "samply-profile.json.gz").stat().st_size:
        raise ValueError("Empty CodSpeed profile")
    pid = int(pidfile.read_text())
    rows = metrics.summarize(output, samples, pid, [b["name"] for b in benchmarks])

    def info(*keys):
        return subprocess.check_output(
            [*prefix, "info", *keys],
            cwd=workspace,
            env=env,
            text=True,
            timeout=120,
        )

    retention = metrics.retention(pidfile, pid, info)
    for phase, row in rows.items():
        row.update(events(folder / f"{phase}.bep", spec.get("archive") or spec["jar"]))
    return rows, retention


def trial(args, name, lane, index, *, installed=None):
    spec = PROJECTS[name]
    compiled = "archive" in spec
    if compiled and lane not in ("banda", "stock", "cosmo"):
        raise ValueError("Native projects require the host C/C++ compiler")
    folder = args.output / "local" / f"{name}-{index}-{lane}"
    folder.mkdir(parents=True)
    archive = archive_for(name, spec, args.cache)
    env = dict(
        os.environ,
        JAVA_HOME=str(args.jdk),
        PATH=str(args.jdk / "bin") + os.pathsep + os.environ["PATH"],
    )
    with tempfile.TemporaryDirectory(
        prefix="banda-upstream-", ignore_cleanup_errors=True
    ) as temporary:
        work = Path(temporary).resolve()
        base = work / "out"
        tuned = lane == "elide"
        use_elide = lane in ("elide", "elide-defaults")
        workspace = prepare(work, archive, spec, use_elide, tuned=tuned)
        binary = args.stock if lane == "stock" else args.banda
        prefix = (
            ["/bin/sh", str(args.compare_cosmo)] if lane == "cosmo" else [str(binary)]
        )
        prefix.extend(["--ignore_all_rc_files", f"--output_base={base}"])
        if lane != "stock" and args.first_tier_threshold is not None:
            prefix.append(
                "--host_jvm_args=-Dpolyglot.engine.FirstTierCompilationThreshold="
                f"{args.first_tier_threshold}"
            )
        options = [
            f"--jobs={args.jobs}",
            f"--local_resources=cpu={args.jobs}",
            "--lockfile_mode=off",
            "--disk_cache=",
            f"--downloader_config={DOWNLOADER}",
            "--repo_env=ANDROID_SDK_ROOT=",
            "--repo_env=DO_NOT_TRACK=1",
            f"--repo_env=JAVA_HOME={args.jdk}",
            "--noshow_progress",
            "--color=no",
            "--build_event_publish_all_actions",
            *(
                ["--repo_env=ANDROID_HOME="]
                if compiled
                else stack.flags(spec["java"], elide=use_elide, tuned=tuned)
            ),
            *spec["flags"],
        ]
        if name == "dagger":
            options.extend(kotlin.prepare(workspace, elide=use_elide, tuned=tuned))
        if (compiled or name == "truffledata") and sys.platform == "darwin":
            options.append(
                "--extra_toolchains=@@apple_support++apple_cc_configure_extension+local_config_apple_cc_toolchains//:all"
            )
        if use_elide and installed:
            options.append(
                f"--override_repository=elide_{stack.host_key()}={installed}"
            )
        if args.repository_cache:
            options.append(f"--repository_cache={args.repository_cache}")
        # Batch fetch populates external repositories, never a persistent server.
        with (
            (folder / "fetch.log").open("wb") as log,
            pkgst.fetch_flags(work, args.jdk, name) as prefetch,
        ):
            subprocess.run(
                [*prefix, "--batch", "fetch", *options, *prefetch, spec["target"]],
                cwd=workspace,
                env=env,
                stdout=log,
                stderr=subprocess.STDOUT,
                check=True,
            )
        artifact = spec.get("archive") or spec["jar"]
        if (workspace / "bazel-bin" / artifact).exists():
            raise ValueError("Requested output present before cold build")
        try:
            rows, retention = profile(
                folder, workspace, base, prefix, options, spec, f"{name} / {lane}", env
            )
            for phase, row in rows.items():
                expected = PROTO_LABELS if tuned and phase == "cold" else set()
                if set(row["worker_runtime"]) != expected:
                    raise ValueError(f"{phase}: unexpected compiler protobuf consumers")
            if compiled:
                import native

                output = native.verify(folder, workspace, spec, rows)
            else:
                output = validate(workspace, spec, rows)
            kotlin_routes = None
            if name == "dagger":
                output["api"] = kotlin.api_digest(
                    workspace / "bazel-bin" / spec["jar"], args.jdk
                )
                kotlin_routes = kotlin.verify(folder, spec["target"], elide=use_elide)
            routes, target_routes = dispatch(rows, lane, kotlin_routes)
            return dict(
                project=name,
                lane=lane,
                round=index,
                phases=rows,
                retention=retention,
                output=output,
                routes=routes,
                target_routes=target_routes,
            )
        finally:
            subprocess.run(
                [*prefix, "shutdown"],
                env=env,
                cwd=workspace,
                stdout=subprocess.DEVNULL,
                stderr=subprocess.DEVNULL,
                timeout=90,
                check=True,
            )


def schedule(config):
    """Rotate the first lane across projects and rounds, with one fresh base each."""
    for index in range(1, config["rounds"] + 1):
        for pos, (name, lanes) in enumerate(config["lanes"].items()):
            offset = (index - 1 + pos) % len(lanes)
            for lane in lanes[offset:] + lanes[:offset]:
                yield name, lane, index
