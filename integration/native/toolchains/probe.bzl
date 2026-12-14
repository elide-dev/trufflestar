"""Resolve a declared host toolchain and compile a single independent fixture."""

def _compiler_impl(ctx):
    return [platform_common.ToolchainInfo(
        argv = ctx.attr.argv,
        assets = ctx.files.assets,
        environment = ctx.attr.environment,
    )]

host_compiler = rule(
    implementation = _compiler_impl,
    attrs = {
        "argv": attr.string_list(mandatory = True),
        "assets": attr.label_list(allow_files = True),
        "environment": attr.string_dict(),
    },
)

_COMPILER = "//:compiler_type"

def _compile_impl(ctx):
    compiler = ctx.toolchains[_COMPILER]
    output = ctx.actions.declare_file("probe." + ctx.attr.extension)
    ctx.actions.run(
        executable = ctx.file.builder,
        arguments = [output.path] + compiler.argv,
        inputs = depset(ctx.files.srcs + compiler.assets),
        outputs = [output],
        env = compiler.environment,
        mnemonic = ctx.attr.action_name,
        progress_message = "Compile %{label} with the registered host toolchain",
    )
    return [DefaultInfo(files = depset([output]))]

compile_probe = rule(
    implementation = _compile_impl,
    attrs = {
        "action_name": attr.string(mandatory = True),
        "builder": attr.label(allow_single_file = True, mandatory = True),
        "extension": attr.string(mandatory = True),
        "srcs": attr.label_list(allow_files = True, mandatory = True),
    },
    toolchains = [_COMPILER],
)
