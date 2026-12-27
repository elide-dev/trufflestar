# Use Banda in Tern

Banda's Bazel 9.4.0 Preview 7 launcher can hand an interactive command to the [bazel-tern plugin](https://github.com/sgammon/bazel-tern). The plugin displays Bazel events in Tern and invokes the same Banda executable with the original arguments. You can keep stock Bazel on PATH.

## Set up once

Install Tern and Node.js 22 or newer. In the [VS Code extension](../../../editors/vscode), run **TruffleStar: Set Up Bazel in Tern**. If the plugin is missing, the extension offers to install it. It checks the SHA-256 of the [v0.5.0 release](https://github.com/sgammon/bazel-tern/releases/tag/v0.5.0) before extraction, then runs `tern plugin install`. It leaves existing and linked copies alone.

For manual setup, run `banda tern` to get the release URL, checksum and installation commands. Check the plugin with `tern plugin list`. Open a **new zsh tab** in Tern for the plugin's shell setup.

## Run a command

```sh
banda tern status
banda tern build //...
banda tern test //lib:all
banda tern run //app:main -- --help
banda tern query 'deps(//app:main)'
banda tern cquery //app:main
```

Put `tern` immediately after the executable. The wrapper recognizes the five commands above. Use the normal Banda CLI for startup flags or other commands. There are no changes to your shell startup files or Bazel configuration.

In an interactive Unix terminal, the launcher looks up the plugin entry point from the Tern-provided `TERN_BAZEL_ROOT` and runs it using Node.js. Only use a trusted plugin and PATH. With input or output redirected, `TERN_TSP=0`, or on Windows, the launcher passes the command straight through. An interactive shell without the plugin environment gets a short setup message and ordinary output. If that variable points to a broken installation, start a new Tern tab or use the plain CLI.

`integration/native/tern/check-tern /absolute/path/to/banda` uses a private pseudo-terminal to test argument forwarding, exit status, fallback and failure behavior without installing a plugin.
