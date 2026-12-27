# Use Banda in Tern

Run your usual Banda command in an interactive Tern pane. The Bazel 9.4.0 Preview 7 launcher selects the [Bazel dashboard](https://github.com/sgammon/bazel-tern) automatically. You can keep stock Bazel on PATH.

```sh
banda build //...
banda test //lib:all
banda coverage //lib:all
banda run //app:main -- --help
banda query 'deps(//app:main)'
banda --batch cquery //app:main
```

Use `TERN_TSP=0 banda build //...` to get ordinary terminal output for one command.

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

Banda checks for `TERM_PROGRAM=tern` or, if no terminal program is set, a Tern pane ID in `TERN_PANE`. The plugin renders the surface and invokes the same Banda executable. Bazel startup flags work before the command, and arguments after `--` pass through unchanged.

The dashboard supports builds, tests, coverage and the build phase of `run`. Queries display a table for the default output, `label`, `label_kind` and, for `query` only, `package`. Specify other formats on the command line or set `TERN_TSP=0` if your rc file selects a custom format.

Banda keeps ordinary output for pipes, redirected streams, file or NUL-delimited query output, MCP and other unsupported commands. It also stays on the normal CLI outside Tern, on Windows, or if it cannot find Node or the dispatcher.

## Verify a local build

`check-tern` exercises dispatch, recursion prevention, argument forwarding and fallback in a private pseudo-terminal. It needs only Python and a POSIX host. The optional `check-surface` also needs Node and the official v0.5.0 plugin. It answers the Tern handshake in a private terminal, runs an offline query and build, and checks the results table, build target and completion status.

```sh
integration/native/tern/check-tern /absolute/path/to/banda
integration/native/tern/check-surface /absolute/path/to/banda "$TERN_BAZEL_ROOT"
```
