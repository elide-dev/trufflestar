"""Generate the daemon's wire constants with the pinned Bazel and TruffleData jars."""

from pathlib import Path
import subprocess
import sys


def generate_run_response_plan(work, jdk, classpath):
    output = work / "RunResponsePlan.java"
    java = jdk / "bin" / ("java.exe" if sys.platform == "win32" else "java")
    # JDK source mode keeps the generator itself off the image classpath.
    subprocess.run(
        [
            java,
            "--sun-misc-unsafe-memory-access=allow",
            "-cp",
            classpath,
            Path(__file__).resolve().with_name("GenerateRunResponsePlan.java"),
            output,
        ],
        check=True,
    )
    return output
