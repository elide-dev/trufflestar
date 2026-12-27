"""Build the standalone CLI with the same Elide GraalVM distribution as the fork."""

load("@rules_java//java/common:java_common.bzl", "java_common")

def _native_cli_impl(ctx):
    # Native Image needs the original module descriptors in the individual jars.
    jars = ctx.attr.cli[java_common.JavaRuntimeClasspathInfo].runtime_classpath
    out = ctx.actions.declare_file(ctx.label.name)
    args = ctx.actions.args()
    args.add(ctx.file.jdk)
    args.add(out)
    args.add_joined(jars, join_with = ":")
    args.add("profile" if ctx.attr.profiling else "normal")
    args.add(ctx.file._cpu)
    training = []
    if ctx.file.training_build or ctx.file.training_module:
        if ctx.attr.profiling:
            fail("use a separate CLI for profiling and PGO training")
        if not (ctx.file.training_build and ctx.file.training_module):
            fail("provide both the training BUILD and its module")
        training = [ctx.file.training_build, ctx.file.training_module]
        args.add_all(training)
    ctx.actions.run_shell(
        inputs = depset([ctx.file.jdk, ctx.file._cpu] + training, transitive = [jars]),
        outputs = [out],
        arguments = [args],
        mnemonic = "TruffleStarNativeImage",
        progress_message = "Compiling TruffleStar with Shenandoah",
        # The distribution supplies the JDK. Linking still needs the host C toolchain.
        execution_requirements = {"no-remote": "1"},
        use_default_shell_env = True,
        command = """
set -eu
work=$(mktemp -d "${TMPDIR:-/tmp}/trufflestar.XXXXXXXX")
trap 'rm -rf "$work"' EXIT
tar -xzf "$1" -C "$work" --strip-components=1
home=$work
if test -d "$work/Contents/Home"; then home=$work/Contents/Home; fi
output="$PWD/$2"
classpath=$3
mode=$4
python3 "$5" > "$work/cpu.args"
shift 5
compile_cli() {
    "$home/bin/native-image" --gc=shenandoah --color=never -da -dsa \
        --parallelism=8 -J-Xmx12g -J--sun-misc-unsafe-memory-access=allow \
        --initialize-at-build-time=dev.trufflestar \
        -H:+UnlockExperimentalVMOptions -H:-SupportCompileInIsolates \
        -H:+VMContinuations -H:+VMContinuationsWithRuntimeCompilation -H:+LazyDeoptimization \
        @"$work/cpu.args" "$@" -H:-UnlockExperimentalVMOptions -cp "$classpath" dev.trufflestar.Main
}
if test "$mode" = profile; then
    compile_cli -O2 -H:-DeleteLocalSymbols -H:+PreserveFramePointer -o "$output"
elif test "$#" -eq 2; then
    compile_cli --pgo-instrument -o "$work/trainer"
    mkdir -p "$work/ws/app"
    cp "$1" "$work/ws/app/BUILD.bazel"
    cp "$2" "$work/ws/app/train.bzl"
    touch "$work/ws/app/skip.md" "$work/ws/app/a.txt" "$work/ws/app/b.txt"
    "$work/trainer" "-XX:ProfilesDumpFile=$work/cli.iprof" --package "$work/ws" app > "$work/expected"
    test -s "$work/cli.iprof"
    grep -Fqx 'filegroup(name = "docs", srcs = [":docs_0", ":docs_1"])' "$work/expected"
    compile_cli "--pgo=$work/cli.iprof" -H:+PGOPrintProfileQuality -o "$output"
    "$output" --package "$work/ws" app > "$work/actual"
    cmp "$work/expected" "$work/actual"
else
    compile_cli -O2 -o "$output"
fi
""",
    )
    return [DefaultInfo(executable = out)]

native_cli = rule(
    implementation = _native_cli_impl,
    executable = True,
    attrs = {
        "_cpu": attr.label(default = Label("//:integration/native/cpu.py"), allow_single_file = True),
        "cli": attr.label(providers = [java_common.JavaRuntimeClasspathInfo], mandatory = True),
        "jdk": attr.label(allow_single_file = True, mandatory = True),
        "profiling": attr.bool(),
        "training_build": attr.label(allow_single_file = True),
        "training_module": attr.label(allow_single_file = True),
    },
)
