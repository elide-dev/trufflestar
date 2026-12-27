"""Plan Banda qualification and fetch pinned Bazel inputs. Planning is offline."""

import argparse
import json
from pathlib import Path
import platform
import subprocess
import tempfile

from version import BOOTSTRAP, PINS, verify_file

LINUX = ("linux-x86_64", "linux-arm64", "linux-x86_64-musl")


def plan(expanded=False, line="all", target="all"):
    versions = list(PINS) if expanded else [BOOTSTRAP]
    if line != "all":
        versions = [v for v in versions if v.split(".")[0] == line]
        if len(versions) != 1:
            raise ValueError(f"No unique enabled pin for Bazel {line}")
    platforms = LINUX if target == "all" else (target,)
    return {
        "versions": versions,
        "native": {
            "include": [
                {"version": version, "target": host}
                for version in versions
                for host in platforms
            ]
        },
    }


def host_name():
    arch = platform.machine().lower()
    arch = {"amd64": "x86_64", "aarch64": "arm64"}.get(arch, arch)
    return f"{platform.system().lower()}-{arch}"


def binary_url(version, host):
    stable, _, rc = version.partition("rc")
    channel = "rc" + rc if rc else "release"
    suffix = ".exe" if host.startswith("windows-") else ""
    return (
        f"https://releases.bazel.build/{stable}/{channel}/"
        f"bazel-{version}-{host}{suffix}"
    )


def download(url, digest, output):
    output.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(dir=output.parent) as tmp:
        path = Path(tmp) / "download"
        subprocess.run(["curl", "-fsSL", "--retry", "3", "-o", path, url], check=True)
        verify_file(path, digest, url)
        path.replace(output)


def fetch(directory, version, *, binary_only=False):
    host = host_name()
    name = "bazel.exe" if host.startswith("windows-") else "bazel"

    def binary(pin, folder):
        checksums = PINS[pin]["sha256"]
        if host not in checksums:
            raise SystemExit(f"No verified Bazel {pin} binary for {host}")
        executable = directory / folder / name
        download(binary_url(pin, host), checksums[host], executable)
        executable.chmod(0o755)
        reported = subprocess.check_output([executable, "--version"], text=True).strip()
        if reported != f"bazel {pin}":
            raise SystemExit(f"Expected bazel {pin}, got {reported}")
        print(f"Verified {reported} for {host}")

    binary(version, "bin")
    if version != BOOTSTRAP:
        binary(BOOTSTRAP, "bootstrap")
    if not binary_only:
        pin = PINS[version]
        download(
            f"https://codeload.github.com/bazelbuild/bazel/tar.gz/{pin['commit']}",
            pin["source_sha256"],
            directory / "bazel.tar.gz",
        )


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    commands = parser.add_subparsers(dest="command", required=True)
    select = commands.add_parser("plan")
    select.add_argument("--expanded", action="store_true")
    select.add_argument("--line", default="all")
    select.add_argument("--target", choices=("all", *LINUX), default="all")
    prepare = commands.add_parser("fetch")
    prepare.add_argument("directory", type=Path)
    prepare.add_argument("--version", choices=PINS, default=BOOTSTRAP)
    prepare.add_argument("--binary-only", action="store_true")
    args = parser.parse_args()
    if args.command == "plan":
        try:
            print(json.dumps(plan(args.expanded, args.line, args.target)))
        except ValueError as error:
            parser.error(str(error))
    else:
        fetch(args.directory.resolve(), args.version, binary_only=args.binary_only)


if __name__ == "__main__":
    main()
