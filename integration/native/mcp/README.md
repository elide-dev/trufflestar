# Use Banda as a local MCP server

With a [Preview 7 development build](../../../README.md#build-banda-from-source) of Banda for Bazel 9.4.0, run `bazel mcp` in your workspace. Check that `bazel --version` reports `bazel 9.4.0-trufflestar.7`. If you installed the same build as `banda`, run `banda mcp`. Both names expose the same tools. The native launcher keeps one gRPC channel open to the normal Bazel server. Each tool call gets a new command, with Bazel's usual filesystem checks, action cache and command lock. A CLI can use that same daemon between calls.

**Grant this access only to a trusted client in a trusted workspace.** Tool calls run with your account's permissions. Bazel arguments, rc files, repository rules, builds and tests can read and write files, access the network and execute programs. Review tool approvals and consider a separate account or container for isolation. This command opens no MCP network listener.

## Connect a client

Set your host's working directory to the workspace root. A host that uses `mcpServers` can use a configuration like this, with the absolute path to your executable. For a version manager, use its `bazel` shim and keep the workspace working directory so it selects the same build as the CLI. Shell functions and aliases are unavailable to a stdio host.

```json
{
  "mcpServers": {
    "banda": {
      "command": "/absolute/path/to/bazel",
      "args": ["mcp"]
    }
  }
}
```

Place startup flags before `mcp`, for example `["--output_base=/absolute/path/to/output", "mcp"]`. Match the CLI's startup options to share its daemon. Batch mode is unsupported. The launcher snapshots the directory, environment and rc options once. Restart it after changing them, switching workspaces or restarting the daemon. Edits to BUILD and Starlark files are visible to subsequent commands.

The client and server use [MCP stdio](https://modelcontextprotocol.io/specification/2025-11-25/basic/transports). Send one JSON-RPC object per UTF-8 line. Transport diagnostics go to stderr. The server supports protocol `2025-11-25` and accepts `2025-06-18`, `2025-03-26` and `2024-11-05`. A minimal exchange looks like this. In a client, wait for the initialize result before sending the initialized notification.

```jsonl
{"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2025-11-25","capabilities":{},"clientInfo":{"name":"example","version":"1"}}}
{"jsonrpc":"2.0","method":"notifications/initialized"}
{"jsonrpc":"2.0","id":2,"method":"tools/list"}
{"jsonrpc":"2.0","id":3,"method":"tools/call","params":{"name":"bazel_query","arguments":{"args":["kind(\"filegroup\", //examples/catalog:*)"]}}}
```

## Choose a tool

[Tool calls](https://modelcontextprotocol.io/specification/2025-11-25/server/tools) take an optional `args` array of strings in CLI order, excluding the executable, startup flags and command name. Pass a query expression as one string. There is no shell quoting or expansion.

| Task | Tools |
| --- | --- |
| Inspect the environment | `bazel_info`, `bazel_version`, `bazel_help`, `bazel_license` |
| Explore targets and actions | `bazel_query`, `bazel_cquery`, `bazel_aquery`, `bazel_print_action` |
| Build and test | `bazel_build`, `bazel_test`, `bazel_coverage` |
| Manage dependencies | `bazel_mod`, `bazel_fetch`, `bazel_vendor` |
| Check command flags | `bazel_canonicalize-flags` |

The allowlist omits `run`, `mobile-install`, `dump`, `clean` and `shutdown`. Use the CLI for those. Banda rejects unknown tools and client-side execution requests. A tool returns text plus `structuredContent` with `stdout`, `stderr`, `exitCode` and `truncated`. A failed Bazel command sets `isError`. Invalid requests and daemon disconnects return JSON-RPC errors. There is no automatic replay.

- Each request line may be up to 1 MiB. Request IDs can be strings or safe integer values.
- Each output stream retains the first 128 KiB as text. The client drains the remaining stream to get the final status. Use a file output flag for binary or large results.
- One command runs at a time. Up to eight more can wait. A `ping` can be answered while a command runs.
- Send `notifications/cancelled` with `params.requestId` to remove a queued call or request cancellation of the active RPC. Cancellation cannot undo side effects.
- Close stdin to finish accepted commands and exit the launcher. The Bazel server follows its normal idle timeout.

## Verify and profile

Run from the TruffleStar checkout with the path to the compiled executable. Use a fresh output directory per run. The check uses a temporary offline workspace and also exercises edits, command errors, output limits and connections through both the `bazel` and `banda` executable names.

```sh
bin="$PWD/dist/bazel-native"
integration/native/check-mcp "$bin"
integration/native/mcp/bench "$bin" --output dist/mcp-forward
integration/native/mcp/bench "$bin" --output dist/mcp-reverse --reverse
# macOS only
integration/native/mcp/bench "$bin" --output dist/mcp-counts --counts 10
```

The first two benchmark commands use CodSpeed walltime with profiling enabled and uploads disabled. Each creates a temporary workspace and one warm daemon. Each timed sample launches a Python driver, then either 20 clients or one MCP session with 20 serial requests. The driver checks returned labels, targets and server identity. The MCP time includes startup, initialization, JSON and EOF. Each case warms for one second and samples for three to four seconds. Per-call numbers divide the median sample time by 20.

The counter mode uses separate alternating pairs. Each row totals 20 calls. Darwin task instructions include the Banda clients and existing server, including its background work. They exclude the Python driver and any external workers. RSS is the server's resident size at the end of the sample. A persistent MCP client also consumes memory.

## Preview 7 results on Apple silicon

The [two CodSpeed runs and ten counter pairs](../results/instructions/mcp.json) used an Apple M5 Max running macOS ARM64, CodSpeed 5.8.3 and the same optimized Banda binary on both sides. The launcher was built at [`3bdfc6a`](https://github.com/elide-dev/trufflestar/commit/3bdfc6a) with Elide LLVM and ThinLTO. All 329 embedded files, including the PGO server, matched the prior optimized package by SHA-256. The second run reversed the order of the six cases.

| Warm command | CLI, ms/call | MCP, ms/call | Speedup by run | CLI → MCP, million instructions/call |
| --- | ---: | ---: | ---: | ---: |
| `info server_pid` | 21.77 / 20.65 | 5.25 / 5.13 | 4.15× / 4.03× | 112.75 → 31.99 |
| Query 16 filegroups | 22.80 / 22.14 | 6.75 / 6.83 | 3.38× / 3.24× | 143.89 → 63.46 |
| Rebuild one unchanged filegroup | 29.66 / 26.32 | 10.41 / 11.15 | 2.85× / 2.36× | 217.54 → 130.68 |

The time columns give the forward and reverse runs in order. The instruction column takes the median of combined client and server instructions per 20-command sample, then divides by 20. For the build, the client alone dropped from 74.85 million to 6.23 million instructions per call. The CodSpeed profiles cover the driver and launchers. The daemon was already running, so the separate process counters measure its work.

Median daemon RSS was about 203 MiB in both modes. The MCP process held another 14.5–14.7 MiB RSS between the last response and EOF. A one-shot client exits. RSS can include shared pages. The benefit here comes from reusing the connection on frequent, short calls. These cases do not measure cold builds, compiler throughput or the time for an individual CLI command after the patch.
