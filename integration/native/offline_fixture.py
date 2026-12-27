"""Local repository stubs for action tests that declare their own platform."""

from version import VERSION


def configure(workspace, name):
    root = workspace.parent
    policy = root / "offline"
    policy.write_text("block *\n")
    module = f'module(name = "{name}")\n'
    if VERSION.startswith("8."):
        # 8.x resolves the built-in platforms module even with a local host platform.
        platforms = root / "platforms"
        platforms.mkdir()
        (platforms / "MODULE.bazel").write_text('module(name = "platforms")\n')
        module += (
            'local_path_override(module_name = "platforms", path = "../platforms")\n'
        )
    (workspace / "MODULE.bazel").write_text(module)
    if VERSION.startswith("7."):
        # 7.x can use embedded tools without contacting the module registry.
        (workspace / "WORKSPACE").write_text(f'workspace(name = "{name}")\n')
        return ["--noenable_bzlmod", f"--experimental_downloader_config={policy}"]
    tools = root / "tools"
    tools.mkdir()
    (tools / "MODULE.bazel").write_text('module(name = "bazel_tools")\n')
    return [
        f"--downloader_config={policy}",
        f"--override_repository=bazel_tools={tools}",
    ]
