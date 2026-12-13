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
    ctx.actions.run_shell(
        inputs = depset([ctx.file.jdk], transitive = [jars]),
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
"$home/bin/native-image" --gc=shenandoah --color=never \
    --parallelism=8 -J--sun-misc-unsafe-memory-access=allow \
    --initialize-at-build-time=dev.trufflestar \
    -H:+UnlockExperimentalVMOptions -H:-SupportCompileInIsolates -H:-UnlockExperimentalVMOptions \
    -cp "$3" -o "$PWD/$2" dev.trufflestar.Main
""",
    )
    return [DefaultInfo(executable = out)]

native_cli = rule(
    implementation = _native_cli_impl,
    executable = True,
    attrs = {
        "cli": attr.label(providers = [java_common.JavaRuntimeClasspathInfo], mandatory = True),
        "jdk": attr.label(allow_single_file = True, mandatory = True),
    },
)
