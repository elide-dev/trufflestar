<p align="center">
  <img src="docs/trufflestar-masthead.png" width="100%" alt="TruffleStar, Starlark on Truffle: a lark drawn as a constellation flies over a volcanic island and a moonlit bay">
</p>

<h1 align="center">TruffleStar</h1>

<p align="center">
  <strong>Starlark on GraalVM Truffle.</strong> An evaluator for BUILD files, macros and rules.<br>
  It runs inside Bazel, from a terminal, in VS Code and in your own Java application.
</p>

<p align="center">
  <a href="https://github.com/elide-dev/trufflestar/releases/tag/v9.4.0-trufflestar.11"><img src="https://img.shields.io/badge/release-Preview%2011-2ea44f" alt="Release Preview 11"></a>
  <a href="https://github.com/elide-dev/trufflestar/actions/workflows/verify.yml"><img src="https://github.com/elide-dev/trufflestar/actions/workflows/verify.yml/badge.svg?branch=main" alt="Compatibility checks"></a>
  <a href="https://github.com/bazelbuild/bazel/releases/tag/9.4.0"><img src="https://img.shields.io/badge/Bazel-9.4.0-43a047?logo=bazel&logoColor=white" alt="Bazel 9.4.0"></a>
  <a href="docs/tools.md#vs-code"><img src="https://img.shields.io/badge/VS%20Code-0.1.2-007acc" alt="VS Code extension 0.1.2"></a>
  <a href="#license"><img src="https://img.shields.io/badge/license-Apache--2.0%20OR%20MIT-blue" alt="License Apache-2.0 or MIT"></a>
</p>

<p align="center">
  <a href="#quick-start">Quick start</a> ·
  <a href="#performance">Results</a> ·
  <a href="#how-trufflestar-runs-starlark">How it works</a> ·
  <a href="#use-trufflestar-in-an-editor">Tools</a> ·
  <a href="docs/standalone.md">Standalone and embedding</a> ·
  <a href="CHANGELOG.md">Changelog</a>
</p>

## <a id="quick-start"></a><a id="run-it-in-bazel"></a><a id="try-it-inside-bazel"></a>⚡ Quick start

**Inside Bazel.** [Banda](https://github.com/elide-dev/banda) is a native build of Bazel 9.4.0 that runs all of its Starlark on TruffleStar. Install `bazel` for your account on macOS or Linux.

```sh
curl -fsSL https://raw.githubusercontent.com/elide-dev/banda/main/install.sh | bash
~/.local/bin/bazel --version   # bazel 9.4.0-trufflestar.11
```

<a id="bazelisk"></a>Or pin it for a whole project. Keep `.bazelversion` at `9.4.0` and add two keys to `.bazeliskrc`.

```ini
BAZELISK_HOME=~/.cache/bazelisk-banda/trufflestar.11
BAZELISK_FORMAT_URL=https://github.com/elide-dev/banda/releases/download/v%v-trufflestar.11/bazel-%v-trufflestar-native-%o-%m
```

Then watch TruffleStar run your macros. The trace names each file and function, such as `hello.bzl%hello`, and the startup flag starts a new server.

```sh
bazel --host_jvm_args=-Dtrufflestar.trace=true query //:all
```

<a id="run-standalone"></a>**On its own.** With [Bazelisk](https://github.com/bazelbuild/bazelisk) as `bazel`, evaluate the [catalog example](examples/catalog/BUILD.bazel). It follows two `load()` calls and a `glob`, then prints four filegroups.

```sh
git clone --depth 1 --branch v9.4.0-trufflestar.11 https://github.com/elide-dev/trufflestar.git
cd trufflestar
bazel --nohome_rc run --config=local //:trufflestar -- --package . examples/catalog
```

More ways to run it are in the [standalone guide](docs/standalone.md) and Banda’s [install options](https://github.com/elide-dev/banda#install-preview-11).

## <a id="performance"></a><a id="compare-builds"></a>📊 Results

<picture>
  <source media="(max-width: 600px) and (prefers-color-scheme: dark)" srcset="docs/charts/hot-rss-narrow-dark.svg">
  <source media="(max-width: 600px)" srcset="docs/charts/hot-rss-narrow-light.svg">
  <source media="(prefers-color-scheme: dark)" srcset="docs/charts/hot-rss-dark.svg">
  <img src="docs/charts/hot-rss-light.svg" width="960" alt="With both Bazel servers limited to a 512 MiB heap, median hot RSS for the whole server was 124.3 MiB with Banda compact and 456.5 MiB with Bazel 9.4.0, 72.8% lower, across three paired runs of the TruffleCEL edit loop on macOS ARM64.">
</picture>

We tested the Preview 11 settings on optimized Preview 10 binaries with compact Shenandoah enabled for Banda. Both servers ran with `--host_jvm_args=-Xmx512m`. The chart shows resident memory for the whole Bazel server, where TruffleStar is one of several changes in Banda. It does not measure the evaluator alone. [Samples](docs/charts/heap-512.json) · [Method](https://github.com/elide-dev/banda/tree/v9.4.0-trufflestar.11/benchmarks/preview-11)

<a id="how-fast-is-an-edit"></a><a id="standalone-evaluator"></a>Separate runs on an Apple M5 Max, with stock Bazel defaults and Banda capped at 512 MiB.

| Measurement | Result | Compared with |
| --- | --- | --- |
| [Rebuild after a BUILD edit](https://github.com/elide-dev/banda/blob/main/benchmarks/preview-11/mac/edits.json), whole `bazel` command | **18.42 ms** with Banda | 44.65 ms with Bazel 9.4.0 |
| Rebuild after an edit to a loaded `.bzl` file | **18.41 ms** with Banda | 45.31 ms with Bazel 9.4.0 |
| [Standalone CLI launch](integration/native/results/release.md#standalone-cli) on the catalog example | **11.2 ms** as a profile-guided native image | 187.2 ms on the JVM |
| [Standalone profiling driver](integration/native/results/instructions/launcher.md#standalone-trufflestar) on list comprehensions | **37.6% less time** at `322b847` | Revision `f0201e9` |

<details>
<summary><a id="what-the-numbers-do-not-show"></a>What the numbers leave out</summary>
<br>

- The Bazel rows time or weigh the whole server. They cannot separate the evaluator from the rest of Banda.
- An unchanged build can skip Starlark entirely, because Skyframe reuses a package whose inputs did not change.
- The CLI row measures a process launch. It does not predict throughput in a long-running Java host.
- The edit timings and the heap limit comparison come from different runs. Compare within a row.

</details>

## <a id="how-trufflestar-runs-starlark"></a><a id="how-banda-runs-starlark"></a>🔩 How it works

<picture>
  <source media="(max-width: 600px) and (prefers-color-scheme: dark)" srcset="docs/charts/stages-narrow-dark.svg">
  <source media="(max-width: 600px)" srcset="docs/charts/stages-narrow-light.svg">
  <source media="(prefers-color-scheme: dark)" srcset="docs/charts/stages-dark.svg">
  <img src="docs/charts/stages-light.svg" width="960" alt="Inside Bazel, Bazel parses and resolves the program, TruffleStar runs every function body as Truffle nodes, and Bazel supplies labels, providers and depsets. Standalone, TruffleStar also parses the program and a package host supplies load, glob and filegroup.">
</picture>

A Starlark program becomes a tree of Truffle nodes. Inside Bazel those nodes read Bazel’s own frames and values, so providers, labels, depsets and `select()` behave as they do in stock Bazel. The [entry patch](integration/bazel/resolved.patch) to Bazel is 30 lines.

<a id="why-it-is-fast"></a><a id="what-ships-in-banda"></a><a id="why-build-on-bazel"></a><a id="build-banda-from-source"></a>[Design and entry points](docs/how-it-works.md) · [What ships in Banda](docs/how-it-works.md#what-ships-in-banda) · [Build Banda from source](docs/how-it-works.md#build-banda-from-source) · [How Bazel runs natively](docs/native-bazel.md)

## <a id="use-trufflestar-in-an-editor"></a><a id="connect-an-mcp-client"></a>🧰 Tools

- **VS Code** sets breakpoints in BUILD files and macros, on one file or during a real build. [Install the extension](docs/tools.md#vs-code)
- <a id="use-the-language-server-directly"></a>**Language server** reports syntax errors and offers completion, hover and go to definition in any LSP editor. [Set it up](docs/tools.md#language-server)
- **`bazel mcp`** serves 15 Bazel tools to coding agents over stdio. [Connect a client](docs/tools.md#bazel-mcp)
- <a id="use-tern"></a>**Tern** shows a live dashboard for `bazel build` and `bazel test`. [Enable it](docs/tools.md#tern)

![VS Code paused inside doc_group with three input paths, two filtered documents and the BUILD caller in the stack](editors/vscode/media/debug-macro.png)

## <a id="embed-the-engine"></a><a id="examples-and-samples"></a>📦 Embed it

Depend on `@trufflestar//:starlark` from a Java target and call `StarlarkEngine.execute(file, source, host)`. Your host declares the names a program can call.

```starlark
bazel_dep(name = "trufflestar")
local_path_override(module_name = "trufflestar", path = "/absolute/path/to/trufflestar")
```

<a id="native-image-and-shenandoah"></a>[Embedding](docs/standalone.md#embed-the-engine) · [CLI modes](docs/standalone.md#run-the-cli) · [Native Image builds](docs/standalone.md#native-image) · [Examples](docs/standalone.md#examples)

## <a id="limits"></a><a id="compatibility-checks"></a>🚧 Status

TruffleStar is an experimental preview. Inside Bazel it is checked against stock Bazel 9.4.0 on [query output, lockfiles, actions and error stacks](integration/bazel/check-workspace). That does not establish compatibility with every workspace. The standalone CLI and file debugger use a separate parser with [partial language support](docs/standalone.md#limits).

<a id="buildbuddy"></a>[Compatibility ledger](LEDGER.md) · [Checks you can run](docs/standalone.md#compatibility-checks) · [Verification guide](tools/VERIFY.md) · [Remote builds with BuildBuddy](tools/VERIFY.md#buildbuddy) · [Open an issue](https://github.com/elide-dev/trufflestar/issues)

## License

[Apache-2.0](LICENSE-APACHE) or [MIT](LICENSE-MIT) for original work · [Third-party notices](THIRD_PARTY.md) · [Contributing](CONTRIBUTING.md)

TruffleStar is open source and supported by the [Elide](https://elide.dev) team.
