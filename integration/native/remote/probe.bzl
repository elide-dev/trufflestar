"""One deterministic action with an input and a distinct downloadable output."""

def _probe(ctx):
    result = ctx.actions.declare_file("result")
    ctx.actions.run(
        executable = "/bin/sh",
        arguments = ["-c", '/usr/bin/tr a-z A-Z < input > "$1"', "probe", result.path],
        inputs = [ctx.file.src],
        outputs = [result],
        mnemonic = "RemoteProbe",
    )
    return [DefaultInfo(files = depset([result]))]

probe = rule(
    implementation = _probe,
    attrs = {"src": attr.label(allow_single_file = True)},
)
