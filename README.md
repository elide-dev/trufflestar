# ![TruffleStar · Starlark on GraalVM Truffle](docs/trufflestar.svg)

**TruffleStar runs Starlark on GraalVM Truffle.** It interprets Starlark and JIT-compiles hot functions to machine code. In [Banda](https://github.com/elide-dev/banda), a native build of Bazel 9.4.0, [Bazel parses and resolves the program](integration/bazel#which-evaluator-runs) and TruffleStar runs each function on Bazel’s own values.

The [standalone CLI](#run-standalone) and [VS Code file debugger](#use-trufflestar-in-an-editor) use a separate parser with [partial language support](#limits).

## Run it in Bazel

On Apple silicon or Linux, install [Banda Preview 9](#try-it-inside-bazel) or [try it once with Bazelisk](#bazelisk).

**Install with [Rhun](https://github.com/elide-dev/banda#rhun)** to get `~/.local/bin/bazel`. The [script](https://github.com/elide-dev/banda/blob/main/install.sh) verifies the installer and can update your shell profile.

```sh
curl -fsSL https://raw.githubusercontent.com/elide-dev/banda/main/install.sh | bash
~/.local/bin/bazel --version
```

Expect `bazel 9.4.0-trufflestar.9`. The server needs no JVM. Build actions can still require a JDK.

<a id="bazelisk"></a>

**Or trace a macro with [Bazelisk](https://github.com/bazelbuild/bazelisk)** in a trusted Bazel 9.4.0 workspace. Use `bazel` if that’s your launcher and replace `//:all` with a package such as `//app:all` if needed. On Linux this selects glibc.

```sh
USE_BAZEL_VERSION=9.4.0 \
BAZELISK_HOME="$HOME/.cache/bazelisk-banda/trufflestar.9" \
BAZELISK_FORMAT_URL="https://github.com/elide-dev/banda/releases/download/\
v%v-trufflestar.9/bazel-%v-trufflestar-native-%o-%m" \
bazelisk --batch --output_user_root="$HOME/.cache/banda-try" \
  --host_jvm_args=-Dtrufflestar.trace=true query //:all
```

Look for `TruffleStar` followed by the source path and function name, such as `hello.bzl%hello`. The query runs once in a separate output directory and leaves your usual server running. [Compare with stock Bazel](integration/bazel/check-workspace) or [watch a hot function compile](tools/check-jit).

[Quick start](#quick-start) · [Examples](#examples-and-samples) · [How Bazel runs natively](docs/native-bazel.md) · [Pin for a workspace](#try-it-inside-bazel) · [Embed in Java](#embed-the-engine) · [MCP](#connect-an-mcp-client) · [Offline Cosmo installer](tools/banda/cosmo)

**TruffleStar is open source and supported by the [Elide](https://elide.dev) team.** [Apache-2.0](LICENSE-APACHE) or [MIT](LICENSE-MIT) · [Contribute](CONTRIBUTING.md) · [Preview 9 release notes](CHANGELOG.md) · [Experimental features and limits](#limits)

### How fast is an edit?

In a TruffleCEL checkout we changed a value in a BUILD file, then a string in a rule it loads. The [rule](tools/heldout/ts_probe.bzl) writes a file so we can check the result after each rebuild.

| Median rebuild, Apple M5 Max | Bazel 9.4.0 | Banda, JIT disabled | Banda, default |
| --- | ---: | ---: | ---: |
| BUILD edit | 45.54 ms | 19.61 ms | 19.46 ms |
| Loaded `.bzl` edit | 45.71 ms | 19.57 ms | 19.46 ms |

We timed the whole command over [30 cycles on one warm server per configuration](https://github.com/elide-dev/banda/blob/main/benchmarks/preview-9/fixtures.md#local-macos-comparison). The two Banda columns use the same Preview 9 binary. [Disabling the Starlark JIT](https://github.com/elide-dev/banda/blob/main/benchmarks/preview-9/macos-arm64-edits.json) barely changed these short builds. We [set the first compilation threshold to 5,000](integration/native/README.md#daemon-memory) because many macros run only briefly while Bazel loads a package.

For the [standalone CLI](#standalone-evaluator), the [catalog example](examples/catalog/BUILD.bazel) took **11.2 ms** from process start with a profile-guided native image, compared with 187.2 ms on the JVM. [More benchmarks and limits](#performance)

| In this repository | What it is |
| --- | --- |
| [Engine](src/main/java/dev/trufflestar) | The Starlark language for Truffle, a package host with `load` and `glob`, and the `trufflestar` CLI |
| [Bazel integration](integration/bazel) | The evaluator that replaces Bazel’s Starlark interpreter, plus parity checks against stock Bazel |
| [Native build](integration/native) | The scripts and patches that compile Bazel 9.4.0 into Banda with Native Image |
| [Editor tooling](editors/vscode) | The VS Code extension, language server and statement debugger |
| [Benchmarks and checks](tools) | The harnesses behind every published number, with raw samples in [results](integration/native/results) |

## Quick start

| What you want to do | Where to start | You need |
| --- | --- | --- |
| Build and test a Bazel workspace | [Install or try Banda Preview 9](#run-it-in-bazel) | Apple silicon or Linux. No JVM for the server. |
| Edit Starlark and debug macros | [Install the VS Code extension](#use-trufflestar-in-an-editor) | VS Code 1.102+ and Java 25+ |
| Run Starlark from a terminal | [Run the standalone CLI](#run-standalone) | [Bazelisk](https://github.com/bazelbuild/bazelisk) |
| Run Starlark in your own application | [Embed the Java library](#embed-the-engine) | A Bazel module with a Java target |
| Explore a workspace from another tool | [Connect an MCP client](#connect-an-mcp-client) or [open a Tern dashboard](#use-tern) | Banda |

Try the [catalog](examples/catalog/BUILD.bazel) with Bazelisk installed as `bazel`. Bazel downloads the pinned JDK. This example runs locally without a GraalVM installation or remote build account.

```sh
git clone --depth 1 --branch v9.4.0-trufflestar.9 https://github.com/elide-dev/trufflestar.git
cd trufflestar
bazel --nohome_rc run --config=local //:trufflestar -- --package . examples/catalog
```

The standalone evaluator follows two `load()` calls, filters the Markdown files returned by `glob` and prints four filegroups.

```starlark
filegroup(name = "manual_0", srcs = ["docs/README.md"])
filegroup(name = "manual_1", srcs = ["docs/guide/start.md"])
filegroup(name = "manual", srcs = [":manual_0", ":manual_1"])
filegroup(name = "index", srcs = ["docs/README.md"])
```

Change the `skip` option in the BUILD file and run the last command again to see how the targets change.

With [Banda installed via Rhun](#run-it-in-bazel), run the same package through Bazel with `~/.local/bin/bazel query //examples/catalog:all`.

To run the tests locally, use `bazel --nohome_rc test --config=local //...`. See the [compatibility ledger](LEDGER.md), [verification guide](tools/VERIFY.md) and [CodSpeed guide](tools/codspeed).

## Performance

TruffleStar is measured two ways. Inside Banda it is compared with stock Bazel 9.4.0 on the same machine, workspace and compilers. On its own it is measured as a command-line process. The [Banda README](https://github.com/elide-dev/banda#performance) has the full tables and caveats.

### Compare builds

**162 MiB of hot RSS** versus 387 MiB for stock Bazel 9.4.0. Hot RSS is the server’s resident memory after an explicit GC. In [eight C++ trials on a local Apple M5 Max](https://github.com/elide-dev/banda/blob/71fa1a5f71c316b3de8bbb81034e3bc94f7f493b/benchmarks/preview-9/macos-arm64-build.md), an unchanged build took **21.9 ms** with Banda and 65.4 ms with stock.

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="https://raw.githubusercontent.com/elide-dev/banda/main/benchmarks/preview-9/overview-dark.svg">
  <img src="https://raw.githubusercontent.com/elide-dev/banda/main/benchmarks/preview-9/overview-light.svg" width="960" alt="Small C++ build with Banda Preview 9 and stock Bazel 9.4.0. Hot RSS was 162 MiB against 387 MiB on an Apple M5 Max and 155 MiB against 357 MiB on Linux x86-64. First builds took 4,490 against 5,721 ms and 520 against 2,311 ms.">
</picture>

| Measure | Host and binary | Stock | Banda |
| --- | --- | ---: | ---: |
| First C++ build on a fresh server | Linux x86-64 · [Preview 9 glibc](https://github.com/elide-dev/banda/blob/main/benchmarks/preview-9/linux-amd64-glibc-build.md) · nine trials | 2,311 ms | **520 ms** |
| First C++ build on a fresh server | Apple M5 Max · Preview 9 · eight trials | 5,721 ms | **4,490 ms** |
| Unchanged C++ build | Linux x86-64 · Preview 9 glibc | 140.0 ms | **16.7 ms** |
| Unchanged C++ build | Apple M5 Max · Preview 9 | 65.4 ms | **21.9 ms** |
| BUILD file edit, TruffleCEL probe | Apple M5 Max · Preview 9 · 30 cycles | 45.5 ms | **19.5 ms** |
| Loaded `.bzl` edit, TruffleCEL probe | Apple M5 Max · Preview 9 · 30 cycles | 45.7 ms | **19.5 ms** |
| Hot RSS, C++ sample | Linux x86-64 · Preview 9 glibc | 357 MiB | **155 MiB** |
| Hot RSS, C++ sample | Apple M5 Max · Preview 9 | 387 MiB | **162 MiB** |
| Hot RSS, TruffleCEL probe | Apple M5 Max · Preview 9 | 517 MiB | **139 MiB** |
| Hot RSS, [ten upstream targets](https://github.com/elide-dev/banda/tree/main/benchmarks/preview-9/ci) | Linux x86-64 · Preview 9 glibc | 521.5 MiB | **197.5 MiB** |
| Peak RSS, same ten targets | Linux x86-64 · Preview 9 glibc | **524.6 MiB** | 710.2 MiB |

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="https://raw.githubusercontent.com/elide-dev/banda/main/benchmarks/preview-9/edits-dark.svg">
  <img src="https://raw.githubusercontent.com/elide-dev/banda/main/benchmarks/preview-9/edits-light.svg" width="960" alt="Thirty edit and rebuild cycles on TruffleCEL. The median rebuild after a BUILD file edit took 19.5 ms with Banda and 45.5 ms with stock Bazel.">
</picture>

The C++ sample also appears in PGO training. On a local Apple M5 Max, the median BUILD edit in the held-out TruffleCEL probe took **19.46 ms with Preview 9**, 19.40 ms with Preview 8 and 45.54 ms with stock Bazel across 30 cycles. The [reports and samples](https://github.com/elide-dev/banda/blob/71fa1a5f71c316b3de8bbb81034e3bc94f7f493b/benchmarks/preview-9/fixtures.md) include every trial, instruction counts and a separate stock control for static musl.

The [upstream suite](tools/upstream) compares ten C, C++, Java and Kotlin library targets on a dedicated Linux host. With the same compilers, Preview 9 produced matching class or object bytes and had the faster paired median for each first build, source edit and unchanged build. The [78 trials](https://github.com/elide-dev/banda/tree/main/benchmarks/preview-9/ci) include a separate configuration with native Elide compilers for six targets.

RSS covers the Bazel server only. The last two rows report the median of the ten target medians. Peak RSS was higher on seven targets with Banda. Hot RSS was lower on all ten. To measure hot RSS the harness requests a collection on both servers after the timed builds, checks that the collection count increased and samples the same process after 12 idle seconds.

### Standalone evaluator

These are fresh process launches of the CLI on an Apple M5 Max. Each one starts the runtime, reads the files, parses, evaluates and prints.

| Workload | JVM launcher | Native Image | Native Image with PGO |
| --- | ---: | ---: | ---: |
| [Catalog](examples/catalog/BUILD.bazel), two loads, a glob and four filegroups | 187.2 ms | 12.0 ms | 11.2 ms |
| Loop, 400,000 comprehension iterations | 202.4 ms | 28.6 ms | 39.9 ms |

[Twelve rotated launches per binary](integration/native/results/release.md#standalone-cli) on an earlier build. PGO helped the catalog and hurt the loop, so keep the unprofiled build for loop-heavy packages.

Between `f0201e9` and `322b847`, median elapsed time in the [standalone profiling driver](integration/native/results/instructions/launcher.md#standalone-trufflestar) fell **37.6% for comprehensions and 20.5% for function calls**. Catalog and artifact-index times were similar. Each comparison used 60 alternating pairs.

| Change | Effect on retired instructions |
| --- | --- |
| Compact ranges and a bounded call stack | 60.9% fewer on comprehensions, 9.1% fewer on calls |
| A `return` in a function body hands its value straight to the root | 19.7% fewer on calls |
| One flat array for the lexical parent and bound parameters | 2.9% fewer on calls |
| Skip private index writes inside compact range comprehensions | 30.9% fewer on the loop workload |

### What the numbers do not show

- The small fixtures cannot separate the JIT from the rest of Banda. On the C++ sample the same binary with guest compilation disabled measured within a millisecond of the default on an unchanged build. Most of the gain there comes from the ahead-of-time server and client.
- An unchanged build can skip Starlark entirely. Skyframe reuses a package whose inputs did not change.
- These library timings measure local builds. [Remote execution and cache checks](docs/native-bazel.md#checking-behavior-and-performance) validate behavior separately.
- The standalone timings measure process launches. They do not predict throughput in a long-running Java host.

## How TruffleStar runs Starlark

A Starlark program becomes a tree of [statement](src/main/java/dev/trufflestar/Statement.java) and [expression](src/main/java/dev/trufflestar/Expression.java) nodes. Truffle interprets the tree, profiles it and hands hot call targets to the Graal compiler. The same engine runs behind three entry points.

| Entry point | Who parses and resolves | What TruffleStar executes |
| --- | --- | --- |
| Banda or the JVM overlay | Bazel | Every resolved function body in the workspace, including external repositories, module files and analysis callbacks |
| `--host_jvm_args=-Dtrufflestar.package=//app` | TruffleStar’s PEG frontend for that one BUILD file | That BUILD file through the [Bazel host adapter](integration/bazel/BazelBuildEvaluator.java). Everything else stays on the resolved path. |
| Standalone CLI, **Debug Current File** or an embedding | TruffleStar’s PEG frontend | The whole program with the [local package host](src/main/java/dev/trufflestar/PackageHost.java) or your own |

### Why it is fast

- **It compiles what stays hot.** The Native Image includes the Graal compiler, so a hot Starlark function becomes machine code at run time inside a server that never started a JVM. The native build fails unless the [JIT check](tools/check-jit) sees optimized Tier 2 code for a hot `.bzl` function.
- **It waits before compiling.** Many macros run a few hundred times while a workspace loads, then Skyframe reuses their results. In workspace mode the first compilation threshold is 5,000, so that burst stays in the interpreter and the compiler’s temporary memory is never allocated.
- **It keeps compiled code across builds.** [ResolvedProgram](src/main/java/dev/trufflestar/ResolvedProgram.java) retains up to 512 call targets keyed by Bazel’s resolved function identity. The [package cache](src/main/java/dev/trufflestar/StarlarkEngine.java) shares one Truffle engine and keeps up to 128 parsed BUILD programs. Each evaluation still gets a fresh context.
- **It works on Bazel’s own values.** In workspace mode there is no conversion layer. Nodes read Bazel’s frame slots, call Bazel’s argument binder and use Bazel’s operators, so providers, labels, depsets and `select()` behave as they do in stock Bazel.
- **It specializes the common shapes.** Adding two 32-bit integers compiles to a widened add, with Bazel’s arbitrary-precision arithmetic as the fallback. A loop or an unfiltered list comprehension over a range compiles to indexed iteration with direct local writes. A list of string literals is one node with a private template. The two branches of a conditional compile separately.
- **It keeps Bazel’s accounting.** Nodes count the same execution steps and report the same source locations. The [parity test](integration/bazel/ResolvedProgramTest.java) compares values, debugger events and error stacks with stock Bazel at every step cutoff, including interruptions.

The [standalone frontend](src/main/java/dev/trufflestar/Frontend.java) reuses GraalPython’s generated PEG parser, specialized for Starlark at build time. [Lowering](src/main/java/dev/trufflestar/Lowering.java) resolves local slots, validates scopes and rejects unsupported syntax before anything runs.

### How Banda runs Starlark

**TruffleStar is the only Starlark evaluator in Banda Preview 9.** The [native server and JVM overlay](integration/bazel#which-evaluator-runs) run BUILD files, extensions, repository rules, module files, analysis callbacks and `cquery` formatters on TruffleStar. Bazel supplies the parser, resolver, argument binder and host APIs. Skyframe owns caching and invalidation.

To see which functions run, put `--host_jvm_args=-Dtrufflestar.trace=true` before the command. A cache hit can skip evaluation. To compare against Bazel’s interpreter, run an upstream Bazel binary in a separate output base.

The optional `--host_jvm_args=-Dtrufflestar.package=//examples/catalog` switches one BUILD file to TruffleStar’s standalone PEG frontend. Its loaded modules and all other packages continue through [TruffleStar’s resolved nodes](integration/bazel/TruffleEvaluator.java). The [constrained context](integration/bazel/sandbox.md) applies only to that BUILD file.

[Published Preview 8](https://github.com/elide-dev/trufflestar/tree/v9.4.0-trufflestar.8/integration/bazel#which-evaluator-runs) still includes an evaluator switch. Preview 9 ignores the old `trufflestar.workspace` and `trufflestar.bzl` properties.

### What ships in Banda

The evaluator is one of six components. Each one replaces a specific cost in the Bazel server and leaves the rest of Bazel alone.

| Component | Role in Preview 9 |
| --- | --- |
| [TruffleStar](integration/bazel#which-evaluator-runs) | Executes resolved Starlark statements and expressions directly. Truffle compiles hot functions to machine code. |
| [Elide’s GraalVM fork 25.7.0-elide.17](https://github.com/elide-dev/graal/releases/tag/gvm-elide-25.7.0-elide.17) | Builds the profile-guided Native Image server with Shenandoah, virtual threads and the Truffle JIT. |
| [Elide LLVM 2026.12.5](https://github.com/elide-dev/toolchain/releases/tag/v2026.12.5) | Supplies Clang, LLD and target libraries. The C++ client uses ThinLTO. The server links [Unix JNI and Zstandard](integration/native/README.md#static-jni) statically. |
| [TruffleData 0.30.0](https://github.com/elide-dev/truffledata/tree/v0.30.0) | Compiles the Bazel command schema into a [build-time plan](integration/native/protobuf/GenerateRunResponsePlan.java) for streaming stdout and stderr on all four distributions. |
| [Myna 0.30.0](https://github.com/elide-dev/myna/tree/v0.30.0) | Binds TruffleData’s native JSON decoder through Truffle cells on Apple silicon and glibc Linux. Static musl uses Bazel’s decoder. |
| [Bemo 0.7.0](https://github.com/elide-dev/bemo/tree/v0.7.0) | Handles local daemon sockets on Apple silicon and glibc Linux x86-64. Bazel still manages remote cache and execution connections. |

See the [build pins](MODULE.bazel), [compiler checks](integration/native/elide_llvm.py) and [transport and serialization guide](integration/native/README.md#daemon-transport-and-serialization). The Banda README walks through the [whole stack layer by layer](https://github.com/elide-dev/banda#why-banda-is-fast). The [platform matrix](integration/native/platforms/README.md) tracks all six host combinations and [CPU requirements](integration/native/platforms/README.md#cpu-targets). The optional [Bazel 7 through 10 RC checks](integration/native/platforms/README.md#bazel-version-qualification) are disabled by default. The experimental [Banda Cosmo bundle](tools/banda/cosmo) carries three Preview 9 executables for offline installation on Apple silicon and glibc Linux. The standalone CLI is for development and measurement.

### Why build on Bazel

Skyframe already knows which work an edit invalidates. Bazel’s executor already knows how to run the remaining actions locally or remotely. We wanted to keep that code and see how much of the cost of running it we could remove. [Banda](https://github.com/elide-dev/banda) compiles the existing Java server ahead of time, then TruffleStar compiles hot Starlark functions as the build runs.

- **Bazel stays the reference.** The [entry patch](integration/bazel/resolved.patch) is 30 lines. It calls TruffleStar from `StarlarkFunction` after Bazel has parsed, resolved and bound the call. All the patches against Bazel 9.4.0 total about 1,500 lines across 20 files.
- **We compare behavior with stock Bazel.** The [workspace check](integration/bazel/check-workspace) compares query output, lockfiles, transitions, aspects, actions and error stacks with Bazel’s interpreter classes removed from the server JAR. The [upstream suite](tools/upstream) checks matching class and object bytes on ten targets with the same compilers.
- **New Bazel releases are a rebase.** The same overlay has been adapted to [Bazel 7.7.3, 8.9.0 and 10.0.0rc5](integration/native/platforms/README.md#bazel-version-qualification) and built natively.

See [where Rust fits and what could carry over from Skymetal](docs/native-bazel.md#relation-to-upstream-work) and [how to try it on a project](https://github.com/elide-dev/banda#bazelisk).

## Examples and samples

The examples are small on purpose. Each one is a fixture for a test, a benchmark or a walkthrough in this README.

| Sample | What it contains | Where it is used |
| --- | --- | --- |
| [examples/catalog](examples/catalog/BUILD.bazel) | A BUILD file with `glob` and exclusions, a list comprehension, an aliased `load` and an options dictionary | The quick start, the debugger walkthrough, MCP examples and parity checks against stock Bazel |
| [examples/macros](examples/macros/catalog.bzl) | The `doc_group` macro and a [helper module](examples/macros/filters.bzl) with sorting, filtering, `fail` and `native.filegroup` | Loaded by the catalog. Set a breakpoint here. |
| [examples/package](examples/package/BUILD.bazel) | A legacy macro in the same package and list concatenation | Explicit-file mode of the CLI and query parity |
| [examples/buildbuddy](examples/buildbuddy/BUILD.bazel) | One `genrule` that records the machine it ran on | A manual probe for remote execution |
| [integration/consumer](integration/consumer/Consumer.java) | A separate Bzlmod module that depends on `@trufflestar//:starlark` | The embedding example and `tools/check-consumer` |
| [tools/codspeed/workspace](tools/codspeed/workspace) | Loop, function-call, dictionary and JSON workloads with exact expected output | Standalone and Banda profiles |
| [tools/pgo/train.star](tools/pgo/train.star) | A glob and a 128-library manifest across three platforms | Training the profile-guided standalone CLI |
| [tools/bench_sample.py](tools/bench_sample.py) | A generated `rules_cc` workspace with a library and a two-source program | First build, unchanged build and memory. Also trains Banda’s profile. |
| [tools/heldout](tools/heldout/ts_probe.bzl) | A rule staged in a pinned TruffleCEL checkout | BUILD and `.bzl` edit latency on a warm server, held out of training |
| [tools/upstream](tools/upstream) | Brotli, Snappy, RE2, Abseil, Flogger, Dagger, TruffleCEL, Guice and Closure Compiler at pinned commits | First build, source edit and unchanged build on real libraries |

```sh
bazel run //:trufflestar -- --package . examples/catalog                             # catalog through a loaded macro
bazel run //:trufflestar -- examples/package/BUILD.bazel examples/package/defs.bzl   # explicit files, in dependency order
bazel query //examples/catalog:all                                                   # the same package through Bazel or Banda
```

## Use TruffleStar in an editor

Download [TruffleStar 0.1.1 for VS Code](https://github.com/elide-dev/trufflestar/releases/download/v9.4.0-trufflestar.9/trufflestar-0.1.1.vsix) and run `code --install-extension trufflestar-0.1.1.vsix` from the download directory. Use VS Code 1.102+ and Java 25+ on the extension host. The [extension](editors/vscode) bundles the language server and standalone debugger. Both work without Bazel.

1. Open the TruffleStar checkout as a trusted folder. Set a breakpoint on `if not docs:` in [catalog.bzl](examples/macros/catalog.bzl).
2. Switch to [examples/catalog/BUILD.bazel](examples/catalog/BUILD.bazel) and choose **TruffleStar: Debug Current File**. Inspect `paths` and `docs`, then step back to the BUILD caller.
3. With Banda installed, choose [**Debug Build with Banda**](editors/vscode#debug-a-banda-build) and enter `//examples/catalog:manual` to stop in the same macro during a real build.

![VS Code paused inside doc_group with three input paths, two filtered documents and the BUILD caller in the stack](editors/vscode/media/debug-macro.png)

Use **TruffleStar: Check Workspace** to verify Java, Banda and the Bazel version pin. Follow `load()` aliases, complete target labels and run individual tests from the Testing view. The extension uses a dedicated Bazel event stream to show build diagnostics in Problems when available.

### Use the language server directly

Build the optional JVM language server once, then configure your editor to launch the absolute path printed below with the argument `--stdio`. Keep the Bazel runfiles beside the launcher. Use the `starlark` language ID for `BUILD`, `BUILD.bazel`, `MODULE.bazel`, `*.bzl` and `*.star` buffers.

```sh
bazel --nohome_rc build --config=local //:trufflestar_lsp
printf '%s\n' "$PWD/bazel-bin/trufflestar_lsp"
```

The server uses the TruffleStar parser on the text in your editor. It reports syntax errors, suggests names in scope and built-ins, displays signatures and docstrings on hover, lists symbols and jumps to definitions in the same document. A loaded name points to its local import. The server never executes the buffer, resolves external modules or runs Bazel. Use [Banda's MCP tools](integration/native/mcp) for queries against a real workspace.

The [LSP 3.17](https://microsoft.github.io/language-server-protocol/specifications/lsp/3.17/specification/) endpoint uses UTF-8 messages with byte-counted `Content-Length` framing, full-document changes and UTF-16 positions. It accepts 64 open buffers, up to 1,048,576 UTF-16 code units each and 8 MiB per message. The next full edit can recover from syntax errors or an oversized document. Run `bazel test --config=local //:editor_test //:lsp_test` to check the parser integration and transport.

## Try it inside Bazel

[Banda Preview 9](https://github.com/elide-dev/banda#install-preview-9) runs a native Bazel 9.4.0 server on Apple silicon and Linux ARM64 or x86-64. The server needs no JVM installation. Your build actions can still require a JDK or other toolchains.

| Requirement | Preview 9 |
| --- | --- |
| macOS | Apple silicon, macOS 12 or later |
| Linux x86-64 | Haswell-class CPU or newer, glibc 2.17 or later, or the static musl build |
| Linux ARM64 | Armv8.2-A with crypto, CRC and dot product, glibc 2.17 or later |
| Bazel version | A workspace that builds with Bazel 9.4.0 |

Use [Rhun or a one-off Bazelisk invocation](#run-it-in-bazel) to try Banda first.

To pin Banda for a project with **Bazelisk**, keep `.bazelversion` at `9.4.0` and set these keys in the workspace’s `.bazeliskrc`. Remove any conflicting `BAZELISK_BASE_URL`. The separate cache keeps stock Bazel and earlier previews apart.

```ini
BAZELISK_HOME=~/.cache/bazelisk-banda/trufflestar.9
BAZELISK_FORMAT_URL=https://github.com/elide-dev/banda/releases/download/v%v-trufflestar.9/bazel-%v-trufflestar-native-%o-%m
```

This selects glibc on Linux. You can also [install through mise](https://github.com/elide-dev/banda#mise), pass [options to the install script](https://github.com/elide-dev/banda#rhun) or [verify a direct download](https://github.com/elide-dev/banda/blob/v9.4.0-trufflestar.9/releases/README.md#check-an-individual-download). The [Banda GitHub Action](https://github.com/elide-dev/banda#github-actions) uses Rhun and adds the native executable to PATH for subsequent steps. To go back to stock Bazel, [remove the two keys](https://github.com/elide-dev/banda#switch-back).

In the TruffleStar checkout, try the same catalog through Bazel.

```sh
bazel --version                     # bazel 9.4.0-trufflestar.9
bazel query //examples/catalog:all
bazel build //examples/catalog:manual
```

If you installed the binary as `banda`, use that name in place of `bazel`. If your usual `bazel` is Banda, [set `BANDA_STOCK_BAZEL`](integration/native/README.md#build-and-run) when building the native distribution or running parity checks.

For GitHub Actions, add the [Banda setup step](https://github.com/elide-dev/banda#github-actions) before your first Bazel command. The signed Rhun installer selects and verifies the native executable.

```yaml
- uses: elide-dev/banda@71fa1a5f71c316b3de8bbb81034e3bc94f7f493b # v9.4.0-trufflestar.9
- run: bazel --version
```

### Connect an MCP client

`bazel mcp` exposes **15 tools over stdio** and shares the CLI daemon when startup options match. **Use only trusted clients and workspaces.** Tool calls can run programs, access the network and write files with your account’s permissions.

In VS Code, choose **TruffleStar: Toggle Banda MCP for This Folder**. For other clients, set the working directory to the workspace root and use the absolute path to your executable or version manager shim. Clients that accept `mcpServers` can use this configuration.

```json
{
  "mcpServers": {
    "banda": { "command": "/absolute/path/to/bazel", "args": ["mcp"] }
  }
}
```

Call `bazel_query` with `{"args":["deps(//examples/catalog:manual)"]}` to inspect the catalog’s dependencies. Use `bazel_cquery` for configured targets, `bazel_aquery` for actions, and `bazel_build`, `bazel_test` or `bazel_coverage` to run work. The [full tool list](integration/native/mcp#choose-a-tool) covers modules, fetching, vendoring, flags and server information. Results include stdout, stderr, exit status and a truncation flag.

### Use Tern

With Node.js 22+ and the [Bazel plugin](integration/native/tern#set-up-once) installed, open a new zsh tab in Tern. The same `bazel query` shows a table and `bazel build` opens a live dashboard. Tests, coverage and the build phase of `run` also work. Pipes and redirects keep ordinary output. Use `TERN_TSP=0 bazel build //...` for plain terminal output.

### Build Banda from source

For the optimized build with PGO and ThinLTO, follow the [release instructions](integration/native/README.md#optimized-build) after verifying the archive below. The default build uses CE.

Use Bazelisk or Bazel 9.4.0, Python 3.9+ and the host C/C++ build tools. Linux glibc builders also need `libc++-dev` and `libc++abi-dev` for the [TruffleData JSON backend](integration/native/README.md#daemon-transport-and-serialization). These commands build a self-extracting executable in a temporary tree. The script checks Shenandoah, verifies tier 2 compilation, compares queries with stock Bazel and runs a configurable `genrule` before saving the executable.

```sh
curl -fLsS https://codeload.github.com/bazelbuild/bazel/tar.gz/ae695b6c4615882b8eb53c87ee9f324028f11776 \
  -o /tmp/bazel-9.4.0.tar.gz
echo '0bd83cdc816029fc2fb999be1c1ffff4bc1efc819ea27e28839412231fb237b6  /tmp/bazel-9.4.0.tar.gz' | shasum -a 256 -c -
integration/native/build-bazel --bazel-archive /tmp/bazel-9.4.0.tar.gz
```

From the TruffleStar root, load the [catalog](examples/catalog/BUILD.bazel) and check the Truffle JIT.

```sh
./dist/bazel-native \
  --host_jvm_args=-Dtrufflestar.package=//examples/catalog \
  query --output=build //examples/catalog:all
tools/check-jit --native-bazel dist/bazel-native
```

Look for `TruffleStar evaluating` and four filegroups. The native executable starts a persistent Bazel server with Shenandoah. Pass `--batch` to run a single command in a fresh process. The client forwards `-D` properties using Bazel's existing startup flag. Keep startup options consistent across commands to reuse the server. The separate [JVM distribution](integration/bazel/README.md) supports a faster development workflow.

## Run standalone

```sh
bazel test //...
bazel run //:trufflestar -- --package . examples/catalog
bazel run //:trufflestar -- examples/package/BUILD.bazel examples/package/defs.bzl
```

The JVM targets use Java 21 sources and Bazel's JDK 25 runtime. In package mode, [PackageHost](src/main/java/dev/trufflestar/PackageHost.java) finds `BUILD.bazel` or `BUILD`, resolves package-relative and workspace-relative `.bzl` loads and evaluates each module once. It supports load aliases, rejects private imports and cycles, and provides file-only `glob` with exclusions and subpackage boundaries. It records `filegroup` and `native.filegroup` calls. The explicit-file mode accepts modules supplied in dependency order.

Standalone packages support `print`, `struct`, `depset`, and ordered, mutable sets. A macro can capture a local variable in a lambda or a nested `def`. Use `--experimental_starlark_type_syntax` before the file or `--package` to accept annotations, type aliases, generic parameters and `cast` in loaded `.bzl` files. This parses annotations without evaluating or type-checking them. BUILD syntax stays unchanged. Like stock Bazel 9.4, the evaluator reports an error for experimental `isinstance()`.

```sh
bazel run //:trufflestar -- --experimental_starlark_type_syntax --package . examples/catalog
```

The [catalog macro](examples/macros/catalog.bzl) loads a [helper](examples/macros/filters.bzl), sorts and filters the glob results and declares the [four filegroups](#quick-start) shown in the quick start.

### Native Image and Shenandoah

```sh
bazel build --config=local //:trufflestar_native
bazel-bin/trufflestar_native --package . examples/catalog
tools/check-jit bazel-bin/trufflestar_native
```

For a profile-guided standalone executable, run the following with the pinned EE builder. The build instruments a temporary CLI, evaluates a [training package](tools/pgo/train.star) and checks the optimized output byte for byte. The final binary contains the Truffle JIT. The sample profile is local to this build.

```sh
tools/compare --pgo
tools/check-jit bazel-bin/trufflestar_native_pgo
```

For an unprofiled EE control, build `//:trufflestar_native_ee`. To measure all four launchers, including the JVM and CE, use the [CLI benchmark instructions](integration/native/results/release.md#standalone-cli). The benchmark includes process startup and checks each result. See [Standalone evaluator](#standalone-evaluator) for the published timings.

For Maven Central artifacts, the [Bazel downloader](bazel/maven-downloader.cfg) and the [native build](integration/native/rpc.py) try [pkg.st](https://pkg.st/) first. The existing pins still determine which bytes the build accepts. Elide’s Maven repository retains its own URLs.

[MODULE.bazel](MODULE.bazel) pins the Elide GraalVM SDK, matching Maven artifacts and [GraalPython revision](https://github.com/elide-dev/graalpython/tree/23ef5824c8fed29d91145a3caf0f7aa77905685d). The optional `//:elide_jdk` (CE) and `//:elide_ee_jdk` (EE) targets select checksummed distributions for macOS arm64, Linux x86-64 or Linux arm64. The [Native Image rule](native.bzl) uses the individual runtime jars so GraalVM can read their module descriptors. It enables Truffle runtime compilation and builds in Shenandoah with the default SATB mode. Linking requires a local C toolchain. The standalone native CLI has been tested on macOS arm64.

Both Native Images select the collector at image build time. The standalone CLI lets frequently called functions warm up. Native Bazel uses hotness thresholds in workspace mode. Exact-package mode asks Truffle to compile the selected BUILD file on its first call. See the [native guide](integration/native/README.md) for tracing, [EE, PGO and ThinLTO builds](integration/native/README.md#optimized-build) and the [static Linux x86-64 distribution with Elide musl](integration/native/README.md#static-linux-x86-64-distribution). The [Linux and macOS measurements](integration/native/results/README.md) compare cold and warm builds with stock Bazel.

## Embed the engine

Add the following to a downstream `MODULE.bazel` and depend on `@trufflestar//:starlark` from a Java target.

```starlark
bazel_dep(name = "trufflestar")
local_path_override(module_name = "trufflestar", path = "/absolute/path/to/trufflestar")
```

The [example consumer](integration/consumer/Consumer.java) calls `StarlarkEngine.execute(file, source, host)`. Each call enters a fresh Truffle context. The [host](src/main/java/dev/trufflestar/StarlarkEngine.java) declares names, receives positional and keyword arguments with source locations and can supply either module source or previously loaded symbols. Host functions run synchronously on the caller's thread. Calls receive read-only argument lists and keyword maps. Successful callbacks can mutate guest-created lists, dictionaries and sets inside them. Sets cross the Java boundary in iteration order. Ordinary Java results are read-only snapshots by default. A host that shares its containers must enforce their mutability. Implement `Host.setIterating` to prevent mutations during guest iteration. The Bazel adapter does this. The default Java hook does nothing. The host owns all side effects and should discard incomplete results on failure. Evaluation errors carry locations and preserve host causes. Interruption propagates to the caller.

Pass `true` as the last argument to `StarlarkEngine.execute(file, source, host, true)` or `PackageHost.evaluate(workspace, packageName, true)` to enable experimental type syntax. Polyglot embedders can set the context option `starlark.TypeSyntax` to `true`. An explicit host binding takes precedence over the local package helpers.

## BuildBuddy

With the organization's `common --remote_header=x-buildbuddy-api-key=…` in `~/.bazelrc`, Bazelisk automatically uses BuildBuddy's default Linux x86-64 compute, remote cache and build events across worktrees. Unconfigured checkouts build locally. For plain Bazel or a worktree-specific profile, see [BuildBuddy setup](tools/VERIFY.md#buildbuddy).

Use `bazel test //...` for remote tests. Use `--config=download` when you need the top-level artifacts or `--config=host` to build a launcher for this computer. `bazel run` selects the host launcher automatically. Native Image builds need the local compiler.

## Compatibility checks

```sh
tools/check-consumer
integration/bazel/check
tools/compare --native
tools/probe --verbose
```

The first two commands run an external Bzlmod consumer and compare the Bazel adapter against the installed Bazel server's Starlark implementation. [The comparison](tools/compare) uses Go 1.25+ to check both standalone packages against a [pinned starlark-go host](tools/oracle/main.go) byte for byte. It checks the target and source labels separately against `bazel query --output=xml`. With `--native` it also checks the collector log and the result of 400,000 comprehension iterations under a small heap. Omit `--native` to run only the JVM comparison.

[The parser probe](tools/ParserProbe.java) uses the [Go parser](tools/oracle/corpus/main.go) to group 236 inputs. The final column counts files that pass TruffleStar's static checks and produce a call target. **The probe never executes these inputs.** The separate [Go evaluation check](tools/oracle/eval/README.md) executes 36 complete fixtures and reports the reason for each of the other 58 exclusions.

| Corpus and Go parse result | Inputs | Stock GraalPy PEG | Specialized PEG | Lowered |
| --- | ---: | ---: | ---: | ---: |
| Go evaluation fixtures, accepted | 94 | 38 | 92 | 70 |
| rules_mx BUILD.bazel and .bzl files, accepted | 90 | 90 | 90 | 24 |
| Go syntax fixtures, accepted | 13 | 10 | 10 | 7 |
| Go syntax fixtures, rejected | 39 | 17 | 17 | 0 |

[The build](BUILD.bazel) specializes GraalPython's generated parser by removing `assert` from its keyword table. This allows 54 additional evaluation fixtures to parse. Both PEG parsers also accept 17 inputs rejected by Go. [Frontend](src/main/java/dev/trufflestar/Frontend.java) checks raw tokens before Python normalization and maps source positions. [Lowering](src/main/java/dev/trufflestar/Lowering.java) resolves slots, validates scopes and rejects unsupported syntax, including in unused functions. [Statements](src/main/java/dev/trufflestar/Statement.java) and [expressions](src/main/java/dev/trufflestar/Expression.java) execute as Truffle nodes.

To iterate against local [rules_mx](https://github.com/elide-dev/rules_mx/tree/18f8a1708d2e01929c97ede27e3453ba6883eafa) and GraalPython checkouts, adjust the paths as needed.

```sh
bazel test //:starlark_test \
  --override_repository=rules_mx="$(cd ../../rules_mx && pwd)" \
  --repo_env=RULES_MX_SUITE_GRAALPYTHON="$(cd ../graalpython && pwd)"
```

## Limits

The [workspace check](integration/bazel/check-workspace) executes the same project on stock Bazel and TruffleStar. The build [removes Bazel’s evaluator classes](integration/native/server_jar.py) from the server JAR and compares results, errors and debugger events in separate JVMs. Release builds also inspect native symbols before stripping.

The standalone CLI and **Debug Current File** use a separate parser and host. The [side-by-side checks](integration/bazel/check-features) require stock Bazel 9.4.0, native Banda and the standalone package host to agree on seven probes. These cover sets, printing, structs, depsets, lambdas, nested definitions and an annotated function with experimental type syntax enabled.

The standalone evaluator supports arbitrary-precision integers, floats, booleans, None, strings, lists, immutable tuples, dictionaries and sets. It handles arithmetic, comparisons, short-circuit logic, conditionals, loops, lambdas with lexical capture and functions with defaults, keyword-only parameters and argument expansion. Assignments and loops can unpack nested targets. Builtins include `enumerate`, `zip`, `int`, `reversed`, `min`, `max` and stable `sorted` with callable keys. List and dictionary comprehensions accept multiple generators and filters.

Indexing and slicing strings use Bazel's UTF-16 code units. The [Go language specification](https://github.com/google/starlark-go/blob/master/doc/spec.md) uses byte offsets for strings, so generated comparisons of indexing and slicing use ASCII. Other dialect differences remain.

* Guest containers preserve aliases and cycles. Some cyclic comparisons differ from Bazel. Conversion of ranges preserves their bounds without allocating a list. Materializing a large result can still hit the guest size limit.
* The standalone host records local filegroups. Standalone depsets support all four traversal orders, require homogeneous, hashable elements, and enforce a 3,500-level depth limit and the guest traversal budget. Use Banda for Bazel providers, repository rules, toolchains and analysis. The [exact-package adapter](integration/bazel/BazelBuildEvaluator.java) uses Bazel’s real package bindings and values.
* Workspace mode uses Bazel's own parser, resolver and module loader. Truffle runs the resolved control flow and expressions, sharing primitive operations and the call binder with Bazel. The [workspace tests](integration/bazel/check-workspace) cover selected repositories, transitions, aspects and rules. They do not establish compatibility with every workspace or toolchain.
* Use trusted inputs. The standalone engine bounds call and load depth at 100 and counts host transfers across an evaluation. Hosts can override the default one-million-element budget with `maxHostElements()`. The [local package check](tools/check-packages) covers aliases, exclusions, cycles, subpackages and links inside the workspace. It has no general memory quota. The published timings cover small fixtures. See the [project checks](integration/native/README.md#project-and-command-checks) for broader coverage.

## License

Choose [Apache-2.0](LICENSE-APACHE) or [MIT](LICENSE-MIT) for original work in this repository. See [third-party notices](THIRD_PARTY.md) for upstream components and [CONTRIBUTING.md](CONTRIBUTING.md) to contribute.
