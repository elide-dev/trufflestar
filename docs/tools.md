# Tools

[README](../README.md) · [How it works](how-it-works.md) · [Standalone and embedding](standalone.md)

## VS Code

Download [TruffleStar 0.1.2 for VS Code](https://github.com/elide-dev/trufflestar/releases/download/v9.4.0-trufflestar.11/trufflestar-0.1.2.vsix) and run `code --install-extension trufflestar-0.1.2.vsix` from the download directory. Use VS Code 1.102+ and Java 25+ on the extension host. The [extension](../editors/vscode) bundles the language server and standalone debugger. Both work without Bazel.

1. Open the TruffleStar checkout as a trusted folder. Set a breakpoint on `if not docs:` in [catalog.bzl](../examples/macros/catalog.bzl).
2. Switch to [examples/catalog/BUILD.bazel](../examples/catalog/BUILD.bazel) and choose **TruffleStar: Debug Current File**. Inspect `paths` and `docs`, then step back to the BUILD caller.
3. With [Banda installed](../README.md#quick-start), choose [**Debug Build with Banda**](../editors/vscode#debug-a-banda-build) and enter `//examples/catalog:manual` to stop in the same macro during a real build.

![VS Code paused inside doc_group with three input paths, two filtered documents and the BUILD caller in the stack](../editors/vscode/media/debug-macro.png)

Use **TruffleStar: Check Workspace** to verify Java, Banda and the Bazel version pin. Follow `load()` aliases, complete target labels and run individual tests from the Testing view. The extension uses a dedicated Bazel event stream to show build diagnostics in Problems when available.

## Language server

Build the optional JVM language server once, then configure your editor to launch the absolute path printed below with the argument `--stdio`. Keep the Bazel runfiles beside the launcher. Use the `starlark` language ID for `BUILD`, `BUILD.bazel`, `MODULE.bazel`, `*.bzl` and `*.star` buffers.

```sh
bazel --nohome_rc build --config=local //:trufflestar_lsp
printf '%s\n' "$PWD/bazel-bin/trufflestar_lsp"
```

The server uses the TruffleStar parser on the text in your editor. It reports syntax errors, suggests names in scope and built-ins, displays signatures and docstrings on hover, lists symbols and jumps to definitions in the same document. A loaded name points to its local import. The server never executes the buffer, resolves external modules or runs Bazel. Use [Banda’s MCP tools](#bazel-mcp) for queries against a real workspace.

The [LSP 3.17](https://microsoft.github.io/language-server-protocol/specifications/lsp/3.17/specification/) endpoint uses UTF-8 messages with byte-counted `Content-Length` framing, full-document changes and UTF-16 positions. It accepts 64 open buffers, up to 1,048,576 UTF-16 code units each and 8 MiB per message. The next full edit can recover from syntax errors or an oversized document. Run `bazel test --config=local //:editor_test //:lsp_test` to check the parser integration and transport.

## `bazel mcp`

With Banda, `bazel mcp` exposes **15 tools over stdio** and shares the CLI daemon when startup options match. **Use only trusted clients and workspaces.** Tool calls can run programs, access the network and write files with your account’s permissions.

In VS Code, choose **TruffleStar: Toggle Banda MCP for This Folder**. For other clients, set the working directory to the workspace root and use the absolute path to your executable or version manager shim. Clients that accept `mcpServers` can use this configuration.

```json
{
  "mcpServers": {
    "banda": { "command": "/absolute/path/to/bazel", "args": ["mcp"] }
  }
}
```

Call `bazel_query` with `{"args":["deps(//examples/catalog:manual)"]}` to inspect the catalog’s dependencies. Use `bazel_cquery` for configured targets, `bazel_aquery` for actions, and `bazel_build`, `bazel_test` or `bazel_coverage` to run work. The [full tool list](../integration/native/mcp#choose-a-tool) covers modules, fetching, vendoring, flags and server information. Results include stdout, stderr, exit status and a truncation flag.

## Tern

With Node.js 22+ and the [Bazel plugin](../integration/native/tern#set-up-once) installed, open a new zsh tab in Tern. The same `bazel query` shows a table and `bazel build` opens a live dashboard. Tests, coverage and the build phase of `run` also work. Pipes and redirects keep ordinary output. Use `TERN_TSP=0 bazel build //...` for plain terminal output.

## GitHub Actions

Add the [Banda setup step](https://github.com/elide-dev/banda#github-actions) before your first Bazel command.

```yaml
- uses: elide-dev/banda@4c8f26d9f50b3f1d26b29d9722344140730e6b24 # v9.4.0-trufflestar.11
- run: bazel --version
```
