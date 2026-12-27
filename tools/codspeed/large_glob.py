"""Exercise Skyframe's source-file and directory checks in a warm workspace."""

import subprocess

RULE = r"""
def _scan(ctx):
    out = ctx.actions.declare_file("paths.txt")
    ctx.actions.write(out, "\n".join(sorted([f.short_path for f in ctx.files.srcs])))
    return [DefaultInfo(files = depset([out]))]

scan = rule(implementation = _scan, attrs = {"srcs": attr.label_list(allow_files = True)})
"""


def large_glob(args, work, startup, warm_cases):
    workspace = work / "workspace"
    workspace.mkdir()
    (workspace / "MODULE.bazel").write_text('module(name = "source_probe")\n')
    (workspace / "BUILD.bazel").write_text(
        'load(":scan.bzl", "scan")\n'
        'platform(name = "platform")\n'
        'scan(name = "all_files", srcs = glob(["data/*/*.txt"]))\n'
    )
    (workspace / "scan.bzl").write_text(RULE)
    tools = work / "tools"
    tools.mkdir()
    (tools / "MODULE.bazel").write_text('module(name = "bazel_tools")\n')
    policy = work / "offline"
    policy.write_text("block *\n")
    names = []
    for directory in range(128):
        prefix = f"data/{directory:03d}"
        (workspace / prefix).mkdir(parents=True)
        for index in range(100):
            name = f"{prefix}/{index:03d}.txt"
            (workspace / name).touch()
            names.append(name)
    build = [
        *startup,
        "build",
        "--jobs=4",
        "--noshow_progress",
        "--disk_cache=",
        "--lockfile_mode=off",
        "--repository_disable_download",
        f"--downloader_config={policy}",
        f"--override_repository=bazel_tools={tools}",
        "--incompatible_autoload_externally=",
        "--host_platform=//:platform",
        "--platforms=//:platform",
        "//:all_files",
    ]
    output = workspace / "bazel-bin/paths.txt"
    pidfile = work / "output/server/server.pid.txt"

    def verify():
        if output.read_text().splitlines() != names:
            raise SystemExit("Incorrect glob membership")
        current = pidfile.read_text().strip()
        if not current.isdecimal() or current != pid:
            raise SystemExit("The glob build restarted the daemon. Discard this run.")

    try:
        subprocess.run(build, cwd=workspace, check=True)
        pid = pidfile.read_text().strip()
        verify()
        warm_cases(args, work, workspace, [("Large glob / unchanged", build)])
        verify()
        (workspace / names.pop()).unlink()
        subprocess.run(build, cwd=workspace, check=True)
        verify()
    finally:
        subprocess.run([*startup, "shutdown"], cwd=workspace, check=True)
