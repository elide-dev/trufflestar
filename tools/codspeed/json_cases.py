"""Check the JSON benchmark binary before any sampling, including after a CI download."""

import subprocess
import sys


def json_cases(binary):
    binary = str(binary.resolve(strict=True))
    for mode, name in [
        ("parse", "TruffleData parse"),
        ("decode", "TruffleData to Starlark"),
        ("stock", "Bazel to Starlark"),
        ("encode", "Bazel encode"),
        ("candidate-encode", "Banda encode"),
    ]:
        check = subprocess.run(
            [binary, "-Dtrufflestar.rpc.trace=true", mode, "1"],
            stderr=subprocess.PIPE,
            text=True,
        )
        expected = int(mode == "decode")
        if (
            check.returncode
            or check.stderr.count("TruffleData decoded JSON") != expected
        ):
            sys.exit(f"Incorrect JSON result or backend for {name}\n{check.stderr}")
        yield "JSON x 64 / " + name, [binary, mode, "64"]
