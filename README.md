# TruffleStar

TruffleStar runs Starlark on GraalVM's Truffle framework. Use it as a [Java library](#embed-the-engine), a [standalone evaluator](#run-standalone) or the Starlark runtime in [Banda](https://github.com/elide-dev/banda), a native build of Bazel. The project is experimental. Check [known limits](#limits) before trying an existing workspace.

## Quick start

With [Bazelisk](https://github.com/bazelbuild/bazelisk) installed as `bazel`, run these from the repository root. Bazel downloads the pinned Java toolchain. No GraalVM installation or remote build account is required.

```sh
bazel --nohome_rc test //... --config=local
bazel --nohome_rc run --config=local //:trufflestar -- --package . examples/catalog
```

The catalog prints four filegroups. See the [expected output](#run-standalone), [compatibility ledger](LEDGER.md) and [verification guide](tools/VERIFY.md). The [CodSpeed guide](tools/codspeed) covers workloads, flamegraphs and the dictionary optimization.

## Use TruffleStar in an editor

Download [TruffleStar 0.1.0 for VS Code](https://github.com/elide-dev/trufflestar/releases/download/v9.4.0-trufflestar.7/trufflestar-0.1.0.vsix) and run `code --install-extension trufflestar-0.1.0.vsix`. The [extension](editors/vscode) bundles a language server and standalone debugger for Java 25+. Open a BUILD file and click **TruffleStar → Check Workspace**. Follow `load()` aliases to their declarations, complete labels and run individual targets from the Testing view. Use **Debug Current File** for the local evaluator or [Debug Build with Banda](editors/vscode#debug-a-banda-build) for real package loading and analysis. The extension recognizes [Banda](https://github.com/elide-dev/banda) installed as `bazel` and supports build diagnostics, MCP and [Tern dashboards](integration/native/tern).

### Use the language server directly

Build the optional JVM language server once, then configure your editor to launch the absolute path printed below with the argument `--stdio`. Keep the Bazel runfiles beside the launcher. Use the `starlark` language ID for `BUILD`, `BUILD.bazel`, `MODULE.bazel`, `*.bzl` and `*.star` buffers.

```sh
bazel --nohome_rc build --config=local //:trufflestar_lsp
printf '%s\n' "$PWD/bazel-bin/trufflestar_lsp"
```

The server uses the TruffleStar parser on the text in your editor. It reports syntax errors, suggests names in scope and built-ins, displays signatures and docstrings on hover, lists symbols and jumps to definitions in the same document. A loaded name points to its local import. The server never executes the buffer, resolves external modules or runs Bazel. Use [Banda's MCP tools](integration/native/mcp) for queries against a real workspace.

The [LSP 3.17](https://microsoft.github.io/language-server-protocol/specifications/lsp/3.17/specification/) endpoint uses UTF-8 messages with byte-counted `Content-Length` framing, full-document changes and UTF-16 positions. It accepts 64 open buffers, up to 1,048,576 UTF-16 code units each and 8 MiB per message. The next full edit can recover from syntax errors or an oversized document. Run `bazel test --config=local //:editor_test //:lsp_test` to check the parser integration and transport.

## Try it inside Bazel

[Install Banda Preview 7](https://github.com/elide-dev/banda#install-preview-7) for Bazel 9.4.0 on Apple silicon or Linux arm64 and x86-64. [Benchmarks and reproduction steps](https://github.com/elide-dev/banda/tree/v9.4.0-trufflestar.7/benchmarks/preview-7) compare the published binaries with stock Bazel and Preview 6 on first builds, repeated builds and edits.

Banda normally runs as `bazel`, including through Bazelisk or mise. When `bazel --version` reports `bazel 9.4.0-trufflestar.7`, you can use [`bazel mcp`](integration/native/mcp) and automatic [Tern dashboards](integration/native/tern). The `banda` executable name works too.

If your usual `bazel` is Banda, [set `BANDA_STOCK_BAZEL`](integration/native/README.md#build-and-run) when building the native distribution or running parity checks.

In a development build on a small TruffleCEL target on macOS ARM64, [median elapsed time fell 56%, instructions fell 64% and daemon RSS fell 54%](integration/native/results/instructions/launcher.md#latest-trufflecel-comparison) against stock Bazel across 180 paired commands. See the [memory experiments](integration/native/results/memory) and [standalone TruffleStar profiles](integration/native/results/instructions/launcher.md#standalone-trufflestar).

The [upstream Java and Kotlin suite](tools/upstream) compares stock Bazel, Banda and Banda with Elide on Flogger, Dagger, TruffleCEL, Guice and Closure Compiler. The [macOS results](integration/native/results/upstream) include first builds, incremental edits, unchanged rebuilds and peak RSS for the server and its workers. The [worker comparison](integration/native/results/upstream/workers.md) holds Banda and Elide fixed and changes compiler settings and setup.

[Preview 7](https://github.com/elide-dev/trufflestar/tree/v9.4.0-trufflestar.7) uses TruffleStar by default in native Bazel. See the [release notes](CHANGELOG.md) for changes since Preview 6. To compare with Bazel's built-in evaluator, pass `--host_jvm_args=-Dtrufflestar.workspace=false` before the command. The [JVM overlay](integration/bazel/README.md) requires an explicit selector.

| Startup property | Scope |
| --- | --- |
| `--host_jvm_args=-Dtrufflestar.workspace=true` | All resolved Starlark programs, including external repositories, REPO.bazel and cquery formatters |
| `--host_jvm_args=-Dtrufflestar.bzl=true` | Loaded .bzl modules and their functions, including analysis and repository callbacks |
| `--host_jvm_args=-Dtrufflestar.package=//examples/catalog` | One exact BUILD package using the GraalPython-derived parser |

The [workspace backend](integration/bazel/TruffleEvaluator.java) lowers Bazel's resolved syntax into Truffle nodes. Skyframe owns dependency discovery and invalidation. Bazel supplies function frames, primitive operations, builtins, module identity and freezing. The standalone interpreter and exact-package mode use the separate PEG frontend. Results for one frontend do not establish coverage of the other.

The [platform matrix](integration/native/platforms/README.md) tracks native builds for all six host combinations and [CPU requirements](integration/native/platforms/README.md#cpu-targets). The optional [Bazel 7 through 10 RC checks](integration/native/platforms/README.md#bazel-version-qualification) are disabled by default. The experimental [Banda Cosmo bundle](tools/banda/cosmo) carries the three available Preview 6 executables offline. TruffleStar itself ships as a library. Its CLI is for development and measurement.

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

[MODULE.bazel](MODULE.bazel) pins the [Elide GraalVM 25.7.0-elide.17 release](https://github.com/elide-dev/graal/releases/tag/gvm-elide-25.7.0-elide.17), the matching Maven artifacts and [GraalPython revision](https://github.com/elide-dev/graalpython/tree/23ef5824c8fed29d91145a3caf0f7aa77905685d). The optional `//:elide_jdk` (CE) and `//:elide_ee_jdk` (EE) targets select checksummed distributions for macOS arm64, Linux x86-64 or Linux arm64. The [Native Image rule](native.bzl) uses the individual runtime jars so GraalVM can read their module descriptors. It enables Truffle runtime compilation and builds in Shenandoah with the default SATB mode. Linking requires a local C toolchain. The standalone native CLI has been tested on macOS arm64.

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
