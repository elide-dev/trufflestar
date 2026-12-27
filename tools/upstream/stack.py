"""Opt-in JavaBuilder overlay for disposable upstream project snapshots."""

import base64
from pathlib import Path
import platform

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
PACKAGE = "banda_upstream_java"
# Bazel 9.4 and rules_java 9/10. The external projects do not import local_jdk.
LOCAL_JDK = "@@rules_java++toolchains+local_jdk//:"


def metadata() -> dict:
    return {
        "rules_elide": RULES,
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


def prepare(workspace: Path, java_version: int) -> None:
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
    build = f"""load("@rules_elide//elide/java:toolchain.bzl", "elide_java_toolchain")

elide_java_toolchain(
    name = "elide",
    elide = "@elide_{key}//:elide",
    java_runtime = "{LOCAL_JDK}jdk",
    source_version = "{java_version}",
    target_version = "{java_version}",
    log_routes = True,
    pass_system = True,
    stock_error_prone = True,
)
"""
    (package / "BUILD.bazel").write_text(build)
    module.write_text(source)


def flags(java_version: int, *, elide: bool) -> list[str]:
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
    return result


def routes(log: str) -> dict[str, int]:
    """Count completed shim routes in a successful, uncached build's output."""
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
