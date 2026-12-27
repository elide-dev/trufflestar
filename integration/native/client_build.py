"""Build the native Bazel client, optionally with Clang and ThinLTO."""

import os
from pathlib import Path
import platform
import shutil
import subprocess
import sys

import cpu
from version import VERSION

# Package names differ from the source targets for Bazel's embedded tools.
_MUSL_HELPERS = {
    "daemonize": "//src/main/tools:daemonize",
    "linux-sandbox": "//src/main/tools:linux-sandbox",
    "process-wrapper": "//src/main/tools:process-wrapper",
    "embedded_tools/tools/cpp/modules_tools/aggregate-ddi": "//tools/cpp/modules_tools:aggregate-ddi",
    "embedded_tools/tools/cpp/modules_tools/generate-modmap": "//tools/cpp/modules_tools:generate-modmap",
    "embedded_tools/tools/zip/zipper/zipper": "//third_party/ijar:zipper",
}


def musl_helpers(fork):
    """Map each embedded executable to its static replacement in bazel-bin."""
    return {
        name: fork / "bazel-bin" / label.removeprefix("//").replace(":", "/")
        for name, label in _MUSL_HELPERS.items()
    }


def _llvm_flags(toolchain, mac, arm, static_musl=False):
    """Select LLVM in this Bazel invocation without changing the host compiler."""
    search = str(Path(toolchain).expanduser().absolute() / "bin") if toolchain else None

    def tool(name):
        path = shutil.which(name, path=search)
        if not path:
            raise SystemExit(
                f"Missing {name} in {search or 'PATH'} for optimized client"
            )
        return path

    # rules_cc resolves Clang symlinks before running the compiler. Use Elide's
    # executable shim to preserve the musl triple when it invokes Clang.
    cc, cxx = (
        ("x86_64-linux-musl-gcc", "x86_64-linux-musl-g++")
        if static_musl
        else ("clang", "clang++")
    )
    flags = [
        f"--repo_env=CC={tool(cc)}",
        f"--repo_env=CXX={tool(cxx)}",
        f"--repo_env=AR={tool('llvm-ar')}",
        f"--linkopt=-fuse-ld={tool('ld64.lld' if mac else 'ld.lld')}",
        "--linkopt=-Wl,--thinlto-jobs=6,--threads=6,--lto-O3",
    ]
    if toolchain and not mac:
        flags += [
            "--repo_env=BAZEL_LINKLIBS=-lc++:-lc++abi:-lunwind:-lm",
            "--linkopt=-Wl,--fat-lto-objects",
        ]
    if static_musl:
        # Both the client and build-time generators like protoc use this
        # toolchain. The musl sysroot has no dynamic loader or libstdc++.
        flags += [
            "--dynamic_mode=off",
            "--repo_env=BAZEL_LINKOPTS=-static",
            # Keep the static runtime's debug sections out of each executable.
            "--linkopt=-Wl,--strip-all",
        ]
    if mac:
        # Keep Xcode available for the other architecture of gRPC's universal
        # host plugin. Prefer rules_cc's CC-configured compiler for this host.
        cpu = "darwin_arm64" if arm else "darwin_x86_64"
        sdk = subprocess.check_output(["xcrun", "--show-sdk-path"], text=True).strip()
        repo = (
            "bazel_tools~cc_configure_extension~local_config_cc_toolchains"
            if VERSION == "7.7.3"
            else "rules_cc++cc_configure_extension+local_config_cc_toolchains"
        )
        flags += [
            f"--extra_toolchains=@@{repo}//:cc-toolchain-{cpu}",
            f"--repo_env=LIBTOOL={tool('llvm-libtool-darwin')}",
            "--macos_minimum_os=11.0",
            "--host_macos_minimum_os=11.0",
            # Match Bazel's macOS .bazelrc. Its pinned gRPC CFStream target
            # includes trace headers through a transitive dependency.
            "--features=-layering_check",
            # Host generators build Abseil too. Their exec configuration
            # does not inherit target features with recent rules_cc.
            "--host_features=-layering_check",
            # Include SDKSettings.json in the inferred system include roots.
            f"--repo_env=BAZEL_CXXOPTS=-std=c++17:-isystem{sdk}",
            f"--repo_env=BAZEL_COPTS=-isysroot{sdk}",
            f"--repo_env=BAZEL_LINKOPTS=-isysroot{sdk}",
        ]
        if VERSION == "10.0.0rc5":
            flags.append("--repo_env=BAZEL_USE_LEGACY_MACOS_TOOLCHAIN=1")
        if VERSION in ("7.7.3", "8.9.0"):
            # Older toolchain configurations lose BAZEL_COPTS in some compile actions.
            flags.extend(
                f"--{kind}=-isysroot{sdk}"
                for kind in ("copt", "host_copt", "linkopt", "host_linkopt")
            )
    return flags


def _optimized_flags(toolchain, static_musl=False):
    mac = platform.system() == "Darwin"
    arch = platform.machine().lower()
    arm = arch in ("arm64", "aarch64")
    if static_musl:
        if platform.system() != "Linux" or arch not in ("x86_64", "amd64"):
            raise SystemExit("The musl client requires Linux x86-64")
        if not toolchain:
            raise SystemExit("Set ELIDE_TOOLCHAIN or pass --toolchain for musl")
    flags = [
        "-c",
        "opt",
        "--copt=-O3",
        "--copt=-DNDEBUG",
        "--copt=-flto=thin",
        "--linkopt=-flto=thin",
    ]
    if mac and not toolchain:
        # Xcode's Apple Clang and ld use a different ThinLTO thread option.
        flags += ["--linkopt=-Wl,-mllvm,-threads=6"]
    else:
        flags += _llvm_flags(toolchain, mac, arm, static_musl)
    flags.extend(cpu.client_flags(thinlto=True))
    if mac:
        # The client exports no plugin API. Keeping C++ symbols private avoids
        # dyld resolving thousands of weak definitions on each invocation.
        flags += ["--linkopt=-Wl,-dead_strip,-dead_strip_dylibs,-no_exported_symbols"]
    else:
        flags += ["--linkopt=-Wl,--gc-sections,--as-needed"]
    return flags


def compile_client(
    work,
    fork,
    label,
    *,
    bazel="bazel",
    optimize=False,
    toolchain=None,
    static_musl=False,
    keep_symbols=False,
    profiling=False,
    no_pie=False,
):
    """Compile the C++ client in a patched Bazel source checkout."""
    windows = sys.platform == "win32"
    if optimize or static_musl:
        flags = _optimized_flags(
            toolchain or os.environ.get("ELIDE_TOOLCHAIN"), static_musl
        )
    else:
        flags = ["-c", "opt"] if windows else []
        flags.extend(cpu.client_flags(thinlto=False))
    if keep_symbols or profiling:
        flags = [f for f in flags if f != "--linkopt=-Wl,--strip-all"]
        flags.append("--strip=never")
    if no_pie:
        # Do not change the PIC settings of shared dependencies or JNI archives.
        flags += ["--per_file_copt=src/main/cpp/.*\\.cc$@-fno-pie", "--linkopt=-no-pie"]
    if profiling:
        flags += [
            "--copt=-fno-omit-frame-pointer",
            "--copt=-mno-omit-leaf-frame-pointer",
        ]
    targets = ["//src/main/cpp:client"]
    if static_musl:
        targets.extend(_MUSL_HELPERS.values())
    subprocess.run(
        [
            bazel,
            "--batch",
            f"--output_base={work}/client-out",
            "build",
            "--jobs=3" if windows else "--jobs=6",
            "--repo_env=ANDROID_HOME=",
            "--symlink_prefix=bazel-",
            "--stamp",
            f"--embed_label={label}",
            *flags,
            *targets,
        ],
        cwd=fork,
        check=True,
    )
    return fork / "bazel-bin/src/main/cpp" / ("client.exe" if windows else "client")
