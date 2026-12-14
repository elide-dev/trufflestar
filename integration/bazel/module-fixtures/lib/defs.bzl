load("@local//:meta.bzl", "MESSAGE")
load(":left.bzl", "LEFT")
load(":right.bzl", "RIGHT")

Note = provider(fields = ["text"])
Audit = provider(fields = ["value"])

def _leaf(ctx):
    return [Note(text = ctx.var["COMPILATION_MODE"] + "-" + ctx.label.name)]

leaf = rule(implementation = _leaf)

def _inspect(target, ctx):
    return [Audit(value = "aspect-" + target[Note].text)]

_inspector = aspect(implementation = _inspect)

def _configure(settings, attr):
    return {"//command_line_option:compilation_mode": "opt"}

_opt = transition(
    implementation = _configure,
    inputs = [],
    outputs = ["//command_line_option:compilation_mode"],
)

def _emit(ctx):
    parts = []
    for item in [LEFT, RIGHT, MESSAGE, ctx.attr.dep[0][Audit].value]:
        if item:
            parts.append(item)
    out = ctx.actions.declare_file(ctx.label.name + ".txt")
    ctx.actions.write(out, "|".join(parts))
    return [DefaultInfo(files = depset([out]))]

_emit_rule = rule(
    implementation = _emit,
    attrs = {
        "dep": attr.label(cfg = _opt, aspects = [_inspector]),
        "_allowlist_function_transition": attr.label(
            default = "@bazel_tools//tools/allowlists/function_transition_allowlist",
        ),
    },
)

def emit(name):
    _emit_rule(name = name, dep = "//lib:node")

def late_failure():
    native.filegroup(name = "registered")
    fail("late error")
