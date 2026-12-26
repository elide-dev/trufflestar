"""Select the native compiler and target libraries from one Elide LLVM release."""

import json
from pathlib import Path
import platform
import subprocess

VERSION = "2026.12.5"


def triple(musl=False):
    if platform.system() == "Darwin":
        return "arm64-apple-darwin"
    cpu = "aarch64" if platform.machine().lower() in ("arm64", "aarch64") else "x86_64"
    return f"{cpu}-unknown-linux-{'musl' if musl else 'gnu'}"


def verify_bitcode(tools, archive, *, fat):
    # Darwin libraries contain raw bitcode. Linux uses ELF objects with both
    # machine code and an IR section. Skip assembly members without IR.
    if fat:
        sections = subprocess.check_output(
            [tools / "llvm-readelf", "--sections", "--wide", archive], text=True
        )
        if ".llvm.lto" not in sections:
            raise SystemExit(f"Missing LLVM IR in {archive}")
    else:
        ar = tools / "llvm-ar"
        members = subprocess.check_output([ar, "t", archive], text=True).splitlines()
        if not members:
            raise SystemExit(f"Empty LLVM archive {archive}")
        bitcode = subprocess.check_output([ar, "p", archive, members[0]])
        report = subprocess.check_output(
            [tools / "llvm-bcanalyzer", "-"], input=bitcode
        )
        if b"GLOBALVAL_SUMMARY_BLOCK" not in report:
            raise SystemExit(f"Missing ThinLTO summary in {archive}")


def validate(prefix, *, musl=False):
    target = triple(musl)
    manifest = prefix / "share/elide-toolchain/manifest.json"
    if not manifest.is_file():
        raise SystemExit(
            f"Missing {manifest}. Extract the Elide LLVM {VERSION} distribution"
        )
    release = json.loads(manifest.read_text())
    if release["version"] != VERSION or target not in {
        item["triple"] for item in release["targets"]
    }:
        raise SystemExit(f"Expected Elide LLVM {VERSION} for {target}")
    mac = "darwin" in target
    paths = [
        Path("bin/clang"),
        Path("bin/ld64.lld" if mac else "bin/ld.lld"),
        Path(f"bin/{target}.cfg"),
        Path(f"sysroot/{target}/usr/lib/libz.a"),
    ]
    if not mac:
        if target not in release["features"]["fatLto"]["targets"]:
            raise SystemExit(f"Expected FatLTO libraries for {target}")
        paths.extend(
            Path("lib") / target / name
            for name in ("libc++.a", "libc++abi.a", "libunwind.a")
        )
    for path in paths:
        if not (prefix / path).is_file():
            raise SystemExit(f"Incomplete Elide toolchain, missing {prefix / path}")
    compiler = subprocess.check_output([prefix / "bin/clang", "--version"], text=True)
    if (
        "clang version 23." not in compiler
        or f"Target: {target.split('-')[0]}-" not in compiler
    ):
        raise SystemExit(f"Expected LLVM 23 targeting {target}")
    if mac:
        archive = prefix / "sysroot" / target / "usr/lib/libz.a"
    else:
        archive = prefix / "lib" / target / "libc++.a"
    verify_bitcode(prefix / "bin", archive, fat=not mac)
    print(f"Elide LLVM {VERSION} for {target} with ThinLTO", flush=True)


def image_flags(prefix):
    # Keep native compilation and linking on the same driver as the client.
    # SVM emits its own machine code. ThinLTO covers link-time LLVM inputs.
    mac = platform.system() == "Darwin"
    tools = prefix / "bin"
    linker = tools / ("ld64.lld" if mac else "ld.lld")
    flags = [
        f"--native-compiler-path={tools / 'clang'}",
        f"-H:NativeLinkerOption=-fuse-ld={linker}",
        "-H:NativeLinkerOption=-flto=thin",
        "-H:NativeLinkerOption=-Wl,--thinlto-jobs=6,--threads=6,--lto-O3",
    ]
    if mac:
        # SVM's Darwin version detector only recognizes Apple Clang. We check
        # the release manifest, target, Clang version and SDK explicitly.
        sdk = subprocess.check_output(["xcrun", "--show-sdk-path"], text=True).strip()
        flags.extend(
            ["-H:-CheckToolchain", f"--native-compiler-options=-isysroot{sdk}"]
        )
    else:
        flags.append("-H:NativeLinkerOption=-Wl,--fat-lto-objects")
    return flags
