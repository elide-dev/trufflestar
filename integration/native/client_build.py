"""Build the native Bazel client, optionally with Clang and ThinLTO."""

import os
from pathlib import Path
import platform
import shutil
import subprocess


def _llvm_flags(toolchain, mac, arm):
    """Select LLVM in this Bazel invocation without changing the host compiler."""
    search = str(Path(toolchain).expanduser().absolute() / "bin") if toolchain else None

    def tool(name):
        path = shutil.which(name, path=search)
        if not path:
            raise SystemExit(
                f"Missing {name} in {search or 'PATH'} for optimized client"
            )
        return path

    flags = [
        f"--repo_env=CC={tool('clang')}",
        f"--repo_env=CXX={tool('clang++')}",
        f"--repo_env=AR={tool('llvm-ar')}",
        f"--linkopt=-fuse-ld={tool('ld64.lld' if mac else 'ld.lld')}",
        "--linkopt=-Wl,--thinlto-jobs=6,--threads=6,--lto-O3",
    ]
    if mac:
        # Keep Xcode available for the other architecture of gRPC's universal
        # host plugin. Prefer rules_cc's CC-configured compiler for this host.
        cpu = "darwin_arm64" if arm else "darwin_x86_64"
        sdk = subprocess.check_output(["xcrun", "--show-sdk-path"], text=True).strip()
        flags += [
            "--extra_toolchains=@@rules_cc++cc_configure_extension+local_config_cc_toolchains"
            f"//:cc-toolchain-{cpu}",
            f"--repo_env=LIBTOOL={tool('llvm-libtool-darwin')}",
            "--macos_minimum_os=11.0",
            "--host_macos_minimum_os=11.0",
            # Match Bazel's macOS .bazelrc. Its pinned gRPC CFStream target
            # includes trace headers through a transitive dependency.
            "--features=-layering_check",
            # Include SDKSettings.json in the inferred system include roots.
            f"--repo_env=BAZEL_CXXOPTS=-std=c++17:-isystem{sdk}",
            f"--repo_env=BAZEL_COPTS=-isysroot{sdk}",
            f"--repo_env=BAZEL_LINKOPTS=-isysroot{sdk}",
        ]
    return flags


def _optimized_flags(toolchain):
    mac = platform.system() == "Darwin"
    arch = platform.machine().lower()
    arm = arch in ("arm64", "aarch64")
    flags = ["-c", "opt", "--copt=-O3", "--copt=-flto=thin", "--linkopt=-flto=thin"]
    if mac and not toolchain:
        # Xcode's Apple Clang and ld use a different ThinLTO thread option.
        flags += ["--linkopt=-Wl,-mllvm,-threads=6"]
    else:
        flags += _llvm_flags(toolchain, mac, arm)
    if mac and arm:
        flags += ["--copt=-mcpu=apple-m1"]
    elif arch in ("x86_64", "amd64"):
        flags += ["--copt=-march=haswell"]
    if mac:
        # The client exports no plugin API. Keeping C++ symbols private avoids
        # dyld resolving thousands of weak definitions on each invocation.
        flags += ["--linkopt=-Wl,-dead_strip,-no_exported_symbols"]
    else:
        flags += ["--linkopt=-Wl,--gc-sections"]
    return flags


def compile_client(work, fork, label, *, optimize=False, toolchain=None):
    """Compile the C++ client in a patched Bazel source checkout."""
    flags = []
    if optimize:
        flags = _optimized_flags(toolchain or os.environ.get("ELIDE_TOOLCHAIN"))
    subprocess.run(
        [
            "bazel",
            "--batch",
            f"--output_base={work}/client-out",
            "build",
            "--jobs=6",
            "--repo_env=ANDROID_HOME=",
            "--symlink_prefix=bazel-",
            "--stamp",
            f"--embed_label={label}",
            *flags,
            "//src/main/cpp:client",
        ],
        cwd=fork,
        check=True,
    )
    return fork / "bazel-bin/src/main/cpp/client"
