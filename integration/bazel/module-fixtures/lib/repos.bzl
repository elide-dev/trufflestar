def _repository(ctx):
    ctx.file("BUILD.bazel", 'exports_files(["entry"])\n')
    ctx.file("entry", "repository-output")
    ctx.file("meta.bzl", "MESSAGE = " + repr(ctx.attr.message) + "\n")

_repo = repository_rule(implementation = _repository, attrs = {"message": attr.string()})

def _extension(ctx):
    _repo(name = "generated_repo", message = "extension-" + ctx.modules[0].name)

generated = module_extension(implementation = _extension)
