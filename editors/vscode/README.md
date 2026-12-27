# TruffleStar for VS Code

Edit Starlark and debug macros from a BUILD file. Get syntax errors as you type, jump to declarations, inspect function signatures and docstrings, and complete names in scope. Set a breakpoint in a loaded `.bzl` file and step from a macro back to its BUILD caller.

## Install

Use VS Code 1.102 or newer with Java 25+ on the machine running the extension host. Download the `trufflestar-vsix` artifact from a successful [Compatibility run](https://github.com/elide-dev/trufflestar/actions/workflows/verify.yml), unpack it and choose **Extensions: Install from VSIX**. Alternatively, [build the package](#build-and-test) locally.

```sh
code --install-extension dist/trufflestar.vsix
```

Open a trusted local folder or a folder in a remote extension host. The VSIX contains both servers. Editing and debugging need no Bazel executable, project build or TruffleStar checkout. Java is resolved from `trufflestar.javaHome`, `JAVA_HOME`, PATH or the macOS JDK registry. Set `trufflestar.javaHome` to the directory containing `bin/java` if needed.

Run **TruffleStar: Set Up Editor and Build Tools** from the Command Palette to see the available actions.

## Debug a macro

1. Open the TruffleStar repository as the workspace. Set a breakpoint inside the function in [examples/macros/catalog.bzl](https://github.com/elide-dev/trufflestar/blob/main/examples/macros/catalog.bzl).
2. Open [examples/catalog/BUILD.bazel](https://github.com/elide-dev/trufflestar/blob/main/examples/catalog/BUILD.bazel) and click the debug icon in the editor title, or press F5 and select **TruffleStar**.
3. Inspect **Call Stack** and **Variables**. Use Step Over, Step Into, Step Out, Continue or Stop. A pending breakpoint becomes verified when its statement loads.

For repeatable sessions, use this configuration in `.vscode/launch.json`. Set `program` to the BUILD file when you want to follow a macro call. Launching a `.bzl` by itself evaluates its top level.

```json
{
  "version": "0.2.0",
  "configurations": [
    {
      "name": "Debug catalog",
      "type": "trufflestar",
      "request": "launch",
      "cwd": "${workspaceFolder}",
      "program": "${workspaceFolder}/examples/catalog/BUILD.bazel",
      "stopOnEntry": true
    }
  ]
}
```

The debugger runs **standalone TruffleStar** over stdio, one guest thread per launch. It supports `BUILD`, `BUILD.bazel`, `.star` and `.bzl`. Save changes first. The working directory is the root for workspace-relative loads. Use the [standalone language limits](https://github.com/elide-dev/trufflestar#limits) when choosing a fixture. Bazel-specific repository rules, arbitrary native rules and full build analysis need Bazel. Locals are read-only, collection previews show sizes, and breakpoints are unconditional. Debug Console reports guest failures. There is no arbitrary expression evaluation or attach to a live build server.

The language server works on open buffers without evaluating code. Definitions resolve in the current document, including the local bindings of `load` statements. Diagnostics cover syntax. Run **TruffleStar: Restart Language Server** for recovery and check the TruffleStar output channel. Set `trufflestar.languageServer.enabled` to false if another extension owns your Starlark language service.

## Connect Banda

Install [Banda](https://github.com/elide-dev/banda) separately. **Banda can be installed as `bazel` or `bazel.exe`.** If `bazel --version` reports a version such as `bazel 9.4.0-trufflestar.7` in your workspace, try **TruffleStar: Build Target with Banda**. Bazelisk and mise shims work when the VS Code extension host can find them.

The extension checks the following in order.

1. An absolute `trufflestar.bandaPath` setting.
2. The executable chosen with **TruffleStar: Select Banda Executable**, stored locally for that workspace folder.
3. The official Bazel extension's `bazel.executable`, then `bazel` and `banda` on the extension host's PATH. Windows adds `.exe` when needed.

An explicit selection takes priority even if it stops working. During automatic discovery, stock Bazel and broken shims are skipped. Only absolute PATH directories are searched. Automatic discovery skips executables inside open workspaces. To use a trusted workspace executable, select it explicitly. Shell aliases and functions are unavailable to the extension. Select their underlying executable instead.

Invoking a Banda command checks `--version` in the trusted workspace so version managers see the project's settings. This can run a workspace wrapper or install a pinned tool version. Opening a folder or listing MCP servers does not probe Bazel. MCP approval stays with the chosen absolute path, which is checked again when VS Code resolves the server.

- **Build Target with Banda** and **Test Target with Banda** prompt for one target or pattern and run a VS Code task in the active workspace folder.
- **Use Banda with the Bazel Extension** opens the official [Bazel extension](https://marketplace.visualstudio.com/items?itemName=BazelBuild.vscode-bazel) if missing. Once installed, the command offers to set `bazel.executable` in the folder's settings. Review that local path before committing settings. In a single folder you can also turn off Bazel's built-in navigation to prevent duplicate completions. To undo, remove the changed settings or restore their previous values. Other Bazel and Buildifier settings are preserved.
- **Toggle Banda MCP for This Folder** registers or removes a workspace-scoped [Banda MCP server](https://github.com/elide-dev/trufflestar/tree/main/integration/native/mcp) in VS Code. Use **MCP: List Servers** to start or stop it. This requires a Preview 7 development executable supporting `bazel mcp` or `banda mcp`. Grant access only to trusted callers. Builds and tests can run code, access the network and write files. Stop a running server before changing the binary.
- **Set Up Bazel in Tern** checks for an existing [bazel-tern](https://github.com/sgammon/bazel-tern) installation. When started inside Tern, the extension offers setup once per workspace. With approval it verifies the pinned plugin archive and installs via the Tern CLI. Existing installations remain in place. Set `trufflestar.tern.offerSetup` to false to suppress the prompt.
- **Build Target in Tern** opens a new Tern tab with the plugin and the selected Banda executable. Use Node.js 22+ and a running local Tern. In a new Tern zsh tab with the plugin, Preview 7 automatically shows a [dashboard](https://github.com/elide-dev/trufflestar/tree/main/integration/native/tern) for commands like `bazel build //...`. Set `TERN_TSP=0` for plain output.

## Build and test

From the repository root, with Bazelisk installed as `bazel` and Node.js 22+ available, run the following commands.

```sh
cd editors/vscode
npm ci --ignore-scripts
npm run package
npm run test:host
```

The package command checks TypeScript, builds the combined Java server JAR with Bazel, bundles the extension and third-party notices, runs tests and writes `dist/trufflestar.vsix` at the repository root. The optional host test uses an isolated VS Code profile and temporary Bazel workspace. Set `VSCODE_EXECUTABLE` to the desktop executable if needed. Set `VSCODE_BAZEL_EXTENSION` to the installed Bazel extension directory to test both together. The repository's `tools/verify` also runs the JVM protocol suites.

Original work is available under Apache-2.0 or MIT. The extension includes `out/ThirdPartyNotices.txt` for bundled libraries.
