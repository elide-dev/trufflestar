"""Compile the zstd-jni revision in Bazel's server JAR for static musl."""

import hashlib
import subprocess
from zipfile import ZipFile

import cpu
from musl_jni import write_onload, write_symbols

# Match the source archive and digest in the Bazel Central Registry. The
# binding uses its own six-argument ZDICT_trainFromBuffer and needs the C
# implementation from this same archive, including the dictionary trainer.
VERSION = "1.5.6-9"
SHA256 = "3e6694c6e033fd94636db2b89e05cfec594f3315d58e4a273c75f9e1aff0a143"


def build_zstd(work, fork, jdk, toolchain):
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
    tools = toolchain / "bin"
    subprocess.run(
        [
            tools / "x86_64-unknown-linux-musl-clang",
            "-O3",
            *cpu.X86_C,
            "-flto=thin",
            "-ffunction-sections",
            "-fdata-sections",
            "-std=c99",
            "-DZSTD_LEGACY_SUPPORT=4",
            "-DZSTD_MULTITHREAD=1",
            f"-I{jdk}/include",
            f"-I{jdk}/include/linux",
            f"-I{src}",
            f"-I{src}/common",
            "-r",
            "-o",
            build / "binding.o",
            write_onload(build, "zstd_jni"),
            *sorted(src.rglob("*.c")),
            *sorted(src.rglob("*.S")),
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
    library = build / "libzstd_jni.a"
    subprocess.run([tools / "llvm-ar", "rcs", library, obj], check=True)
    symbols = write_symbols(library, toolchain)
    required = {
        "JNI_OnLoad_zstd_jni",
        "Java_com_github_luben_zstd_ZstdInputStreamNoFinalizer_decompressStream",
        "Java_com_github_luben_zstd_ZstdOutputStreamNoFinalizer_compressStream",
    }
    if required - symbols:
        raise SystemExit(f"Missing zstd-jni exports: {sorted(required - symbols)}")
    return [f"-H:CLibraryPath={build}", "-H:JNILibraryLinkage=zstd_jni:static"]
