"""The same standalone C++ workload and toolchain settings for PGO and timing."""

import os
from pathlib import Path
import subprocess
import sys

ROOT = Path(__file__).resolve().parents[1]
VERSION = (ROOT / ".bazelversion").read_text().strip()
INTERP = "--host_jvm_args=-Dpolyglot.engine.Compilation=false"
SELECT = "--host_jvm_args=-Dtrufflestar.package=//app"


def sample(workspace, *, version=VERSION):
    app = workspace / "app"
    app.mkdir(parents=True)
    (workspace / ".bazelversion").write_text(version + "\n")
    (workspace / "MODULE.bazel").write_text(
        'module(name = "hello")\nbazel_dep(name = "rules_cc", version = "0.2.17")\n'
    )
    (app / "BUILD.bazel").write_text(
        """load("@rules_cc//cc:cc_binary.bzl", "cc_binary")
load("@rules_cc//cc:cc_library.bzl", "cc_library")

cc_library(
    name = "greeting",
    srcs = ["greeting.cc"],
    hdrs = ["greeting.h"],
)

cc_binary(
    name = "hello",
    srcs = ["main.cc"],
    deps = [":greeting"],
)
"""
    )
    (app / "greeting.h").write_text("const char* greeting();\n")
    (app / "greeting.cc").write_text(
        '#include "app/greeting.h"\n\nconst char* greeting() { return "Hello, Bazel!"; }\n'
    )
    (app / "main.cc").write_text(
        '#include <cstdio>\n#include "app/greeting.h"\n\n'
        "int main() { return std::puts(greeting()) < 0; }\n"
    )


def build_options(*, version=VERSION):
    env = dict(os.environ, USE_BAZEL_VERSION=version)
    flags = [
        "build",
        "//app:hello",
        "--jobs=4",
        "--noshow_progress",
        "--repo_env=ANDROID_HOME=",
        "--disk_cache=",
    ]
    if sys.platform == "darwin":
        # Use the system linker and let rules_cc recognize Xcode's SDKSettings.json.
        env["PATH"] = "/usr/bin:/bin:/usr/sbin:/sbin"
        sdk = subprocess.check_output(
            ["/usr/bin/xcrun", "--show-sdk-path"], text=True
        ).strip()
        flags.append(f"--repo_env=BAZEL_CXXOPTS=-std=c++17:-isystem:{sdk}")

    return env, flags
