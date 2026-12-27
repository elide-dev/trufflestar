"""TruffleData's static JSON backend for the native Bazel server."""

import hashlib
import json
from pathlib import Path
import platform
import subprocess

import elide_llvm
import port

HERE = Path(__file__).resolve().parent
LOCK = json.loads((HERE / "json/lock.json").read_text())
PLATFORMS = {
    ("Darwin", "arm64"): "osx-aarch64",
    ("Darwin", "aarch64"): "osx-aarch64",
    ("Linux", "x86_64"): "linux-x86_64-gnu",
    ("Linux", "amd64"): "linux-x86_64-gnu",
    ("Linux", "aarch64"): "linux-aarch64-gnu",
    ("Linux", "arm64"): "linux-aarch64-gnu",
}


def classifier(musl):
    if musl or not port.OPTIONS.get("json", True):
        return None
    return PLATFORMS.get((platform.system(), platform.machine().lower()))


def fetch(work, module, suffix=".jar"):
    version = LOCK["version"]
    name = f"truffledata-{module}-{version}{suffix}"
    digest = LOCK["sha256"][name]
    url = f"https://maven.elide.dev/dev/elide/truffledata-{module}/{version}/{name}"
    directory = work / "json"
    directory.mkdir(exist_ok=True)
    path = directory / name
    if not path.exists():
        subprocess.run(["curl", "-fsSL", "--retry", "3", url, "-o", path], check=True)
    if hashlib.sha256(path.read_bytes()).hexdigest() != digest:
        raise SystemExit(f"Checksum mismatch for {name}")
    return path


def linux_library(library, archive, toolchain):
    # Native Image inserts -lstdc++ before NativeLinkerOption. Putting static
    # libc++ after it mixes exception runtimes and turns a syntax error into
    # TD_JSON_INTERNAL. An ld input script keeps all three archives together.
    if toolchain:
        runtime = toolchain / "lib" / elide_llvm.triple() / "libc++.a"
    else:
        runtime = Path(
            subprocess.check_output(
                ["gcc", "-print-file-name=libc++.a"], text=True
            ).strip()
        ).resolve()
    abi = runtime.with_name("libc++abi.a")
    if not runtime.is_file() or not abi.is_file():
        raise SystemExit("Install libc++-dev and libc++abi-dev for TruffleData JSON")
    paths = [archive.resolve(), runtime, abi]
    if any('"' in str(path) or "\n" in str(path) for path in paths):
        raise SystemExit("Unsupported path in TruffleData linker input")
    library.write_text("INPUT ( " + " ".join(f'"{path}"' for path in paths) + " )\n")


def java_jars(work, *, cells=True):
    # truffledata-core comes from rpc.lock.json. Never ship the JVM FFM backend.
    modules = ["json", "json-bindings", "tape"]
    if cells:
        modules.extend(["cells", "json-cells"])
    return [fetch(work, module) for module in modules]


def runtime_jars(runfiles):
    jars = sorted(runfiles.resolve().glob("*/org/graalvm/**/*.jar"))
    if not any("truffle-runtime-" in jar.name for jar in jars):
        raise SystemExit(
            f"Missing Truffle runtime in {runfiles}. Build //:trufflestar first."
        )
    return jars


def dependencies(work, target, *, cells=True, toolchain=None):
    if not target:
        return [], []
    jars = java_jars(work, cells=cells)
    arch = LOCK["classifiers"][target]
    # Linux publishes fat objects. Darwin publishes LLVM bitcode separately.
    variant = "-bitcode" if toolchain and arch.startswith("macos-") else ""
    archive = fetch(work, "json", f"-{arch}{variant}.a")
    if toolchain:
        elide_llvm.verify_bitcode(
            toolchain / "bin", archive, fat=arch.startswith("linux-")
        )
    library = archive.with_name("libtruffledata_json.a")
    flags = [
        # The Truffle feature places generated tape interop exports in the image heap.
        "--initialize-at-build-time=dev.elide.truffledata",
        "--initialize-at-run-time=net.starlark.java.eval.JsonBackend",
        f"-H:CLibraryPath={library.parent.resolve()}",
    ]
    if arch.startswith("linux-"):
        linux_library(library, archive, toolchain)
    else:
        library.write_bytes(archive.read_bytes())
        flags.append("-H:NativeLinkerOption=-lc++")
    if cells:
        # Select Myna's static invoke bindings at image build time. The feature
        # and property must agree or TruffleData rejects the image.
        flags.extend(
            [
                "-Dtruffledata.json.cells=true",
                "--features=dev.elide.truffledata.json.JsonCellsFeature",
            ]
        )
    return jars, flags


def linker_options(jdk):
    if platform.system() != "Darwin":
        return []
    # Native Image passes -no_compact_unwind to Apple ld. That strips C++
    # unwind tables and aborts the process on malformed input. The bundled
    # ld64.lld preserves them, so the parser can return its syntax status.
    linker = jdk.resolve() / "lib/svm/bin/ld64.lld"
    if not linker.is_file():
        raise SystemExit(f"TruffleData JSON requires the Elide linker at {linker}")
    return [f"-H:NativeLinkerOption=-fuse-ld={linker}"]


def sources(work, fork, *, strict=False):
    # Instrumented, heap-profile and final builds each get a private copy.
    source = fork / "src/main/java/net/starlark/java/lib/json/Json.java"
    patched = work / "Json.java"
    subprocess.run(
        [
            "patch",
            *(["-f", "-F", "0"] if strict else []),
            "-o",
            patched,
            source,
            port.patch_file(HERE / "json/starlark.patch"),
        ],
        check=True,
    )
    return [patched, HERE / "JsonBackend.java"]
