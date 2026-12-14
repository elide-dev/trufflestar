"""Copy a real input in a sandbox, then process it with a single persistent worker."""

def _process(ctx):
    copy = ctx.actions.declare_file("copy")
    ctx.actions.run(
        inputs = [ctx.file.src],
        outputs = [copy],
        executable = "/bin/cp",
        arguments = [ctx.file.src.path, copy.path],
        mnemonic = "ProbeCopy",
    )
    out = ctx.actions.declare_file("result")
    args = ctx.actions.args()
    args.add(copy)
    args.add(out)
    args.set_param_file_format("multiline")
    args.use_param_file("@%s", use_always = True)
    ctx.actions.run(
        executable = ctx.executable.worker,
        inputs = [copy],
        outputs = [out],
        arguments = [args],
        mnemonic = "ProbeWork",
        execution_requirements = {
            "requires-worker-protocol": "json",
            "supports-workers": "1",
        },
    )
    return [DefaultInfo(files = depset([out]))]

process = rule(
    implementation = _process,
    attrs = {
        "src": attr.label(allow_single_file = True),
        "worker": attr.label(allow_files = True, executable = True, cfg = "exec"),
    },
)
