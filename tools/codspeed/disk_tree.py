"""Profile verified REAPI tree hits in two isolated warm Banda daemons."""

from contextlib import ExitStack
from pathlib import Path
import shutil
import subprocess
import sys

FILES = 512
RULE = """\
def _tree(ctx):
    out = ctx.actions.declare_directory(ctx.label.name + ".tree")
    ctx.actions.run(
        executable = "/bin/sh",
        arguments = [
            "-c",
            'set -eu; /bin/mkdir -p "$1"; i=0; while [ "$i" -lt "$2" ]; do ' +
            'printf %04d "$((i * $3))" > "$1/$i"; i=$((i+1)); done',
            "disk-tree", out.path, str(ctx.attr.count), "1" if ctx.attr.unique else "0",
        ],
        outputs = [out],
        mnemonic = "DiskTree",
    )
    return [DefaultInfo(files = depset([out]))]

tree = rule(implementation = _tree, attrs = {"count": attr.int(), "unique": attr.bool()})
"""

# Remove one output so Skyframe has to rediscover the action. Leave the inputs
# unchanged so it requests the exact key primed before profiling.
HIT = """\
set -euo pipefail
cd "$1"
tree="bazel-bin/$2.tree"
file="$tree/$3"
expected=$4
pidfile=$5
pid=$6
shift 6
chmod u+w "$tree"
rm "$file"
if ! log=$("$@" 2>&1) || [[ $log != *" 1 disk cache hit"* ]]; then
    echo "$log" >&2
    exit 1
fi
[[ $(<"$pidfile") == "$pid" ]] || { echo "Disk-cache daemon restarted" >&2; exit 1; }
[[ $(<"$file") == "$expected" ]] || { echo "Wrong restored tree output" >&2; exit 1; }
"""


def verify(workspace, name):
    tree = workspace / f"bazel-bin/{name}.tree"
    if len(list(tree.iterdir())) != FILES:
        raise SystemExit(f"Wrong file count in {tree}")
    for i in range(FILES):
        expected = i if name == "unique" else 0
        if (tree / str(i)).read_bytes() != f"{expected:04d}".encode():
            raise SystemExit(f"Incorrect contents in {tree}/{i}")


def disk_tree(args, work, startup, profile):
    bash = shutil.which("bash")
    if not bash or (
        not args.check_only
        and sys.platform == "darwin"
        and Path(bash).resolve() == Path("/bin/bash")
    ):
        sys.exit("Put an unprotected Bash first in PATH for profiling.")
    work = work.resolve()
    script = work / "disk-hit"
    script.write_text(HIT)
    tools = work / "tools"
    tools.mkdir()
    (tools / "MODULE.bazel").write_text('module(name = "bazel_tools")\n')
    policy = work / "offline"
    policy.write_text("block *\n")
    common = [s for s in startup if not str(s).startswith("--output_base=")]
    cases = []
    trees = []
    with ExitStack() as daemons:
        for mode in ("enabled", "disabled"):
            root = work / mode
            workspace = root / "workspace"
            workspace.mkdir(parents=True)
            (workspace / "MODULE.bazel").write_text('module(name = "disk_tree")\n')
            (workspace / "tree.bzl").write_text(RULE)
            (workspace / "BUILD.bazel").write_text(
                'load(":tree.bzl", "tree")\n'
                'platform(name = "platform")\n'
                f'tree(name = "repeated", count = {FILES})\n'
                f'tree(name = "unique", count = {FILES}, unique = True)\n'
            )
            output = root / "output"
            start = [*common, f"--output_base={output}", "--max_idle_secs=600"]
            enabled = "true" if mode == "enabled" else "false"
            start.append(
                f"--host_jvm_args=-Dtrufflestar.diskCache.deduplicate={enabled}"
            )
            daemons.callback(
                subprocess.run,
                [*start, "shutdown"],
                cwd=workspace,
                check=True,
                timeout=120,
            )
            build = [
                *start,
                "build",
                "--jobs=2",
                "--spawn_strategy=local",
                f"--disk_cache={root / 'cache'}",
                "--noremote_cache_async",
                "--remote_download_outputs=all",
                "--lockfile_mode=off",
                "--repository_disable_download",
                f"--downloader_config={policy}",
                f"--override_repository=bazel_tools={tools}",
                "--incompatible_autoload_externally=",
                "--host_platform=//:platform",
                "--platforms=//:platform",
                "--noshow_progress",
            ]
            subprocess.run(
                [*build, "//:repeated", "//:unique"],
                cwd=workspace,
                check=True,
                timeout=120,
            )
            pidfile = output / "server/server.pid.txt"
            pid = pidfile.read_text().strip()
            if not pid.isdecimal():
                sys.exit("Missing disk-cache daemon PID")
            for name in ("repeated", "unique"):
                last = FILES - 1
                command = [
                    bash,
                    str(script),
                    str(workspace),
                    name,
                    str(last),
                    f"{last:04d}" if name == "unique" else "0000",
                    str(pidfile),
                    pid,
                    *build,
                    f"//:{name}",
                ]
                for _ in range(2):
                    subprocess.run(command, cwd=work, check=True, timeout=120)
                    verify(workspace, name)
                trees.append((workspace, name))
                cases.append((f"disk cache / {name} / {mode}", command))
        profile(args, work, work, cases)
        for workspace, name in trees:
            verify(workspace, name)
