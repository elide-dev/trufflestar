"""Build Bazel's Unix JNI bindings for static linkage into Native Image."""

from pathlib import Path
import platform
import shutil
import subprocess

import cpu
import port
from client_build import _optimized_flags


def write_onload(directory: Path, library: str) -> Path:
    """Static JNI requires a named initializer even for a library with no setup."""
    source = directory / "onload.c"
    source.write_text(
        "#include <jni.h>\n"
        f"JNIEXPORT jint JNICALL JNI_OnLoad_{library}(JavaVM *vm, void *reserved) {{\n"
        "  return JNI_VERSION_1_8;\n"
        "}\n"
    )
    return source


def write_symbols(archive: Path, toolchain: Path) -> set[str]:
    """Supply Native Image's static JNI resolver with the archive's exports."""
    output = subprocess.check_output(
        [
            toolchain / "bin/llvm-nm",
            "--defined-only",
            "--extern-only",
            "--format=just-symbols",
            archive,
        ],
        text=True,
    )
    # Mach-O adds an ABI underscore. SVM matches literal JNI names.
    symbols = {
        name
        for line in output.splitlines()
        if (name := line.removeprefix("_")).startswith(("Java_", "JNI_On"))
    }
    if not symbols:
        raise SystemExit(f"No JNI entry points in {archive}")
    Path(f"{archive}.symbols").write_text("\n".join(sorted(symbols)) + "\n")
    return symbols


def build_jni(work, fork, jdk, toolchain, *, musl=False, bazel="bazel"):
    """Compile the upstream Unix bindings and all their native dependencies."""
    mac = platform.system() == "Darwin"
    # Keep ThinLTO inputs on the same compiler, CPU and SDK as the client.
    compiler = "x86_64-linux-musl-gcc" if musl else "clang"
    host = "darwin" if mac else "linux"
    sdk = []
    if mac:
        path = subprocess.check_output(["xcrun", "--show-sdk-path"], text=True).strip()
        sdk = ["-isysroot", path, "-mmacosx-version-min=11.0"]
    # Add a target in the temporary fork so we use the same private JNI,
    # BLAKE3 and C++ utility dependencies as Bazel's shared library.
    package = fork / "src/main/native"
    build = package / "BUILD"
    extra = port.patch_file(Path(__file__).with_name("unix-jni.BUILD")).read_text()
    if extra not in build.read_text():
        with build.open("a") as output:
            output.write("\n" + extra)
    base = work / ("jni-out" if musl else "client-out")
    subprocess.run(
        [
            bazel,
            "--batch",
            f"--output_base={base}",
            "build",
            "--jobs=3",
            "--repo_env=ANDROID_HOME=",
            f"--symlink_prefix={work}/jni-bazel-",
            "--force_pic",
            # The configured symbol checker uses the host nm, which cannot
            # read ThinLTO bitcode. Inspect with Elide's llvm-nm below.
            "--features=-symbol_check",
            # musl exposes the stat64 aliases used by unix_jni.h on request.
            *(["--copt=-D_LARGEFILE64_SOURCE"] if musl else []),
            *_optimized_flags(toolchain, static_musl=musl),
            "//src/main/native:unix_jni",
        ],
        check=True,
        cwd=fork,
    )
    directory = work / "jni"
    directory.mkdir(exist_ok=True)
    archive = directory / "libunix_jni.a"
    shutil.copyfile(work / "jni-bazel-bin/src/main/native/libunix_jni.a", archive)
    initializer = directory / "onload.o"
    subprocess.run(
        [
            toolchain / "bin" / compiler,
            "-flto=thin",
            "-O3",
            "-DNDEBUG",
            *cpu.targets()[1],
            *sdk,
            f"-I{jdk}/include",
            f"-I{jdk}/include/{host}",
            "-c",
            write_onload(directory, "unix_jni"),
            "-o",
            initializer,
        ],
        check=True,
    )
    subprocess.run([toolchain / "bin/llvm-ar", "rs", archive, initializer], check=True)
    symbols = write_symbols(archive, toolchain)
    if "JNI_OnLoad_unix_jni" not in symbols:
        raise SystemExit(f"Missing JNI_OnLoad_unix_jni in {archive}")
    for entry in (
        "jni_JniLoader_00024ForceLinkingHelper_link",
        "unix_NativePosixFiles_stat",
        "vfs_bazel_Blake3MessageDigest_hasher_1size",
    ):
        if "Java_com_google_devtools_build_lib_" + entry not in symbols:
            raise SystemExit(f"Missing JNI entry point {entry} in {archive}")
    if mac:
        for name in (
            "platform_SystemMemoryPressureMonitor_registerJNI",
            "platform_SystemSuspensionModule_registerJNI",
            "skyframe_MacOSXFsEventsDiffAwareness_create",
        ):
            if "Java_com_google_devtools_build_lib_" + name not in symbols:
                raise SystemExit(f"Missing Darwin JNI entry point {name}")
    frameworks = ["-Wl,-framework,CoreServices", "-Wl,-framework,IOKit"] if mac else []
    return [
        f"-H:CLibraryPath={directory}",
        "-H:JNILibraryLinkage=unix_jni:static",
        *(f"-H:NativeLinkerOption={f}" for f in frameworks),
    ]
