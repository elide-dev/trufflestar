load("//bazel:version.bzl", "VersionInfo")

def _emit(ctx):
    out = ctx.actions.declare_file("ts-result.txt")
    value = ctx.attr.version[VersionInfo].value
    files = sorted([f.short_path for f in ctx.files.srcs])
    ctx.actions.write(out, "module-0|" + value + "|" + "\n".join(files))
    return [DefaultInfo(files = depset([out]))]

emit = rule(implementation = _emit, attrs = {"version": attr.label(), "srcs": attr.label_list()})
