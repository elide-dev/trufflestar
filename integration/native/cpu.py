"""CPU targets shared by Banda, PGO training, and native benchmarks."""

import platform
import subprocess

# Elide .17 defines Haswell as v3 + AES + CLMUL. Clang's -march=haswell
# also permits RDRAND, INVPCID, FSGSBASE and XSAVEOPT and omits AES.
X86_C = ("-march=x86-64-v3", "-maes", "-mpclmul", "-mtune=haswell")
# Explicit selection replaces the SDK defaults. Preserve all three defaults
# and enable the two optional guarded AVX-512 paths.
X86_DISPATCH = "-H:RuntimeCheckedCPUFeatures=AVX,AVX2,POPCNT,AVX512F,AVX512BW"


def targets():
    """Return Native Image and C compiler flags for the same instruction set."""
    arch = platform.machine().lower()
    system = platform.system()
    if arch in ("amd64", "x86_64"):
        native = ("/arch:AVX2",) if system == "Windows" else X86_C
        return ("-march=haswell", X86_DISPATCH), native
    if arch in ("arm64", "aarch64"):
        if system == "Darwin":
            return ("-march=apple-m1",), ("-mcpu=apple-m1",)
        if system == "Linux":
            # SVM's 8.1 adds CRC and LSE. Clang's also adds RDM.
            return ("-march=armv8.1-a+aes+sha2",), ("-march=armv8-a+crc+lse+crypto",)
    return (), ()


def image_flags():
    svm, native = targets()
    return [*svm, *(f"--native-compiler-options={flag}" for flag in native)]


def client_flags(*, thinlto):
    _, native = targets()
    flags = [f"--copt={flag}" for flag in native]
    if thinlto and native:
        flags.append("--linkopt=" + native[0])
    return flags


def verify_compiler(command):
    """Check the effective compiler configuration, including driver defaults."""
    _, flags = targets()
    if not flags:
        raise SystemExit("No CPU target for the requested Elide LLVM build")
    if flags == X86_C:
        required = {"__AVX2__", "__AES__", "__PCLMUL__", "__BMI2__", "__FMA__"}
        forbidden = {"__RDRND__", "__FSGSBASE__", "__INVPCID__", "__XSAVEOPT__"}
        forbidden_prefix = "__AVX512"
    else:
        required = {
            "__ARM_FEATURE_ATOMICS",
            "__ARM_FEATURE_CRC32",
            "__ARM_FEATURE_AES",
            "__ARM_FEATURE_SHA2",
        }
        forbidden = set()
        if platform.system() == "Linux":
            forbidden = {"__ARM_FEATURE_DOTPROD", "__ARM_FEATURE_QRDMX"}
        forbidden_prefix = "__ARM_FEATURE_SVE"
    for lang in ("c", "c++"):
        output = subprocess.check_output(
            [*command, *flags, "-dM", "-E", "-x", lang, "-"], input="", text=True
        )
        macros = {
            line.split()[1]
            for line in output.splitlines()
            if line.startswith("#define ")
        }
        unexpected = (macros & forbidden) | {
            m for m in macros if m.startswith(forbidden_prefix)
        }
        if unexpected or not required <= macros:
            raise SystemExit(
                f"{lang} CPU target mismatch, missing {sorted(required - macros)}, "
                f"unexpected {sorted(unexpected)}"
            )


if __name__ == "__main__":
    print(*image_flags(), sep="\n")
