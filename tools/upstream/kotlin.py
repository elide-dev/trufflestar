"""Match Dagger Kotlin settings across compilers and check actual BEP commands."""

import hashlib
import json
from pathlib import Path
import subprocess
from zipfile import ZipFile

import stack

PACKAGE = "banda_upstream_kotlin"

# Elide 1.7.0-rc.3 rejects Dagger's 2.1 language and API levels. Give all
# three lanes the lowest common version, retaining Dagger's JVM target.
VERSION = "2.2"
JVM_TARGET = "1.8"


def api_digest(jar: Path, jdk: Path) -> str:
    """Hash public JVM signatures for every class, including generated adapters."""
    with ZipFile(jar) as archive:
        names = sorted(n for n in archive.namelist() if n.endswith(".class"))
    javap = [jdk / "bin/javap", "-J-Duser.language=en", "-classpath", jar]
    classes = [n[:-6].replace("/", ".") for n in names]
    if not classes:
        raise ValueError("No Dagger classes to compare")
    signatures = subprocess.check_output(
        [*javap, "-public", "-s", *classes], timeout=30
    )
    return hashlib.sha256(signatures).hexdigest()


def prepare(workspace: Path, *, elide: bool, tuned=False) -> list[str]:
    """Append these flags after Dagger's toolchain flag on a fresh snapshot."""
    package = workspace / PACKAGE
    package.mkdir()
    # rules_kotlin 2.5 defaults to invokedynamic for SAM conversions. Preserve
    # Dagger's original class-based code generation across rules versions.
    options = """kt_kotlinc_options(
    name = "matched_opts",
    x_lambdas = "class",
    x_sam_conversions = "class",
)"""
    settings = f"""    api_version = "{VERSION}",
    jvm_target = "{JVM_TARGET}",
    kotlinc_options = ":matched_opts",
    language_version = "{VERSION}","""
    if elide:
        # The stock fallback normally runs without logging its selection. Make
        # that case fail so a successful action proves the Elide path ran.
        reject = package / "reject-fallback"
        reject.write_text(
            "#!/bin/sh\necho 'Unexpected KotlinBuilder fallback' >&2\nexit 1\n"
        )
        reject.chmod(0o755)
        binary = f"@elide_{stack.host_key()}//:elide"
        workers = ""
        if tuned:
            binary = f"//{stack.PACKAGE}:native_worker"
            workers = "    native_tools = True,\n    resident_worker = True,\n    resident_workers = 1,\n"
        build = f"""load("@io_bazel_rules_kotlin//kotlin:core.bzl", "kt_kotlinc_options")
load("@rules_elide//elide/kotlin:toolchain.bzl", "register_elide_kotlin_toolchain")

{options}

register_elide_kotlin_toolchain(
    name = "elide",
    elide = "{binary}",
{workers}    fallback_builder = ":reject-fallback",
{settings}
)

# Dagger imports rules_kotlin under this repository name. Register the same
# implementation through that name instead of the macro's @rules_kotlin label.
toolchain(
    name = "dagger",
    toolchain = ":elide_impl",
    toolchain_type = "@io_bazel_rules_kotlin//kotlin/internal:kt_toolchain_type",
)
"""
    else:
        build = f"""load("@io_bazel_rules_kotlin//kotlin:core.bzl", "define_kt_toolchain", "kt_kotlinc_options")

{options}

define_kt_toolchain(
    name = "dagger",
{settings}
)
"""
    (package / "BUILD.bazel").write_text(build)
    return [f"--extra_toolchains=//{PACKAGE}:dagger"]


def verify(folder: Path, target: str, *, elide: bool) -> dict[str, int]:
    """Require one successful compile of the requested target per changed input."""
    launcher = (
        f"/{PACKAGE}/elide_launcher.sh"
        if elide
        else "/external/rules_kotlin+/src/main/kotlin/build"
    )
    levels = {
        "--kotlin_api_version": VERSION,
        "--kotlin_language_version": VERSION,
        "--kotlin_jvm_target": JVM_TARGET,
    }
    for phase in ("cold", "warm", "hot"):
        with (folder / f"{phase}.bep").open() as stream:
            actions = [
                action
                for line in stream
                if (action := json.loads(line).get("action", {})).get("type")
                == "KotlinCompile"
                and action.get("label") == target
            ]
        if len(actions) != (0 if phase == "hot" else 1):
            raise ValueError(f"{phase}: unexpected KotlinCompile count for {target}")
        for action in actions:
            args = action.get("commandLine", [])
            if not action.get("success") or not args or not args[0].endswith(launcher):
                raise ValueError(
                    f"{phase}: missing successful Kotlin launcher {launcher}"
                )
            for flag, value in levels.items():
                if args.count(flag) != 1 or (flag, value) not in zip(args, args[1:]):
                    raise ValueError(f"{phase}: unexpected Kotlin setting {flag}")
            for flag in ("-Xlambdas=", "-Xsam-conversions="):
                if [arg for arg in args if arg.startswith(flag)] != [flag + "class"]:
                    raise ValueError(f"{phase}: expected exactly one {flag}class")
    return {"elide": 2 if elide else 0, "stock": 0 if elide else 2}
