#!/usr/bin/env python3
"""Package local, pinned native Banda releases in an experimental two-CPU APE."""

import argparse
from hashlib import blake2b, sha256
import io
import os
from pathlib import Path
import re
import subprocess
from tempfile import TemporaryDirectory
from zipfile import BadZipFile, ZipFile, ZipInfo

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[2]
LOADERS = {
    "darwin-arm64": "ape-m1",
    "darwin-x86_64": "ape-x86_64.macho",
    "linux-arm64": "ape-aarch64.elf",
    "linux-x86_64": "ape-x86_64.elf",
}
TARGETS = (*LOADERS, "windows-arm64", "windows-x86_64")
LICENSES = "BAZEL-LICENSES.txt"


def matches_target(data, target):
    """Check ELF e_machine, Mach-O cputype or PE Machine in a 64-bit executable."""
    system, arch = target.split("-")
    arm = arch == "arm64"
    if system == "linux":
        return data.startswith(b"\x7fELF\x02\x01") and int.from_bytes(
            data[18:20], "little"
        ) == (183 if arm else 62)
    if system == "darwin":
        return data.startswith(b"\xcf\xfa\xed\xfe") and int.from_bytes(
            data[4:8], "little"
        ) == (0x100000C if arm else 0x1000007)
    pe = int.from_bytes(data[60:64], "little")
    return (
        data.startswith(b"MZ")
        and data.startswith(b"PE\0\0", pe)
        and int.from_bytes(data[pe + 4 : pe + 6], "little")
        == (0xAA64 if arm else 0x8664)
    )


def verify(data, target, label):
    with ZipFile(io.BytesIO(data)) as archive:
        names = archive.namelist()
        server_name = (
            "bazel-server.exe" if target.startswith("windows-") else "bazel-server"
        )
        if not names or names[0] != server_name or names[-1] != "install_base_key":
            raise ValueError(f"Missing {server_name} or install key for {target}")
        if archive.read("build-label.txt") != label.encode():
            raise ValueError(f"Wrong build label for {target}")
        with archive.open(names[0]) as server:
            if not matches_target(data, target) or not matches_target(
                server.read(4096), target
            ):
                raise ValueError(f"Wrong native OS or CPU for {target}")


def inputs(tag, directory, checksums, require_all):
    match = re.fullmatch(r"v([0-9]+\.[0-9]+\.[0-9]+)-trufflestar\.[0-9]+", tag)
    if not match:
        raise ValueError("Invalid Banda tag")
    sums = checksums or ROOT / "banda" / "releases" / tag / "SHA256SUMS"
    pins = {}
    for line in sums.read_text().splitlines():
        digest, sep, name = line.partition("  ")
        if not sep or not re.fullmatch("[a-f0-9]{64}", digest) or name in pins:
            raise ValueError(f"Invalid or duplicate checksum in {sums}")
        pins[name] = digest

    def read(name):
        data = (directory / name).read_bytes()
        if sha256(data).hexdigest() != pins.get(name):
            raise ValueError(f"Checksum mismatch for {name}")
        return data

    assets = {LICENSES: read(LICENSES)}
    missing = []
    for target in TARGETS:
        name = f"bazel-{match[1]}-trufflestar-native-{target}"
        if target.startswith("windows-"):
            name += ".exe"
        if name not in pins:
            missing.append(target)
            continue
        data = read(name)
        verify(data, target, tag[1:])
        assets["banda/" + target] = data
    if missing:
        message = "No pinned native application for " + ", ".join(missing)
        if require_all or len(missing) == len(TARGETS):
            raise ValueError(message)
        print(message)
    return assets


def store_loader(archive, target, loader):
    # Align a stored ZIP member to its own length. BSD and GNU dd can then
    # seek and copy the exact executable in one block, including its signature.
    entry = ZipInfo("loaders/" + target)
    pad = ZipInfo("loaders/.pad-" + target)
    pad.CRC = entry.CRC = 0  # FileHeader needs a value until writestr computes it.
    position = archive.start_dir + len(pad.FileHeader()) + len(entry.FileHeader())
    archive.writestr(pad, bytes(-position % len(loader)))
    archive.writestr(entry, loader)
    offset = entry.header_offset + len(entry.FileHeader())
    block, remainder = divmod(offset, len(loader))
    if remainder:
        raise ValueError(f"Misaligned loader for {target}")
    return block


def compile_launcher(tools, work, assets):
    # SHA-256 verifies the release. The launcher uses Cosmopolitan's built-in
    # BLAKE2b-256 to recheck bytes as it extracts the selected executable.
    with (work / "payloads.h").open("w") as header:
        print("static const struct Payload payloads[] = {", file=header)
        for name, data in assets.items():
            if name.startswith("banda/"):
                digest = blake2b(data, digest_size=32).digest()
                values = ", ".join(map(str, digest))
                print(f'  {{"{name[6:]}", {{{values}}}}},', file=header)
        print("};", file=header)

    def run(*args):
        subprocess.run(
            args, cwd=work, env=dict(os.environ, TMPDIR=str(work)), check=True
        )

    run("cc", "-Os", "-arch", "arm64", "-o", "ape-m1", tools / "ape-m1.c")
    run(
        tools / "cosmocc",
        "-Os",
        "-Wall",
        "-Werror",
        "-I.",
        "-o",
        "banda.com",
        HERE / "launcher.c",
    )
    bootstrap = (HERE / "bootstrap.sh").read_text().strip()
    run(
        "/bin/sh",
        tools / "apelink",
        "-G",
        "-S",
        bootstrap,
        "-l",
        tools / "ape-x86_64.elf",
        "-l",
        tools / "ape-aarch64.elf",
        "-M",
        tools / "ape-m1.c",
        "-o",
        "banda.com",
        "banda.com.dbg",
        "banda.aarch64.elf",
    )
    output = work / "banda.com"
    # Store the small Unix loaders uncompressed, ahead of the native apps.
    # Replace each marker in the -S script in place without moving any offsets.
    # Reading the offsets from ZipInfo avoids relying on apelink's layout.
    start = output.read_bytes().index(bootstrap.encode())
    with ZipFile(output, "a") as archive:
        for target, file in LOADERS.items():
            loader = ((work if target == "darwin-arm64" else tools) / file).read_bytes()
            block = store_loader(archive, target, loader)
            token = f"@{target}_loader_position@"
            assignment = f"block={block};len={len(loader)}"
            if len(assignment) > len(token) or bootstrap.count(token) != 1:
                raise ValueError(f"Invalid bootstrap slot for {target}")
            bootstrap = bootstrap.replace(token, assignment.ljust(len(token)))
        archive.writestr(ZipInfo("loaders/ape-m1.c"), (tools / "ape-m1.c").read_bytes())
        for name, data in assets.items():
            archive.writestr(ZipInfo(name), data)
    with output.open("r+b") as f:
        f.seek(start)
        f.write(bootstrap.encode())
    run("/bin/sh", tools / "pecheck", output)
    return output


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--tag", required=True)
    parser.add_argument("--payloads", type=Path, required=True)
    parser.add_argument(
        "--checksums",
        type=Path,
        help="Trusted SHA256SUMS, default banda/releases/<tag>/SHA256SUMS",
    )
    parser.add_argument(
        "--require-all",
        action="store_true",
        help="Reject incomplete six-platform manifests",
    )
    parser.add_argument("--cosmocc", type=Path, required=True)
    parser.add_argument("--output", type=Path, required=True)
    args = parser.parse_args()
    try:
        if args.cosmocc.name != "cosmocc" or not args.cosmocc.is_file():
            raise ValueError("Pass the path to libexec/cosmocc/bin/cosmocc")
        assets = inputs(args.tag, args.payloads, args.checksums, args.require_all)
        args.output.parent.mkdir(parents=True, exist_ok=True)
        with TemporaryDirectory(dir=args.output.parent.resolve()) as directory:
            binary = compile_launcher(
                args.cosmocc.resolve().parent, Path(directory), assets
            )
            binary.replace(args.output)
    except (BadZipFile, OSError, ValueError, KeyError) as e:
        parser.error(str(e))
    print(
        f"Built {args.output} with {', '.join(name[6:] for name in assets if name.startswith('banda/'))}"
    )


if __name__ == "__main__":
    main()
