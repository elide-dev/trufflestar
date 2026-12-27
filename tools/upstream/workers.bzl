"""Elide compiler settings for the pinned upstream benchmark workspaces."""

# Some of the upstream modules depend on these only transitively.
# buildifier: disable=canonical-repository
load("@@protobuf+//:protobuf_version.bzl", "PROTOBUF_JAVA_VERSION")

# buildifier: disable=canonical-repository
load("@@protobuf+//bazel/toolchains:proto_lang_toolchain.bzl", "proto_lang_toolchain")

# buildifier: disable=canonical-repository
load("@@rules_java+//java:java_import.bzl", "java_import")

# JavaBuilder passes an exec path. KotlinBuilder resolves its worker via runfiles.
# Preserve the real executable's path so it can locate its distribution.
_LAUNCHER = """#!/usr/bin/env bash
set -eu
binary="$PWD/%s"
if [[ ! -x "$binary" ]]; then
  binary="${RUNFILES_DIR:?Expected directory-based Elide runfiles}/%s"
fi
if [[ $# == 3 && $1 == --safe-close && $3 == --persistent_worker ]]; then
  if [[ $2 == javac || $2 == kotlinc ]]; then
    export ELIDE_JVMTOOLS_VM_OPTIONS="-XX:JITCompilerThreadCount=2 -XX:JITCompilerInvocationThreshold=100 -XX:MaxHeapSize=536870912"
    if [[ $2 == javac ]]; then
      set -- "$@" --classpath-cache
    fi
  fi
elif [[ ${1:-} == kotlinc && ${2:-} == --jdeps ]]; then
  # KotlinBuilder silently retries a failed worker as a one-shot compile.
  echo "Unexpected one-shot Kotlin compile" >&2
  exit 1
elif [[ ${1:-} == java && ${2:-} == -- && ${5:-} == elide.java.builder.Main ]]; then
  # The adapter is a small dispatcher. Its child compiler has its own heap.
  shift 2
  set -- java -- -XX:+UseSerialGC -XX:TieredStopAtLevel=1 -Xms16m -Xmx256m "$@"
fi
exec "$binary" "$@"
"""

def _worker_impl(ctx):
    binary = ctx.executable.elide
    launcher = ctx.actions.declare_file(ctx.label.name + ".sh")
    if not binary.short_path.startswith("../"):
        fail("Expected an external Elide release")
    ctx.actions.write(
        launcher,
        _LAUNCHER % (binary.path, binary.short_path[3:]),
        is_executable = True,
    )
    files = ctx.runfiles(files = [binary]).merge(ctx.attr.elide[DefaultInfo].default_runfiles)
    return [DefaultInfo(executable = launcher, runfiles = files)]

compiler_worker = rule(
    implementation = _worker_impl,
    executable = True,
    attrs = {"elide": attr.label(executable = True, cfg = "target", allow_files = True)},
)

def worker_protos(name, runtimes, kotlin):
    """Use the published Java runtime only for the compiler's protocol classes.

    Args:
        name: Toolchain target to register in the disposable workspace.
        runtimes: Published Java versions mapped to checksum-pinned file targets.
        kotlin: KotlinBuilder lacks the JavaBuilder-specific shim transition.
    """

    # Match the actual protoc module even when a project raises its version.
    # An unknown version must have an archive verified before it can be used.
    java_import(
        name = "worker_runtime",
        jars = [runtimes[PROTOBUF_JAVA_VERSION]],
    )
    proto_lang_toolchain(
        name = "worker_java_proto",
        command_line = "--java_out=$(OUT)",
        runtime = ":worker_runtime",
        # Mirror protobuf's //java/core:toolchain well-known types.
        denylisted_protos = [
            # buildifier: disable=canonical-repository
            "@@protobuf+//:" + proto + "_proto"
            for proto in [
                "java_features",
                "any",
                "api",
                "compiler_plugin",
                "descriptor",
                "duration",
                "empty",
                "field_mask",
                "source_context",
                "struct",
                "timestamp",
                "type",
                "wrappers",
            ]
        ],
        visibility = ["//visibility:public"],
    )

    # Only exec configurations receive the host feature. JavaBuilder also
    # supplies a dedicated transition. Check actual consumers in build events.
    native.config_setting(
        name = "building_workers",
        values = {"features": "banda_prebuilt_proto"},
        flag_values = {} if kotlin else {"@rules_elide//elide/java:shim_build": "True"},
    )
    native.toolchain(
        name = name,
        # buildifier: disable=canonical-repository
        toolchain_type = "@@protobuf+//bazel/private:java_toolchain_type",
        toolchain = ":worker_java_proto",
        target_settings = [":building_workers"],
    )
