"""Build an evaluator-free Bazel host and test it against an isolated stock JVM."""

from itertools import zip_longest
import os
import re
import subprocess
from zipfile import ZipFile


# Replace the complete function nest. Leaving an old argument processor on the
# class path would reintroduce its invocation of Eval.execFunctionBody.
_REPLACED = re.compile(
    r"(?:META-INF/versions/[0-9]+/)?net/starlark/java/eval/"
    r"(Eval|StarlarkFunction)(?:\$[^/]*)?\.class"
)
_NETTY = (
    "io/netty/",
    "META-INF/native-image/io.netty/",
    "META-INF/maven/io.netty/",
    "META-INF/io.netty.versions.properties",
    "META-INF/native/libnetty_",
)
PROBE = "net.starlark.java.eval.ResolvedProgramTest"


def prepare_server(upstream, work, *, replace_netty=False):
    """Exclude the interpreter from javac, JVM execution and Native Image inputs."""
    result = work / "server.jar"
    with ZipFile(upstream) as src, ZipFile(result, "w") as dst:
        for entry in src.infolist():
            name = entry.filename
            if _REPLACED.fullmatch(name):
                continue
            if replace_netty and name.startswith(_NETTY):
                continue
            dst.writestr(name, src.read(entry))
    return result


def check_resolved_programs(java, tests, upstream, classpath):
    """Compare each execution budget, including errors, callbacks and source positions."""

    def observations(cp, mode):
        return subprocess.check_output(
            [*java, "-cp", str(tests) + os.pathsep + str(cp), PROBE, mode],
            text=True,
        ).splitlines()

    expected = observations(upstream, "stock")
    actual = observations(classpath, "trufflestar")
    if not expected or not any(line.startswith("budget ") for line in expected):
        raise RuntimeError("Missing stock evaluator observations")
    for i, (left, right) in enumerate(zip_longest(expected, actual), start=1):
        if left != right:
            raise RuntimeError(
                f"Resolved program observation {i} differs\nBazel: {left}\nTruffleStar: {right}"
            )
    print("TruffleStar matched the isolated Bazel oracle at every execution budget")


def check_evaluator_symbols(symbols):
    """Inspect POSIX nm output before release stripping on ELF and Mach-O."""
    found = False
    for line in symbols.splitlines():
        fields = line.split()
        if len(fields) < 3 or fields[1] not in ("t", "T"):
            continue
        name = fields[0].lstrip("_")
        if re.search(
            r"(?:^|[._/])Eval[._](?:execFunctionBody|execStatements|eval|assign)(?:[_(]|$)",
            name,
        ):
            raise RuntimeError(f"Stock Starlark evaluator in native image: {name}")
        if "TruffleEvaluator" in name:
            found = True
    if not found:
        raise RuntimeError("Missing TruffleEvaluator text symbols in native image")
    print(
        "Verified native TruffleStar symbols and absence of stock evaluator entry points"
    )
