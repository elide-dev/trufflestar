"""Regenerate Bazel 10's client-only startup options for native launcher help."""

import os
import subprocess


def generate(work, fork, jdk, classpath, classes):
    # Bazel 10 stores option values in a generated implementation. Reusing the
    # stock implementation would omit the strict native launcher option's field.
    sources = fork / "src/main/java/com/google/devtools"
    processor = work / "options-processor"
    javac = [
        jdk / ("bin/javac.exe" if os.name == "nt" else "bin/javac"),
        "--release",
        "25",
    ]
    subprocess.run(
        [
            *javac,
            "-proc:none",
            "-cp",
            classpath,
            "-d",
            processor,
            *sorted((sources / "common/options/processor").glob("*.java")),
        ],
        check=True,
    )
    subprocess.run(
        [
            *javac,
            "-processorpath",
            str(processor) + os.pathsep + classpath,
            "-processor",
            "com.google.devtools.common.options.processor.OptionsClassProcessor",
            "-cp",
            classpath,
            "-s",
            work / "options-generated",
            "-d",
            classes,
            sources / "build/lib/runtime/HostJvmStartupOptions.java",
        ],
        check=True,
    )
