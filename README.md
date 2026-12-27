# ![TruffleStar · Starlark on GraalVM Truffle](docs/trufflestar.svg)

[**Quick start**](#quick-start) · [VS Code and LSP](#use-trufflestar-in-an-editor) · [Banda](#try-it-inside-bazel) · [Benchmarks](#compare-builds) · [MCP](#connect-an-mcp-client) · [Embedding](#embed-the-engine) · [Language support](#limits)

**TruffleStar is an open-source Starlark runtime for GraalVM Truffle.** Step through a macro in VS Code, embed the evaluator in Java or run it across a Bazel workspace with [Banda](https://github.com/elide-dev/banda).

[Apache-2.0](LICENSE-APACHE) or [MIT](LICENSE-MIT) · [Contribute](CONTRIBUTING.md) · [Preview 8 release notes](CHANGELOG.md) · [Experimental features and limits](#limits)

## Quick start

| What you want to do | Where to start |
| --- | --- |
| Edit Starlark and debug macros | [Install the VS Code extension](#use-trufflestar-in-an-editor) with Java 25+ |
| Build and test a Bazel workspace | [Install Banda Preview 8](#try-it-inside-bazel) for Bazel 9.4.0 |
| Explore a workspace from another tool | [Connect an MCP client](#connect-an-mcp-client) or [open a Tern dashboard](#use-tern) |
| Run Starlark in your own application | [Embed the Java library](#embed-the-engine) or [run the standalone CLI](#run-standalone) |

Try the [catalog](examples/catalog/BUILD.bazel) with [Bazelisk](https://github.com/bazelbuild/bazelisk) installed as `bazel`. Bazel downloads the pinned JDK. This example runs locally without a GraalVM installation or remote build account.

```sh
git clone --depth 1 --branch v9.4.0-trufflestar.8 https://github.com/elide-dev/trufflestar.git
cd trufflestar
bazel --nohome_rc run --config=local //:trufflestar -- --package . examples/catalog
```

The standalone evaluator follows two `load()` calls, filters the Markdown files returned by `glob` and prints [four filegroups](#run-standalone). Change the `skip` option in the BUILD file and run the last command again to see how the targets change.

To run the tests locally, use `bazel --nohome_rc test --config=local //...`. See the [compatibility ledger](LEDGER.md), [verification guide](tools/VERIFY.md) and [CodSpeed guide](tools/codspeed).

## Use TruffleStar in an editor

Download [TruffleStar 0.1.0 for VS Code](https://github.com/elide-dev/trufflestar/releases/download/v9.4.0-trufflestar.8/trufflestar-0.1.0.vsix) and run `code --install-extension trufflestar-0.1.0.vsix` from the download directory. Use VS Code 1.102+ and Java 25+ on the extension host. The [extension](editors/vscode) bundles the language server and standalone debugger. Both work without Bazel.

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

[Banda Preview 8](https://github.com/elide-dev/banda#install-preview-8) runs a native Bazel 9.4.0 server on Apple silicon and Linux ARM64 or x86-64. The server needs no JVM installation. Your build actions can still require a JDK or other toolchains.

For **Bazelisk**, keep `.bazelversion` at `9.4.0` and set these keys in the workspace’s `.bazeliskrc`. Remove any conflicting `BAZELISK_BASE_URL`. The separate cache keeps stock Bazel and earlier previews apart.

```ini
BAZELISK_HOME=~/.cache/bazelisk-banda/trufflestar.8
BAZELISK_FORMAT_URL=https://github.com/elide-dev/banda/releases/download/v%v-trufflestar.8/bazel-%v-trufflestar-native-%o-%m
```

This selects glibc on Linux. You can also [install through mise](https://github.com/elide-dev/banda#mise), use the [Rhun installer](https://github.com/elide-dev/banda#rhun) for automatic host selection or [verify a direct download](https://github.com/elide-dev/banda/blob/v9.4.0-trufflestar.8/releases/README.md#check-an-individual-download). The [Banda GitHub Action](https://github.com/elide-dev/banda#github-actions) uses Rhun and adds the native executable to PATH for subsequent steps.

In the TruffleStar checkout, try the same catalog through Bazel.

```sh
bazel --version                     # bazel 9.4.0-trufflestar.8
bazel query //examples/catalog:all
bazel build //examples/catalog:manual
```

If you installed the binary as `banda`, use that name in place of `bazel`. If your usual `bazel` is Banda, [set `BANDA_STOCK_BAZEL`](integration/native/README.md#build-and-run) when building the native distribution or running parity checks.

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

### Compare builds

Preview 8 uses the 5,000 threshold by default. See the [release measurements](https://github.com/elide-dev/banda#benchmarks) for published binaries. The earlier comparisons below explain the change.

**198 MiB of post-GC server memory versus 526 MiB for stock Bazel 9.4.0.** On the dedicated Linux x86-64 benchmark runner, [Preview 7 with the first-tier threshold set to 5,000](https://github.com/elide-dev/banda/tree/3940904a22ebf2f3d9c480b2cad9167ee2adbdf2#reducing-server-memory) retained less memory on all ten targets. It finished faster in all 30 median timing comparisons. Peak RSS was higher on seven targets.

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="https://raw.githubusercontent.com/elide-dev/banda/3940904a22ebf2f3d9c480b2cad9167ee2adbdf2/benchmarks/preview-7/retained-dark.svg">
  <img src="https://raw.githubusercontent.com/elide-dev/banda/3940904a22ebf2f3d9c480b2cad9167ee2adbdf2/benchmarks/preview-7/retained-light.svg" width="100%" alt="Server RSS on Linux x86-64 with the 5,000 threshold. Banda used 197.6 versus 526.2 MiB after collection. Peaks were 747.7 versus 543.9 MiB.">
</picture>

The [Linux report](https://github.com/elide-dev/banda/blob/3940904a22ebf2f3d9c480b2cad9167ee2adbdf2/benchmarks/preview-7/ci/linux-amd64-retained.md) covers Java, Kotlin, C and C++ with identical compilers. Each target ran three times. The bars show medians across the ten target medians. [Post-GC RSS](tools/upstream#post-gc-rss-and-peak-rss) measures the server alone after a confirmed collection and 12 seconds idle.

#### Preview 7 defaults

On one [TruffleCEL rule](https://github.com/elide-dev/banda/tree/3940904a22ebf2f3d9c480b2cad9167ee2adbdf2/benchmarks/preview-7/ci), Banda Preview 7 cut median time after a BUILD edit from **65.76 ms to 22.01 ms** on an Apple M4 Max and **47.73 ms to 11.19 ms** on Linux x86-64. Each configuration used a warmed daemon for 30 cycles. This fixture was held out of profile-guided training.

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="https://raw.githubusercontent.com/elide-dev/banda/3940904a22ebf2f3d9c480b2cad9167ee2adbdf2/benchmarks/preview-7/edits-dark.svg">
  <img src="https://raw.githubusercontent.com/elide-dev/banda/3940904a22ebf2f3d9c480b2cad9167ee2adbdf2/benchmarks/preview-7/edits-light.svg" width="100%" alt="Banda vs stock Bazel 9.4.0 on TruffleCEL. BUILD and module edits ran about three times as fast on Apple silicon and over four times as fast on Linux. Median peak server RSS fell 48% on macOS and 16% on Linux.">
</picture>

On [six Java and Kotlin targets](https://github.com/elide-dev/banda/tree/3940904a22ebf2f3d9c480b2cad9167ee2adbdf2#java-and-kotlin-projects), unchanged builds were **2.03–2.67× as fast on macOS** and **2.19–5.29× on Linux** by median paired speedup. Source edits saw smaller gains. On unchanged builds, Bazel server RSS ranged from 3% lower to 26% higher on the Mac and rose 97–126% on Linux. RSS excludes clients, compiler workers and build actions. The [upstream suite](tools/upstream) compares stock Bazel, Banda and Banda with Elide on Flogger, Dagger, TruffleCEL, Guice and Closure Compiler.

On [Brotli, Snappy, RE2 and Abseil Strings](https://github.com/elide-dev/banda/tree/3940904a22ebf2f3d9c480b2cad9167ee2adbdf2#c-and-c-projects), Preview 7 produced matching object bytes and won all 24 median time comparisons across both hosts. Peak RSS on unchanged builds was higher by 13–46% on macOS and 33–76% on Linux. Try the [first-tier setting](https://github.com/elide-dev/banda/tree/3940904a22ebf2f3d9c480b2cad9167ee2adbdf2#reducing-server-memory) to delay compilation during workspace loading.

#### Preview 8 development build

**Post-GC RSS fell from 473 MiB to 184 MiB** in a [ten-target comparison](integration/native/results/upstream/post-gc-m5.md) against stock Bazel 9.4.0 on a development M5 Max. This is a **development build** with a later first Truffle compilation. Numbers are the median of ten target medians across Java, Kotlin, C and C++. Only the Bazel server is counted.

| Server memory | Stock Bazel | Banda candidate | Change |
| --- | ---: | ---: | ---: |
| Post-GC RSS, 12 seconds after collection | 472.7 MiB | 183.9 MiB | −61% |
| Peak RSS during builds | 749.3 MiB | 502.6 MiB | −33% |

Banda used less memory by both measures on all ten targets. It finished faster on 29 of 30 median comparisons in this run. A Closure Compiler edit was close at 0.99×. An [earlier run](integration/native/results/upstream/candidate-m5.md) favored Banda on all 30. Each run used three paired rounds with the same compilers. [How peak and post-GC RSS are measured](tools/upstream#post-gc-rss-and-peak-rss).

[Run the published binaries](.github/workflows/release-benchmarks.yml) · [C++ startup and RSS](https://github.com/elide-dev/banda/tree/3940904a22ebf2f3d9c480b2cad9167ee2adbdf2#starting-a-server-and-building-twice) · [Memory experiments](integration/native/results/memory) · [Worker settings](integration/native/results/upstream/workers.md) · [Standalone profiles](integration/native/results/instructions/launcher.md#standalone-trufflestar)

### Choose the Starlark evaluator

[Banda Preview 8](https://github.com/elide-dev/trufflestar/tree/v9.4.0-trufflestar.8) runs TruffleStar across the workspace by default. To compare with Bazel's built-in evaluator, pass `--host_jvm_args=-Dtrufflestar.workspace=false` before the command. The [JVM overlay](integration/bazel/README.md) requires an explicit selector.

| Startup property | Scope |
| --- | --- |
| `--host_jvm_args=-Dtrufflestar.workspace=true` | All resolved Starlark programs, including external repositories, REPO.bazel and cquery formatters |
| `--host_jvm_args=-Dtrufflestar.bzl=true` | Loaded .bzl modules and their functions, including analysis and repository callbacks |
| `--host_jvm_args=-Dtrufflestar.package=//examples/catalog` | One exact BUILD package using the GraalPython-derived parser |

The [workspace backend](integration/bazel/TruffleEvaluator.java) lowers Bazel's resolved syntax into Truffle nodes. Skyframe owns dependency discovery and invalidation. Bazel supplies function frames, primitive operations, builtins, module identity and freezing. The standalone interpreter and exact-package mode use the separate PEG frontend. Results for one frontend do not establish coverage of the other.

### What ships in Banda

| Component | Role in Preview 8 |
| --- | --- |
| [TruffleStar](integration/bazel#which-evaluator-runs) | Executes resolved Starlark statements and expressions directly. Truffle compiles hot functions to machine code. |
| [Elide’s GraalVM fork 25.7.0-elide.17](https://github.com/elide-dev/graal/releases/tag/gvm-elide-25.7.0-elide.17) | Builds the profile-guided Native Image server with Shenandoah, virtual threads and the Truffle JIT. |
| [Elide LLVM 2026.12.5](https://github.com/elide-dev/toolchain/releases/tag/v2026.12.5) | Supplies Clang, LLD and target libraries. The C++ client uses ThinLTO. The server links [Unix JNI and Zstandard](integration/native/README.md#static-jni) statically. |
| [TruffleData 0.30.0](https://github.com/elide-dev/truffledata/tree/v0.30.0) | Compiles the Bazel command schema into a [build-time plan](integration/native/protobuf/GenerateRunResponsePlan.java) for streaming stdout and stderr on all four distributions. |
| [Myna 0.30.0](https://github.com/elide-dev/myna/tree/v0.30.0) | Binds TruffleData’s native JSON decoder through Truffle cells on Apple silicon and glibc Linux. Static musl uses Bazel’s decoder. |
| [Bemo 0.7.0](https://github.com/elide-dev/bemo/tree/v0.7.0) | Handles local daemon sockets on Apple silicon and glibc Linux x86-64. Bazel still manages remote cache and execution connections. |

See the [build pins](MODULE.bazel), [compiler checks](integration/native/elide_llvm.py) and [transport and serialization guide](integration/native/README.md#daemon-transport-and-serialization). The [platform matrix](integration/native/platforms/README.md) tracks all six host combinations and [CPU requirements](integration/native/platforms/README.md#cpu-targets). The optional [Bazel 7 through 10 RC checks](integration/native/platforms/README.md#bazel-version-qualification) are disabled by default. The experimental [Banda Cosmo bundle](tools/banda/cosmo) carries the three available Preview 6 executables offline. The standalone CLI is for development and measurement.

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

The [catalog macro](examples/macros/catalog.bzl) loads a [helper](examples/macros/filters.bzl), sorts and filters the glob results and declares these targets.

```starlark
filegroup(name = "manual_0", srcs = ["docs/README.md"])
filegroup(name = "manual_1", srcs = ["docs/guide/start.md"])
filegroup(name = "manual", srcs = [":manual_0", ":manual_1"])
filegroup(name = "index", srcs = ["docs/README.md"])
```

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

For an unprofiled EE control, build `//:trufflestar_native_ee`. To measure all four launchers, including the JVM and CE, use the [CLI benchmark instructions](integration/native/results/release.md#standalone-cli). The benchmark includes process startup and checks each result.

On an Apple M5 Max, median elapsed time in the [standalone profiling driver](integration/native/results/instructions/launcher.md#standalone-trufflestar) fell 37.6% for comprehensions and 20.5% for function calls between `f0201e9` and `322b847`. Catalog and artifact-index times were similar. Each comparison used 60 alternating pairs.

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

[Which evaluator runs?](integration/bazel#which-evaluator-runs) Native Banda defaults to TruffleStar for resolved Starlark bodies. It selects the evaluator once per function. TruffleStar executes statements and expressions directly, including loads, nested definitions, closures, calls and assignments. Bazel supplies the parser, resolver, runtime values, argument binder, module loader and native rules. The [JVM workspace check](integration/bazel/check-workspace) hides Bazel’s interpreter during workspace execution to catch accidental calls into it.

The standalone CLI and **Debug Current File** use a separate parser and host. The [side-by-side checks](integration/bazel/check-features) require stock Bazel 9.4.0, native Banda and the standalone package host to agree on seven probes. These cover sets, printing, structs, depsets, lambdas, nested definitions and an annotated function with experimental type syntax enabled.

The standalone evaluator supports arbitrary-precision integers, floats, booleans, None, strings, lists, immutable tuples, dictionaries and sets. It handles arithmetic, comparisons, short-circuit logic, conditionals, loops, lambdas with lexical capture and functions with defaults, keyword-only parameters and argument expansion. Assignments and loops can unpack nested targets. Builtins include `enumerate`, `zip`, `int`, `reversed`, `min`, `max` and stable `sorted` with callable keys. List and dictionary comprehensions accept multiple generators and filters.

Indexing and slicing strings use Bazel's UTF-16 code units. The [Go language specification](https://github.com/google/starlark-go/blob/master/doc/spec.md) uses byte offsets for strings, so generated comparisons of indexing and slicing use ASCII. Other dialect differences remain.

* Guest containers preserve aliases and cycles. Some cyclic comparisons differ from Bazel. Conversion of ranges preserves their bounds without allocating a list. Materializing a large result can still hit the guest size limit.
* The standalone host records local filegroups. Standalone depsets support all four traversal orders, require homogeneous, hashable elements, and enforce a 3,500-level depth limit and the guest traversal budget. Use Banda for Bazel providers, repository rules, toolchains and analysis. The [exact-package adapter](integration/bazel/BazelBuildEvaluator.java) uses Bazel’s real package bindings and values.
* Workspace mode uses Bazel's own parser, resolver and module loader. Truffle runs the resolved control flow and expressions, sharing primitive operations and the call binder with Bazel. The [workspace tests](integration/bazel/check-workspace) cover selected repositories, transitions, aspects and rules. They do not establish compatibility with every workspace or toolchain.
* Use trusted inputs. The standalone engine bounds call and load depth at 100 and counts host transfers across an evaluation. Hosts can override the default one-million-element budget with `maxHostElements()`. The [local package check](tools/check-packages) covers aliases, exclusions, cycles, subpackages and links inside the workspace. It has no general memory quota. The published timings cover small fixtures. See the [project checks](integration/native/README.md#project-and-command-checks) for broader coverage.

## License

Choose [Apache-2.0](LICENSE-APACHE) or [MIT](LICENSE-MIT) for original work in this repository. See [third-party notices](THIRD_PARTY.md) for upstream components and [CONTRIBUTING.md](CONTRIBUTING.md) to contribute.
