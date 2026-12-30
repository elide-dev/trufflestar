# Use Banda in Tern

Run your usual `bazel` command in an interactive Tern pane. The [Bazel dashboard](https://github.com/sgammon/bazel-tern) appears automatically. These examples assume `bazel --version` reports `bazel 9.4.0-trufflestar.11` in the workspace. A direct installation, a symlink and Bazelisk selecting Banda all work. If you installed it as `banda`, use that name instead.

```sh
bazel build //...
bazel test //lib:all
bazel coverage //lib:all
bazel run //app:main -- --help
bazel query 'deps(//app:main)'
bazel --batch cquery //app:main
```

Use `TERN_TSP=0 bazel build //...` to get ordinary terminal output for one command.

## Set up once

Install Tern and put Node.js 22 or newer on PATH. In the [VS Code extension](../../../editors/vscode), run **TruffleStar: Set Up Bazel in Tern**. If the plugin is missing, the extension offers to install it. It verifies the [v0.5.0 release](https://github.com/sgammon/bazel-tern/releases/tag/v0.5.0) before extraction and leaves existing installations and linked copies alone.

For manual setup, check `tern plugin list` first. If the Bazel plugin is missing, run these commands in an empty directory.

```sh
curl -fLO https://github.com/sgammon/bazel-tern/releases/download/v0.5.0/bazel-tern-plugin.tar.gz
echo '04a4e3f931e83c57c3253572c67844c6b7b386784e338620d2f489837f97b9d8  bazel-tern-plugin.tar.gz' | shasum -a 256 -c - &&
  tar -xzf bazel-tern-plugin.tar.gz &&
  tern plugin install ./bazel
```

Open a **new zsh tab** in Tern. The plugin sets `TERN_BAZEL_ROOT` for that shell. If you use another shell, Banda can also find the standalone `tern-bazel` executable on PATH when the variable is unset. Use a trusted plugin and PATH. Banda never downloads a plugin at startup.

## When the dashboard appears

In zsh the plugin can wrap `bazel` itself. When it renders a dashboard, it pipes the child process's output and Banda skips its own dispatcher. Running `command bazel` bypasses the zsh function.

If Tern never answers the handshake, the v0.5.0 zsh wrapper hands `query` and `run` back to the interactive launcher. That can cause a second handshake before the command runs once with plain output. Set `TERN_TSP=0` to skip both probes.

For a direct invocation, Banda checks for `TERM_PROGRAM=tern` or, if no terminal program is set, a Tern pane ID in `TERN_PANE`. Banda gives the plugin the absolute path of the running executable, so a different `bazel` on PATH cannot take over. Bazel startup flags work before the command, and arguments after `--` pass through unchanged.

The dashboard supports builds, tests, coverage and the build phase of `run`. Queries display a table for the default output, `label`, `label_kind` and, for `query` only, `package`. Specify other formats on the command line or set `TERN_TSP=0` if your rc file selects a custom format.

Banda keeps ordinary output for pipes, redirected streams, file or NUL-delimited query output, MCP and other unsupported commands. The native launcher also stays on the normal CLI outside Tern, on Windows, or if it cannot find Node or the dispatcher. The plugin's zsh function itself needs Node. If Node is missing, `command bazel` still works.

## Verify a local build

`check-tern` exercises dispatch, recursion prevention, argument forwarding and fallback in a private pseudo-terminal. It needs only Python and a POSIX host. The optional `check-surface` also needs Node, zsh and the official v0.5.0 plugin. It runs an offline query and build twice, once through a `bazel` symlink on PATH and once through the plugin's zsh function. It checks for exactly one dispatcher and one successful surface per invocation, including the table rows and build target.

```sh
integration/native/tern/check-tern /absolute/path/to/bazel
integration/native/tern/check-surface /absolute/path/to/bazel "$TERN_BAZEL_ROOT"
integration/native/tern/check-surface /absolute/path/to/bazel "$TERN_BAZEL_ROOT" --bazelisk /absolute/path/to/bazelisk
```
