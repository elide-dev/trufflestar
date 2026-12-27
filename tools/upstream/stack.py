"""Opt-in JavaBuilder overlay for disposable upstream project snapshots."""

import base64
import json
import os
from pathlib import Path
import platform
import shutil
import subprocess

# v0.7.0 predates elide_java_toolchain. Pin the source archive and the
# compiler releases independently (the extension itself only knows rc.2).
RULES = "b597d600ccdcdf442e12ff70f67da2102cfd4cb9"
RULES_SHA256 = "194a7685cb2a3fc1d16ed677f0e9c5303063106efa71758488d90bfd40f95156"
ELIDE = "1.7.0-rc.3"
JVM_EXTERNAL = "7.3"
ARCHIVES = {
    "linux_amd64": "c99938b7e4dcca92a4294e3daa265625d16a97d222bcd388843412930875b103",
    # TruffleData's MODULE imports the Linux ARM64 repository too.
    "linux_arm64": "731d7a0d270a412f613e79d7fa95b97d85b7f1623a1e1a1d03f3e2f269b0aaae",
    "macos_arm64": "c73f678f8f9d8ad8fdfc16b19f7f5882253e1ed6318fecc890bb7b077ddaf76e",
}
WORKER_PROTOBUF = {
    "4.36.2": "0773e72eaf375e1285df330575bfec5bda5da674d544d0e142a17f89c8f754da",
    "4.37.1": "fd095d0dfc1823c6278def082433c7d644def7518d81f033f13592b1e3c143b3",
}
PACKAGE = "banda_upstream_java"
# Bazel 9.4 and rules_java 9/10. The external projects do not import local_jdk.
LOCAL_JDK = "@@rules_java++toolchains+local_jdk//:"


def metadata() -> dict:
    return {
        "rules_elide": RULES,
        "worker_protobuf_sha256": WORKER_PROTOBUF.copy(),
        "rules_elide_sha256": RULES_SHA256,
        "elide": ELIDE,
        "elide_tgz_sha256": ARCHIVES.copy(),
        "google_bazel_common_rules_jvm_external": JVM_EXTERNAL,
    }


def _integrity(digest: str) -> str:
    return "sha256-" + base64.b64encode(bytes.fromhex(digest)).decode("ascii")


def _module(source: str) -> str:
    override = f"""archive_override(
    module_name = "rules_elide",
    integrity = "{_integrity(RULES_SHA256)}",
    strip_prefix = "rules_elide-{RULES}",
    urls = ["https://github.com/elide-dev/rules_elide/archive/{RULES}.tar.gz"],
)"""
    integrity = {key: _integrity(value) for key, value in ARCHIVES.items()}
    install = f"""elide.use(
    version = "{ELIDE}",
    url_template = "https://github.com/elide-dev/elide/releases/download/v{{version}}/elide.{{os}}-{{cpu}}.tgz",
    integrity = {integrity},
)"""
    if "rules_elide" in source:
        # The pinned TruffleCEL and TruffleData snapshots already import the
        # extension. Preserve their use_repo lists and all unrelated overrides.
        start = 'archive_override(\n    module_name = "rules_elide",'
        existing = 'elide.install(version = "1.7.0-rc.2")'
        if (
            source.count(start) != 1
            or source.count(existing) != 1
            or "elide.use(" in source
        ):
            raise ValueError("unrecognized rules_elide registration in snapshot")
        first = source.index(start)
        last = source.index("\n)", first) + 2
        return (source[:first] + override + source[last:]).replace(existing, install)
    # Guice names 7.2 directly. Flogger gets 7.1 through google_bazel_common.
    # Both request compatibility_proxy, removed in rules_java 10. The other
    # projects have compatible dependency graphs and need no override.
    if 'bazel_dep(name = "google_bazel_common")' in source:
        source += f'\nsingle_version_override(module_name = "rules_jvm_external", version = "{JVM_EXTERNAL}")\n'
    return (
        source
        + f"""
bazel_dep(name = "rules_elide", version = "0.7.0")
{override}
elide = use_extension("@rules_elide//elide:extensions.bzl", "elide")
{install}
use_repo(elide, "elide_linux_amd64", "elide_macos_arm64", "elide_toolchains")
register_toolchains("@elide_toolchains//:all")
"""
    )


def host_key() -> str:
    host = (platform.system(), platform.machine().lower())
    key = {("Darwin", "arm64"): "macos_arm64", ("Linux", "x86_64"): "linux_amd64"}.get(
        host
    )
    if not key:
        raise ValueError(f"unsupported Elide host {host}")
    return key


def install_release(work: Path, args) -> Path:
    """Fetch the pinned distribution once. No build outputs or servers are reused."""
    key = host_key()
    repo = f"elide_{key}"
    (work / "MODULE.bazel").write_text(
        _module('module(name = "banda_elide_install")\n')
    )
    base = work / "out"
    cache = (
        [f"--repository_cache={args.repository_cache}"] if args.repository_cache else []
    )
    env = dict(
        os.environ,
        JAVA_HOME=str(args.jdk),
        PATH=str(args.jdk / "bin") + os.pathsep + os.environ["PATH"],
    )
    with (args.output / "install.log").open("wb") as log:
        subprocess.run(
            [
                args.banda,
                "--ignore_all_rc_files",
                "--batch",
                f"--output_base={base}",
                "fetch",
                "--lockfile_mode=off",
                "--repo_env=DO_NOT_TRACK=1",
                *cache,
                f"--repo=@{repo}",
            ],
            check=True,
            cwd=work,
            env=env,
            stdout=log,
            stderr=subprocess.STDOUT,
        )
        root = base / "external" / f"rules_elide++elide+{repo}"
        binary = root / "bin/elide"

        def check(*argv):
            return subprocess.check_output(
                [binary, *argv], cwd=work, env=env, stderr=log, text=True, timeout=90
            ).strip()

        version = check("--version")
        if version.split("+")[0] != ELIDE:
            raise ValueError(f"Unexpected Elide release {version}")
        # Probe the two runtime entry points the builders use. No project sources
        # are compiled and both processes exit before the first measured trial.
        if json.loads(check("javac", "--capabilities")).get("version") != 1:
            raise ValueError("Unexpected Elide compiler capabilities")
        check("java", "--", "-version")
    return root


def _workers(package: Path, key: str, kotlin: bool) -> tuple[str, str]:
    shutil.copyfile(Path(__file__).with_name("workers.bzl"), package / "workers.bzl")
    source = '\nbanda_file = use_repo_rule("@bazel_tools//tools/build_defs/repo:http.bzl", "http_file")\n'
    runtimes = {}
    for version, checksum in WORKER_PROTOBUF.items():
        name = "banda_worker_protobuf_" + version.replace(".", "")
        jar = f"protobuf-java-{version}.jar"
        source += f"""banda_file(
    name = "{name}",
    urls = [
        "https://maven.pkg.st/com/google/protobuf/protobuf-java/{version}/{jar}",
        "https://maven-central.storage-download.googleapis.com/maven2/com/google/protobuf/protobuf-java/{version}/{jar}",
        "https://repo.maven.apache.org/maven2/com/google/protobuf/protobuf-java/{version}/{jar}",
    ],
    sha256 = "{checksum}",
    downloaded_file_path = "{jar}",
)
"""
        runtimes[version] = f"@{name}//file"
    return (
        source,
        f"""load(":workers.bzl", "compiler_worker", "worker_protos")

worker_protos(name = "exec_java_proto", runtimes = {runtimes}, kotlin = {kotlin})

compiler_worker(
    name = "native_worker",
    elide = "@elide_{key}//:elide",
    visibility = ["//visibility:public"],
)
""",
    )


def prepare(workspace: Path, java_version: int, *, tuned=False, kotlin=False) -> None:
    """Patch only a freshly staged full-stack copy. Leave both controls untouched."""
    if java_version not in (8, 11, 17, 21, 25):
        raise ValueError(f"unsupported Java language version {java_version}")
    key = host_key()
    module = workspace / "MODULE.bazel"
    if module.is_symlink() or not module.is_file():
        raise ValueError("expected a regular MODULE.bazel in the staged snapshot")
    source = _module(module.read_text())
    package = workspace / PACKAGE
    package.mkdir()
    workers = ""
    binary = f"@elide_{key}//:elide"
    settings = ""
    if tuned:
        repos, workers = _workers(package, key, kotlin)
        source += repos
        binary = ":native_worker"
        settings = "    resident_worker = True,\n    resident_workers = 1,\n"
    build = f"""load("@rules_elide//elide/java:toolchain.bzl", "elide_java_toolchain")
{workers}
elide_java_toolchain(
    name = "elide",
    elide = "{binary}",
{settings}    java_runtime = "{LOCAL_JDK}jdk",
    source_version = "{java_version}",
    target_version = "{java_version}",
    log_routes = True,
    pass_system = True,
    stock_error_prone = True,
)
"""
    (package / "BUILD.bazel").write_text(build)
    module.write_text(source)


def flags(java_version: int, *, elide: bool, tuned=False) -> list[str]:
    """Select the local JDK for compilation as well as runtime, even on CEL/Data."""
    result = [
        # rules_android otherwise probes an unrelated workstation SDK.
        "--repo_env=ANDROID_HOME=",
        f"--java_language_version={java_version}",
        "--tool_java_language_version=25",
        "--java_runtime_version=local_jdk",
        "--tool_java_runtime_version=local_jdk",
        f"--extra_toolchains={LOCAL_JDK}all",
    ]
    # The last flag has highest priority. The shim itself bootstraps on stock.
    if elide:
        result.append(f"--extra_toolchains=//{PACKAGE}:elide_definition")
    if tuned:
        if not elide:
            raise ValueError("Worker tuning requires the Elide overlay")
        result.extend(
            [
                "--host_features=banda_prebuilt_proto",
                f"--extra_toolchains=//{PACKAGE}:exec_java_proto",
            ]
        )
    return result


def routes(log: str) -> dict[str, int]:
    """Count completed shim routes in a successful, uncached build's output."""
    if "[elide-javabuilder] resident worker failed" in log:
        raise ValueError("Elide resident compiler failed, retried one-shot")
    # ELIDE is announced before compilation. A reduced classpath failure or
    # strict-deps check can still switch to STOCK. Only Elide emits the footer.
    return {
        "elide": log.count("[elide-javabuilder] timing:"),
        "stock": log.count("[elide-javabuilder] STOCK:"),
    }


def target_routes(log: str, jar: str) -> dict[str, int]:
    """Count route reports for the requested Java output, excluding its dependencies."""
    # For targets with resources Bazel compiles -class.jar, then packages
    # that along with resources into the requested .jar.
    outputs = {jar, jar.removesuffix(".jar") + "-class.jar"}
    selected = False
    counts = {"elide": 0, "stock": 0}
    for line in log.splitlines():
        if "INFO: " in line:
            action = line.partition("INFO: ")[2]
            selected = action.startswith("From Building ") and (
                action.removeprefix("From Building ").partition(" ")[0] in outputs
            )
        elif selected and "[elide-javabuilder]" in line:
            result = routes(line)
            if result["elide"] or result["stock"]:
                counts["elide"] += result["elide"]
                counts["stock"] += result["stock"]
                selected = False
    return counts
