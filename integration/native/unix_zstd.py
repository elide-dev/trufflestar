"""Compile Bazel's pinned zstd-jni for static linkage on Linux or macOS ARM64."""

import hashlib
from pathlib import Path
import platform
import subprocess
import tempfile
from zipfile import ZipFile

import cpu
from unix_jni import write_onload, write_symbols

# Match the source archive and digest in the Bazel Central Registry. The
# binding uses its own six-argument ZDICT_trainFromBuffer and needs the C
# implementation from this same archive, including the dictionary trainer.
VERSION = "1.5.6-9"
SHA256 = "3e6694c6e033fd94636db2b89e05cfec594f3315d58e4a273c75f9e1aff0a143"


def build_zstd(work, fork, jdk, toolchain, *, musl=False):
    darwin = platform.system() == "Darwin"
    if darwin and platform.machine().lower() not in ("arm64", "aarch64"):
        raise SystemExit("Static Darwin zstd-jni requires an Apple Silicon host")
    if (darwin and musl) or platform.system() not in ("Linux", "Darwin"):
        raise SystemExit("Unsupported static zstd-jni target")
    dependency = f'bazel_dep(name = "zstd-jni", version = "{VERSION}")'
    if dependency not in (fork / "MODULE.bazel").read_text():
        raise SystemExit("Update the static zstd-jni pin to match Bazel")

    build = work / "zstd-jni"
    build.mkdir(exist_ok=True)
    source = build / "source.zip"
    if not source.is_file():
        subprocess.run(
            [
                "curl",
                "-fsSL",
                "--retry",
                "3",
                "-o",
                source,
                f"https://codeload.github.com/luben/zstd-jni/zip/refs/tags/v{VERSION}",
            ],
            check=True,
        )
    if hashlib.sha256(source.read_bytes()).hexdigest() != SHA256:
        raise SystemExit(f"Checksum mismatch for {source}")
    prefix = f"zstd-jni-{VERSION}/src/main/native/"
    with ZipFile(source) as archive:
        for name in archive.namelist():
            if name.startswith(prefix):
                archive.extract(name, build)
    src = build / prefix
    if darwin:
        library = _darwin(
            build.resolve(), src.resolve(), jdk.resolve(), toolchain.resolve()
        )
    else:
        library = _linux(build, src, jdk, toolchain, musl)
    symbols = write_symbols(library, toolchain)
    required = {
        "JNI_OnLoad_zstd_jni",
        "Java_com_github_luben_zstd_ZstdInputStreamNoFinalizer_decompressStream",
        "Java_com_github_luben_zstd_ZstdOutputStreamNoFinalizer_compressStream",
    }
    if required - symbols:
        raise SystemExit(f"Missing zstd-jni exports: {sorted(required - symbols)}")
    return [f"-H:CLibraryPath={library.parent}", "-H:JNILibraryLinkage=zstd_jni:static"]


def _linux(build, src, jdk, toolchain, musl):
    tools = toolchain / "bin"
    subprocess.run(
        [
            tools / ("x86_64-unknown-linux-musl-clang" if musl else "clang"),
            f"-fuse-ld={tools / 'ld.lld'}",
            "-O3",
            "-DNDEBUG",
            *cpu.targets()[1],
            "-flto=thin",
            "-ffunction-sections",
            "-fdata-sections",
            "-std=c99",
            "-DZSTD_LEGACY_SUPPORT=4",
            "-DZSTD_MULTITHREAD=1",
            # ELF enables weak trace callbacks by default. They must not
            # resolve against the Native Image runtime's separate libzstd.
            "-DZSTD_TRACE=0",
            f"-I{jdk}/include",
            f"-I{jdk}/include/linux",
            f"-I{src}",
            f"-I{src}/common",
            "-r",
            "-o",
            build / "binding.o",
            write_onload(build, "zstd_jni"),
            *sorted(src.rglob("*.c")),
            *(sorted(src.rglob("*.S")) if cpu.targets()[1] == cpu.X86_C else []),
        ],
        check=True,
    )
    # Graal links its own libzstd for compressed image data. Keep only
    # JNI entry points externally visible to isolate the two zstd ABIs.
    obj = build / "zstd_jni.o"
    subprocess.run(
        [
            tools / "llvm-objcopy",
            "--wildcard",
            "--keep-global-symbol=Java_*",
            "--keep-global-symbol=JNI_OnLoad_zstd_jni",
            build / "binding.o",
            obj,
        ],
        check=True,
    )
    _verify_elf_symbols(_globals(tools, [obj]), _globals(tools, [obj], defined=False))
    library = build / "libzstd_jni.a"
    subprocess.run([tools / "llvm-ar", "rcs", library, obj], check=True)
    return library


def _verify_elf_symbols(definitions, references):
    # The SDK also links zstd. No private cross-library resolution is safe.
    leaked = {
        name
        for name in definitions
        if name != "JNI_OnLoad_zstd_jni" and not name.startswith("Java_")
    }
    leaked.update(
        name
        for name in references
        if name.lstrip("_").startswith(("ZSTD_", "ZDICT_", "HUF_", "FSE_"))
    )
    if leaked:
        raise SystemExit(f"Unisolated zstd-jni symbols: {sorted(leaked)}")


def _globals(tools, objects, *, defined=True):
    output = subprocess.check_output(
        [
            tools / "llvm-nm",
            "--defined-only" if defined else "--undefined-only",
            "--extern-only",
            "--format=just-symbols",
            *objects,
        ],
        text=True,
    )
    # llvm-nm separates objects with a blank line and a "filename:" heading.
    return {s for s in output.splitlines() if s and not s.endswith(":")}


def _verify_namespace(before, renamed, definitions, references, sdk_symbols):
    expected = {renamed.get(name, name) for name in before}
    if definitions != expected:
        raise SystemExit(
            f"Unexpected zstd-jni exports: {sorted(definitions ^ expected)}"
        )
    # An unrenamed reference could silently resolve against Native Image's zstd.
    leaked = (references & renamed.keys()) | ((references | definitions) & sdk_symbols)
    if leaked:
        raise SystemExit(f"Unisolated zstd-jni symbols: {sorted(leaked)}")


def _darwin(build, src, jdk, toolchain):
    tools = toolchain / "bin"
    sdk = subprocess.check_output(["xcrun", "--show-sdk-path"], text=True).strip()
    sdk_symbols = _globals(tools, [jdk / "lib/svm/clibraries/darwin-aarch64/libzstd.a"])
    # The only assembly in this pin is for AMD64. Keep the ARM64 objects as
    # ThinLTO bitcode through archiving, including the JNI initializer.
    sources = [write_onload(build, "zstd_jni"), *sorted(src.rglob("*.c"))]
    compiler = [
        tools / "clang",
        "-isysroot",
        sdk,
        "-mmacosx-version-min=11.0",
        *cpu.targets()[1],
        "-flto=thin",
        "-DNDEBUG",
        "-std=c99",
        "-DZSTD_LEGACY_SUPPORT=4",
        "-DZSTD_MULTITHREAD=1",
        f"-I{jdk}/include",
        f"-I{jdk}/include/darwin",
        f"-I{src}",
        f"-I{src}/common",
        "-c",
        *sources,
    ]
    with tempfile.TemporaryDirectory(dir=build) as tmp:
        stage = Path(tmp)
        objects = [stage / source.with_suffix(".o").name for source in sources]
        if len(set(objects)) != len(objects):
            raise SystemExit("Duplicate zstd-jni object names")
        subprocess.run([*compiler, "-O0"], cwd=stage, check=True)
        before = _globals(tools, objects)
        # Mach-O names include an ABI underscore. Ordinary -D renames fail
        # because the binding undefines some of its own macros (ZSTD_isError).
        renamed = {
            name: "_banda_zstd_jni" + name
            for name in before
            if not name.startswith(("_Java_", "_JNI_OnLoad_"))
        }
        if "_ZDICT_trainFromBuffer" not in renamed:
            raise SystemExit("Missing zstd-jni dictionary trainer")
        header = stage / "namespace.h"
        header.write_text(
            "".join(
                f"#pragma redefine_extname {name[1:]} {renamed[name]}\n"
                for name in sorted(renamed)
            )
        )
        # The legacy v04 decoder also declares static functions with these
        # names. Clang correctly ignores the pragma on those local symbols.
        subprocess.run(
            [*compiler, "-O3", "-include", header, "-Wno-pragmas"],
            cwd=stage,
            check=True,
        )
        archive = stage / "libzstd_jni.a"
        subprocess.run([tools / "llvm-ar", "rcs", archive, *objects], check=True)
        _verify_namespace(
            before,
            renamed,
            _globals(tools, [archive]),
            _globals(tools, [archive], defined=False),
            sdk_symbols,
        )
        return archive.replace(build / archive.name)
