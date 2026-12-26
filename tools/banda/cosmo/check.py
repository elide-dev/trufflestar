#!/usr/bin/env python3
"""Exercise the real native host payload and fail-closed installation."""

import argparse
import hashlib
import os
from pathlib import Path
import platform
import shutil
import subprocess
import tempfile
from zipfile import ZipFile


def check(binary, tag, loader, work):
    system = platform.system().lower()
    cpu = {"aarch64": "arm64", "amd64": "x86_64"}.get(
        platform.machine().lower(), platform.machine().lower()
    )
    target = f"{system}-{cpu}"
    prefix = [loader] if loader else ([] if system == "windows" else ["/bin/sh"])
    with ZipFile(binary) as archive:
        member = archive.getinfo("banda/" + target)
        offset = member.header_offset + len(member.FileHeader())
        with archive.open(member) as stream:
            digest = hashlib.file_digest(stream, "sha256").digest()

    workspace = work / "workspace"
    workspace.mkdir()
    (workspace / "MODULE.bazel").write_text('module(name = "cosmo_check")\n')
    (workspace / "BUILD.bazel").write_text('filegroup(name = "sample")\n')
    env = dict(os.environ, JAVA_HOME=str(work / "missing-jdk"), TMPDIR=str(work))

    def run(*command, expected=0):
        result = subprocess.run(
            command, cwd=workspace, env=env, capture_output=True, text=True, timeout=180
        )
        if result.returncode != expected:
            raise SystemExit(
                f"Expected exit {expected}, got {result.returncode}\n"
                + result.stderr
                + result.stdout
            )
        return result

    collector = "Serial GC" if system == "windows" else "Shenandoah"
    gc_flags = (
        ["--host_jvm_args=-XX:+VerboseGC", "--host_jvm_args=-Xmn16m"]
        if system == "windows"
        else ["--host_jvm_args=-XX:+PrintGC"]
    )
    query = run(
        *prefix,
        binary,
        "--batch",
        "--ignore_all_rc_files",
        f"--output_user_root={work}/cache",
        *gc_flags,
        "query",
        "--noshow_progress",
        "//:sample",
    )
    if "//:sample" not in query.stdout.splitlines() or f"Using {collector}" not in (
        query.stderr + query.stdout
    ):
        raise SystemExit(
            f"Expected a native query with {collector}\n" + query.stderr + query.stdout
        )

    installed = work / (
        "installed bazel.exe" if system == "windows" else "installed bazel"
    )
    run(*prefix, binary, "--banda-install", installed)
    with installed.open("rb") as stream:
        if hashlib.file_digest(stream, "sha256").digest() != digest:
            raise SystemExit("Installed bytes differ from embedded payload")
    if run(installed, "--version").stdout.strip() != f"bazel {tag.removeprefix('v')}":
        raise SystemExit("Wrong installed build label")
    existing = work / "existing"
    existing.write_text("preserve")
    run(*prefix, binary, "--banda-install", existing, expected=126)
    if existing.read_text() != "preserve":
        raise SystemExit("Overwrote existing destination")

    damaged = work / "corrupt.com"
    shutil.copy(binary, damaged)
    with damaged.open("r+b") as stream:
        stream.seek(offset)
        byte = stream.read(1)[0]
        stream.seek(offset)
        stream.write(bytes([byte ^ 1]))
    absent = work / "must-not-exist"
    result = run(*prefix, damaged, "--banda-install", absent, expected=126)
    if absent.exists() or "digest mismatch" not in result.stderr:
        raise SystemExit("Damaged payload did not fail verification\n" + result.stderr)
    print(
        f"Verified {target} query, {collector}, install, no overwrite and digest rejection"
    )


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("binary", type=Path)
    parser.add_argument("--tag", required=True)
    parser.add_argument(
        "--loader", type=Path, help="Explicit APE loader for emulated hosts"
    )
    args = parser.parse_args()
    loader = args.loader.resolve() if args.loader else None
    with tempfile.TemporaryDirectory(prefix="banda-check-") as tmp:
        check(args.binary.resolve(), args.tag, loader, Path(tmp))


if __name__ == "__main__":
    main()
