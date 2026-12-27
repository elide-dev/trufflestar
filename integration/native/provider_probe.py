"""Compile the local gzip, TLS and digest comparisons with the same CPU and link settings."""

import os
from pathlib import Path
import runpy
import subprocess

import cpu
import elide_llvm
import rpc


def build_probe(
    work,
    binary,
    toolchain,
    jdk,
    source,
    *,
    modules=(),
    threads=2,
    heap=3,
    optimization="-O2",
    link=(),
    options=(),
):
    target = rpc.classifier(False)
    if target != "osx-aarch64":
        raise SystemExit("This probe build targets Apple Silicon")
    elide_llvm.validate(toolchain)
    if jdk is None:
        dependencies = runpy.run_path(str(Path(__file__).with_name("build-bazel")))[
            "dependencies"
        ]
        _, jdk, _ = dependencies(work, ee=True)
    classes = work / "classes"
    classpath = [classes]
    flags = []
    if modules:
        jars, flags = rpc.dependencies(work, target, thinlto=True)
        bindings = {jar.name.rsplit("-", 1)[0]: jar for jar in jars}
        missing = set(modules) - bindings.keys()
        if missing:
            raise SystemExit(f"Missing pinned probe dependencies: {sorted(missing)}")
        classpath.extend(jar for name, jar in bindings.items() if name in modules)
    cp = os.pathsep.join(map(str, classpath))
    subprocess.run(
        [jdk / "bin/javac", "-proc:none", "-d", classes, "-cp", cp, source],
        cwd=work,
        check=True,
    )
    llvm = [
        f"-H:NativeLinkerOption=-Wl,--thinlto-jobs={threads},--threads={threads},--lto-O3"
        if flag.startswith("-H:NativeLinkerOption=-Wl,--thinlto-jobs=")
        else flag
        for flag in elide_llvm.image_flags(toolchain)
    ]
    subprocess.run(
        [
            jdk / "bin/native-image",
            f"-J-Xmx{heap}g",
            f"--parallelism={threads}",
            "--gc=shenandoah",
            optimization,
            "-H:+UnlockExperimentalVMOptions",
            *cpu.image_flags(),
            *flags,
            *llvm,
            *link,
            "-H:-UnlockExperimentalVMOptions",
            *options,
            "-cp",
            cp,
            "-o",
            binary,
            source.stem,
        ],
        cwd=work,
        check=True,
    )
