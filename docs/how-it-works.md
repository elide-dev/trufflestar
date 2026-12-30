# How TruffleStar works

[README](../README.md) · [Standalone and embedding](standalone.md) · [Tools](tools.md) · [How Bazel runs natively](native-bazel.md)

A Starlark program becomes a tree of [statement](../src/main/java/dev/trufflestar/Statement.java) and [expression](../src/main/java/dev/trufflestar/Expression.java) nodes that Truffle executes. The same engine runs behind three entry points.

## Entry points

| Entry point | Who parses and resolves | What TruffleStar executes |
| --- | --- | --- |
| Banda or the JVM overlay | Bazel | Every resolved function body in the workspace, including external repositories, module files and analysis callbacks |
| `--host_jvm_args=-Dtrufflestar.package=//app` | TruffleStar’s PEG frontend for that one BUILD file | That BUILD file through the [Bazel host adapter](../integration/bazel/BazelBuildEvaluator.java). Everything else stays on the resolved path. |
| Standalone CLI, **Debug Current File** or an embedding | TruffleStar’s PEG frontend | The whole program with the [local package host](../src/main/java/dev/trufflestar/PackageHost.java) or your own |

## Design

- **It works on Bazel’s own values.** In workspace mode there is no conversion layer. Nodes read Bazel’s frame slots, call Bazel’s argument binder and use Bazel’s operators, so providers, labels, depsets and `select()` behave as they do in stock Bazel.
- **It keeps prepared functions across builds.** [ResolvedProgram](../src/main/java/dev/trufflestar/ResolvedProgram.java) retains up to 512 call targets keyed by Bazel’s resolved function identity. The [package cache](../src/main/java/dev/trufflestar/StarlarkEngine.java) shares one Truffle engine and keeps up to 128 parsed BUILD programs. Each evaluation still gets a fresh context.
- **It specializes the common shapes.** Adding two 32-bit integers is a widened add, with Bazel’s arbitrary-precision arithmetic as the fallback. A loop or an unfiltered list comprehension over a range uses indexed iteration with direct local writes. A list of string literals is one node with a private template.
- **It keeps Bazel’s accounting.** Nodes count the same execution steps and report the same source locations. The [parity test](../integration/bazel/ResolvedProgramTest.java) compares values, debugger events and error stacks with stock Bazel at every step cutoff, including interruptions.

The [standalone frontend](../src/main/java/dev/trufflestar/Frontend.java) reuses GraalPython’s generated PEG parser, specialized for Starlark at build time. [Lowering](../src/main/java/dev/trufflestar/Lowering.java) resolves local slots, validates scopes and rejects unsupported syntax before anything runs.

## How Banda runs Starlark

**TruffleStar is the only Starlark evaluator in Banda Preview 10.** The [native server and JVM overlay](../integration/bazel#which-evaluator-runs) run BUILD files, extensions, repository rules, module files, analysis callbacks and `cquery` formatters on TruffleStar. Bazel supplies the parser, resolver, argument binder and host APIs. Skyframe owns caching and invalidation.

To see which functions run, put `--host_jvm_args=-Dtrufflestar.trace=true` before the command. A cache hit can skip evaluation. To compare against Bazel’s interpreter, run an upstream Bazel binary in a separate output base or use the [workspace check](../integration/bazel/check-workspace).

The optional `--host_jvm_args=-Dtrufflestar.package=//examples/catalog` switches one BUILD file to TruffleStar’s standalone PEG frontend. Its loaded modules and all other packages continue through [TruffleStar’s resolved nodes](../integration/bazel/TruffleEvaluator.java). The [constrained context](../integration/bazel/sandbox.md) applies only to that BUILD file.

[Published Preview 8](https://github.com/elide-dev/trufflestar/tree/v9.4.0-trufflestar.8/integration/bazel#which-evaluator-runs) still includes an evaluator switch. Preview 10 ignores the old `trufflestar.workspace` and `trufflestar.bzl` properties.

## What ships in Banda

The evaluator is one of six components. Each one replaces a specific cost in the Bazel server and leaves the rest of Bazel alone.

| Component | Role in Preview 10 |
| --- | --- |
| [TruffleStar](../integration/bazel#which-evaluator-runs) | Executes resolved Starlark statements and expressions directly |
| [Elide’s GraalVM fork 25.7.0-elide.20](https://github.com/elide-dev/graal/releases/tag/gvm-elide-25.7.0-elide.20) | Builds the profile-guided Native Image server with Shenandoah and virtual threads |
| [Elide LLVM 2026.12.5](https://github.com/elide-dev/toolchain/releases/tag/v2026.12.5) | Supplies Clang, LLD and target libraries. The C++ client uses ThinLTO. The server links [Unix JNI and Zstandard](../integration/native/README.md#static-jni) statically. |
| [TruffleData 0.30.0](https://github.com/elide-dev/truffledata/tree/v0.30.0) | Compiles the Bazel command schema into a [build-time plan](../integration/native/protobuf/GenerateRunResponsePlan.java) for streaming stdout and stderr on all four distributions |
| [Myna 0.30.0](https://github.com/elide-dev/myna/tree/v0.30.0) | Binds TruffleData’s native JSON decoder through Truffle cells on Apple silicon and glibc Linux. Static musl uses Bazel’s decoder. |
| [Bemo 0.7.0](https://github.com/elide-dev/bemo/tree/v0.7.0) | Handles local daemon sockets on Apple silicon and glibc Linux x86-64. Bazel still manages remote cache and execution connections. |

See the [build pins](../MODULE.bazel), [compiler checks](../integration/native/elide_llvm.py) and [transport and serialization guide](../integration/native/README.md#daemon-transport-and-serialization). The [platform matrix](../integration/native/platforms/README.md) tracks all six host combinations and [CPU requirements](../integration/native/platforms/README.md#cpu-targets). The experimental [Banda Cosmo bundle](../tools/banda/cosmo) carries three Preview 10 executables for offline installation on Apple silicon and glibc Linux.

## Why build on Bazel

Skyframe already knows which work an edit invalidates. Bazel’s executor already knows how to run the remaining actions locally or remotely. We wanted to keep that code and see how much of the cost of running it we could remove.

- **Bazel stays the reference.** The [entry patch](../integration/bazel/resolved.patch) is 30 lines. It calls TruffleStar from `StarlarkFunction` after Bazel has parsed, resolved and bound the call. All the patches against Bazel 9.4.0 total about 1,500 lines across 20 files.
- **We compare behavior with stock Bazel.** The [workspace check](../integration/bazel/check-workspace) compares query output, lockfiles, transitions, aspects, actions and error stacks with Bazel’s interpreter classes removed from the server JAR. The [upstream suite](../tools/upstream) checks matching class and object bytes on ten targets with the same compilers.
- **New Bazel releases are a rebase.** The same overlay has been adapted to [Bazel 7.7.3, 8.9.0 and 10.0.0rc5](../integration/native/platforms/README.md#bazel-version-qualification) and built natively.

See [where Rust fits and what could carry over from Skymetal](native-bazel.md#relation-to-upstream-work).

## Build Banda from source

Use Bazelisk or Bazel 9.4.0, Python 3.9+ and the host C/C++ build tools. Linux glibc builders also need `libc++-dev` and `libc++abi-dev` for the [TruffleData JSON backend](../integration/native/README.md#daemon-transport-and-serialization). These commands build a self-extracting executable in a temporary tree. The script checks Shenandoah, compares queries with stock Bazel and runs a configurable `genrule` before saving the executable.

```sh
curl -fLsS https://codeload.github.com/bazelbuild/bazel/tar.gz/ae695b6c4615882b8eb53c87ee9f324028f11776 \
  -o /tmp/bazel-9.4.0.tar.gz
echo '0bd83cdc816029fc2fb999be1c1ffff4bc1efc819ea27e28839412231fb237b6  /tmp/bazel-9.4.0.tar.gz' | shasum -a 256 -c -
integration/native/build-bazel --bazel-archive /tmp/bazel-9.4.0.tar.gz
```

From the TruffleStar root, load the [catalog](../examples/catalog/BUILD.bazel) through the new executable.

```sh
./dist/bazel-native \
  --host_jvm_args=-Dtrufflestar.package=//examples/catalog \
  query --output=build //examples/catalog:all
```

Look for `TruffleStar evaluating` and four filegroups. The native executable starts a persistent Bazel server with Shenandoah. Pass `--batch` to run a single command in a fresh process. Keep startup options consistent across commands to reuse the server.

The default build uses CE. For the optimized build with PGO and ThinLTO, follow the [release instructions](../integration/native/README.md#optimized-build). If your usual `bazel` is Banda, [set `BANDA_STOCK_BAZEL`](../integration/native/README.md#build-and-run) when building or running parity checks. The separate [JVM distribution](../integration/bazel/README.md) supports a faster development workflow.
