# TruffleStar for VS Code

Edit Starlark and debug macros from a BUILD file. Get syntax errors as you type, jump to declarations, inspect function signatures and docstrings, and complete names in scope. Set a breakpoint in a loaded `.bzl` file and step from a macro back to its BUILD caller.

## Install

Use VS Code 1.102 or newer with Java 25+ on the machine running the extension host. Download [trufflestar-0.1.2.vsix](https://github.com/elide-dev/trufflestar/releases/download/v9.4.0-trufflestar.11/trufflestar-0.1.2.vsix) and choose **Extensions: Install from VSIX** or install from the download directory with the command below. Alternatively, [build the package](#build-and-test) locally.

```sh
code --install-extension trufflestar-0.1.2.vsix
```

Open a trusted local folder or a folder in a remote extension host. The VSIX contains both servers. Editing and standalone debugging need no Bazel executable, project build or TruffleStar checkout. Debugging a build requires Banda. Java is resolved from `trufflestar.javaHome`, `JAVA_HOME`, PATH or the macOS JDK registry. Set `trufflestar.javaHome` to the directory containing `bin/java` if needed.

Click **★ TruffleStar** in the status bar while editing a Starlark file. Hover to check the language server, or click to choose an action for the current folder. The same menu is available from **TruffleStar: Set Up Editor and Build Tools** in the Command Palette.

Choose **Check Workspace…** to see the workspace root, the verified Banda path, how its Bazel base compares with `.bazelversion`, the Java runtime, and optional Bazel extension, MCP and Tern integrations. Select a row to open settings or start the corresponding setup flow. The check runs tool probes only when requested. It makes no settings changes by itself. Run a build to confirm project compatibility.

![TruffleStar actions for the current BUILD file and workspace](media/quick-pick.png)

## Navigate Starlark

Use **Go to Definition** on a `load()` path, an imported name or a reference to an alias. A local with the same name keeps its own definition. When the source is missing, an imported name can still take you to its local binding. Inside a label, type `:` to suggest literal targets from a BUILD file or follow a complete label to its declaration. Unsaved files take precedence.

The VS Code integration resolves `:name`, `//pkg:name`, `@repo//pkg:name` and `@@canonical//pkg:name` from local files and Bazel convenience links. External repositories must already be available. It checks exact names and the common `repo+` spelling for apparent repositories. It does not fetch dependencies, compute arbitrary repository mappings or expand macros. Cross-file lookup is capped at 1 MiB per source and 256 completion suggestions.

## Work with BUILD targets

Open a Bazel workspace root in VS Code. Use **Build**, **Test** or **Copy label** above a declaration in `BUILD` or `BUILD.bazel`. Build and Test save the file and launch a [Banda](#connect-banda) task for that exact label in its workspace folder. Copy label works without a Bazel installation.

![Inline Build, Test and Copy label actions above Java targets](media/build-actions.png)

The extension reads simple top-level calls with a literal `name` from the open buffer. Displaying the actions runs no queries. Test appears on `*_test` rules and `test_suite`. Macros can create different labels from the one they receive. For generated targets, computed names or target patterns, choose **Build Target…** or **Test Target…** from the status menu.

The default `trufflestar.targetCodeLens` value is `auto`. It defers to the official Bazel extension when that extension provides CodeLens. Use `always` to show both providers or `off` to hide TruffleStar’s inline actions.

### Run and rerun tests

Open **Testing** and expand the TruffleStar tree or refresh it to discover tests in the workspace. Run a test from its gutter icon, choose **Test: Run Test at Cursor**, or rerun the last selection. Discovery reads BUILD files without starting Bazel. Editing a declaration updates the tree. Set `trufflestar.testExplorer` to `false` to opt out.

**Run with Banda** saves the selected BUILD file and runs `test` once per selected label. Failure messages link to the declaration. Use the test output for the failing suite member or test log. Cancelling the run interrupts the current invocation and skips pending labels. Suite expansion happens inside Bazel.

### Read build diagnostics

**Build Target** and **Test Target** tasks, including those started from inline actions, read a private JSON Build Event Protocol stream as the command runs. The Problems panel shows up to 250 distinct source-located errors or warnings in the workspace per invocation. A new task clears that folder’s previous diagnostics. The terminal retains the full command output.

A user-specified `--build_event_json_file` can take precedence. The extension avoids reading or removing user event files. When the private stream is unavailable, the Problems panel may stay empty and Test Explorer uses the process exit status. Custom wrappers and nonstandard rc imports can affect which options Bazel selects.

## Debug a Banda build

Set a line breakpoint in a BUILD file or a macro it loads. Choose **TruffleStar: Debug Build with Banda** and enter the consuming target, such as `//app:catalog`. This runs a real `bazel build` with the verified Banda executable, your workspace configuration and Bazel’s experimental Starlark debugger. It asks Bazel to invalidate analysis for breakpoint files. Inspect paused workers, stack frames, locals and children, then step or continue. Stop interrupts the build. The official Bazel extension is optional.

For a saved launch, add this entry to the `configurations` array in `.vscode/launch.json`.

```json
{
  "name": "Debug catalog build",
  "type": "trufflestar-build",
  "request": "launch",
  "target": "//app:catalog"
}
```

The adapter connects to `127.0.0.1` on the extension host. **Older Banda builds can open the unauthenticated debug server on all interfaces.** Use a trusted machine and network. The extension asks for confirmation unless you explicitly set `allowNetworkDebugger` to `true` for that launch. This debugger covers Starlark evaluation during a build. It does not attach to an existing invocation or debug the resulting application.

## Debug a macro

1. Open the TruffleStar repository as the workspace. Set a breakpoint inside the function in [examples/macros/catalog.bzl](https://github.com/elide-dev/trufflestar/blob/main/examples/macros/catalog.bzl).
2. Open [examples/catalog/BUILD.bazel](https://github.com/elide-dev/trufflestar/blob/main/examples/catalog/BUILD.bazel) and click the debug icon in the editor title, or press F5 and select **TruffleStar**.
3. Inspect **Call Stack** and **Variables**. Use Step Over, Step Into, Step Out, Continue or Stop. A pending breakpoint becomes verified when its statement loads.

![The debugger stopped inside doc_group with locals and the BUILD caller visible](media/debug-macro.png)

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

For a typed `.bzl` file, set `"typeSyntax": true` in the launch configuration. This option also applies to modules loaded from a BUILD entry point. It enables experimental annotation syntax without type checking. The Debug Console shows guest `print` output. Standalone macros can use sets, structs, depsets, lambdas and nested functions.

The language server works on open buffers without evaluating code. The server resolves local bindings and reports syntax diagnostics. VS Code adds the [cross-file lookups](#navigate-starlark). Run **TruffleStar: Restart Language Server** for recovery and check the TruffleStar output channel. Set `trufflestar.languageServer.enabled` to false if another extension owns your Starlark language service.

## Connect Banda

Install [Banda](https://github.com/elide-dev/banda) separately. **Banda can be installed as `bazel` or `bazel.exe`.** If `bazel --version` reports a version such as `bazel 9.4.0-trufflestar.11` in your workspace, try **TruffleStar: Build Target with Banda**. Bazelisk and mise shims work when the VS Code extension host can find them.

The extension checks the following in order.

1. An absolute `trufflestar.bandaPath` setting.
2. The executable chosen with **TruffleStar: Select Banda Executable**, stored locally for that workspace folder.
3. The official Bazel extension's `bazel.executable`, then `bazel` and `banda` on the extension host's PATH. Windows adds `.exe` when needed.

An explicit selection takes priority even if it stops working. During automatic discovery, stock Bazel and broken shims are skipped. Only absolute PATH directories are searched. Automatic discovery skips executables inside open workspaces. To use a trusted workspace executable, select it explicitly. Shell aliases and functions are unavailable to the extension. Select their underlying executable instead.

Invoking a Banda command checks `--version` in the trusted workspace so version managers see the project's settings. This can run a workspace wrapper or install a pinned tool version. Opening a folder or listing MCP servers does not probe Bazel. MCP approval stays with the chosen absolute path, which is checked again when VS Code resolves the server.

- **Build Target with Banda** and **Test Target with Banda** prompt for one target or pattern and run a VS Code task in the active workspace folder.
- **Use Banda with the Bazel Extension** opens the official [Bazel extension](https://marketplace.visualstudio.com/items?itemName=BazelBuild.vscode-bazel) if missing. Once installed, the command offers to set `bazel.executable` in the folder's settings. Review that local path before committing settings. In a single folder choose **Use Banda and TruffleStar Language Support** to let TruffleStar handle navigation. With both providers active, Bazel can interpret a loaded symbol as a target and report a failed query. The shared setup sets `bazel.languageSupport.enable` to `false` and preserves Bazel’s CodeLens. To undo, remove the changed settings or restore their previous values. Other Bazel and Buildifier settings are preserved.
- **Toggle Banda MCP for This Folder** registers or removes a workspace-scoped [Banda MCP server](https://github.com/elide-dev/trufflestar/tree/main/integration/native/mcp) in VS Code. Use **MCP: List Servers** to start or stop it. This requires [Banda Preview 7 or newer](https://github.com/elide-dev/banda#install-preview-11) with `bazel mcp` or `banda mcp`. Grant access only to trusted callers. Builds and tests can run code, access the network and write files. Stop a running server before changing the binary.
- **Set Up Bazel in Tern** checks for an existing [bazel-tern](https://github.com/sgammon/bazel-tern) installation. When started inside Tern, the extension offers setup once per workspace. With approval it verifies the pinned plugin archive and installs via the Tern CLI. Existing installations remain in place. Set `trufflestar.tern.offerSetup` to false to suppress the prompt.
- **Build Target in Tern** opens a new Tern tab with the plugin and the selected Banda executable. Use Node.js 22+ and a running local Tern. In a new Tern zsh tab with the plugin, Banda automatically shows a [dashboard](https://github.com/elide-dev/trufflestar/tree/main/integration/native/tern) for commands like `bazel build //...`. Set `TERN_TSP=0` for plain output.

## Build and test

Use Bazelisk as `bazel`, Node.js 22+, a JDK 25 and [Elide 1.7.0-rc.4](https://github.com/elide-dev/elide/releases/tag/v1.7.0-rc.4) with the web component. From the repository root, run the following commands. Skip the first two lines if you already have this Elide release on your path.

```sh
tools/setup-elide-web dist/editor-elide
export PATH="$PWD/dist/editor-elide/bin:$PATH"
cd editors/vscode
elide install --ecosystems npm --frozen
elide run package
node scripts/test-host.mjs ../../dist/trufflestar.vsix
```

Elide installs the frozen npm graph and bundles both the extension and the test fixtures. Node runs the VS Code host tests against the packaged files. The package command checks TypeScript, builds the combined Java server JAR with Bazel, bundles the extension and third-party notices, runs tests and writes `dist/trufflestar.vsix` at the repository root. The host test extracts the VSIX into a temporary profile and verifies the loaded extension path. It checks live language features, recovery after disabling and re-enabling the server, breakpoints inside loaded files, stepping, locals, cancellation and a second debug session. It also checks cross-file definitions, label completion, inline actions and Test Explorer discovery. On POSIX hosts a test executable verifies task arguments, event diagnostics, exit codes and reruns.

- Omit the VSIX argument to test the local development bundle.
- Set `BANDA_TEST_BINARY` to an absolute native Banda path to also build an offline filegroup through CodeLens and check its build event.
- Set `BANDA_TEST_BUILD_DEBUG=1` with `BANDA_TEST_BINARY` to exercise a real build breakpoint, frames, locals and stepping. This starts the experimental network debugger without an interactive prompt. Use a trusted environment.
- Set `VSCODE_BAZEL_EXTENSION` to an installed Bazel extension directory to test both extensions together. With `BANDA_TEST_BINARY`, the temporary workspace configures the official extension to use that binary and TruffleStar to own language support.
- Set `VSCODE_EXECUTABLE` to the desktop executable when needed. On headless Linux, use `xvfb-run -a node scripts/test-host.mjs ../../dist/trufflestar.vsix`.

Compatibility CI packages the VSIX and runs the Linux desktop check on editor, server and build input changes. The repository's `tools/verify` also runs the JVM protocol suites.

The generated protocol types in `src/starlark_debugging_pb.ts` come from Bazel 9.4.0. To refresh them, install protoc 35.0 and place `protoc-gen-es` 2.17.0 on PATH. Run this from `editors/vscode` with `BAZEL_SOURCE` set to the pinned Bazel checkout.

```sh
protoc --proto_path="$BAZEL_SOURCE/src/main/java/com/google/devtools/build/lib/starlarkdebug/proto" \
  --es_out=src --es_opt=target=ts starlark_debugging.proto
```

Original work is available under Apache-2.0 or MIT. The extension includes `out/ThirdPartyNotices.txt` for bundled libraries.
