# Constrained BUILD evaluation and Bazel action sandboxes

Use this opt-in mode with **reviewed Starlark and a trusted Bazel host**. GraalVM regulates guest access during one package's BUILD evaluation. Bazel separately chooses how to run build actions. Both layers still trust the repository, toolchains and host callbacks. Run untrusted workspaces inside a separately isolated build environment.

## Select one package

From the TruffleStar root, use a [native build](../native/README.md#build-and-run) containing this change. Put the startup properties before the command.

```sh
dist/bazel-native --batch \
  --host_jvm_args=-Dtrufflestar.package=//examples/catalog \
  --host_jvm_args=-Dtrufflestar.constrainPackage=true \
  --host_jvm_args=-Dtrufflestar.trace=true \
  query //examples/catalog:manual
```

Look for `TruffleStar evaluating` and then `TruffleStar constrained BUILD context` with the same BUILD path. The second message follows successful evaluation. A daemon can reuse an unchanged Skyframe package without evaluating it again.

[NativeBazel](../native/NativeBazel.java) accepts `true` or `false` for `trufflestar.constrainPackage` and requires a nonblank package when enabled. The [package loader](package-loading.patch) compares the canonical package identifier exactly. Supply a package name without a target or wildcard. A miss leaves the constrained path unused. Omit `constrainPackage` for the usual exact-package engine.

Use the package selector separately from [workspace and extension modes](README.md#workspace-and-extension-modes). Banda defaults to `trufflestar.workspace=true` when neither `trufflestar.package` nor `trufflestar.bzl` is set. Workspace mode and `trufflestar.bzl=true` run [resolved programs](TruffleEvaluator.java) on Bazel frames outside the Polyglot context. For Bazel's built-in evaluator, use `trufflestar.workspace=false` alone. The JVM overlay defaults to that evaluator.

## What the context controls

[BuildCache.constrained](../../src/main/java/dev/trufflestar/StarlarkEngine.java) sets [GraalVM's CONSTRAINED policy](https://www.graalvm.org/latest/security-guide/sandboxing/) on a dedicated Starlark engine and each fresh context. The engine ignores Polyglot system properties, including the usual immediate-compilation settings, and uses empty input and discarded output streams. The context disables host class access, mutable target mappings, direct file and socket I/O, environment access, native calls, guest-created processes and threads, cross-language access and value sharing.

The native daemon caches up to 128 source entries. Batch and JVM evaluations use a one-entry cache for the call. Each evaluation receives the current [BazelBuildEvaluator](BazelBuildEvaluator.java). Bazel resolves loads and supplies predeclared symbols, exported module values and Starlark-visible methods. In the [catalog](../../examples/catalog/BUILD.bazel), Bazel still performs `glob` and the loaded macro still declares real targets. Callbacks can change the package builder before an error, so the bridge never retries a failed evaluation.

## Three different counts

* [Execution.step](../../src/main/java/dev/trufflestar/Execution.java) checks interruption and charges statements and loop or comprehension iterations against the remaining `StarlarkThread` budget sampled at entry. The bridge adds guest steps back on exit, including failure. Host calls use Bazel's own accounting. The evaluators can charge different totals for the same source.
* Bazel 9.4.0 checks a positive `--max_computation_steps` [after package loading](https://github.com/bazelbuild/bazel/blob/ae695b6c4615882b8eb53c87ee9f324028f11776/src/main/java/com/google/devtools/build/lib/packages/PackageFactory.java#L380-L392). The [separate in-flight package limit](https://github.com/bazelbuild/bazel/blob/ae695b6c4615882b8eb53c87ee9f324028f11776/src/main/java/com/google/devtools/build/lib/packages/Package.java#L1070-L1098) defaults to `Long.MAX_VALUE` in open-source Bazel.
* The [source language](../../src/main/java/dev/trufflestar/Statement.java) exposes lazy `StatementTag` probes. A Polyglot embedder can opt into `ResourceLimits.Builder.statementLimit`. [The test](../../src/test/java/dev/trufflestar/StarLanguageTest.java) allows two statements at limit two and observes cancellation at one. Banda leaves this counter off. It does not count host work or resolved Bazel programs.

These counters provide no wall-time, CPU or heap guarantee. [Host virtual threads](../../src/test/java/dev/trufflestar/StarlarkEngineTest.java) can enter constrained contexts. [Elide 25.7.0-elide.17](https://github.com/elide-dev/graal/blob/gvm-elide-25.7.0-elide.17/truffle/src/com.oracle.truffle.polyglot/src/com/oracle/truffle/polyglot/PolyglotEngineImpl.java#L3063-L3096) treats this as experimental. Accessing caller frames for writing or materialization can pin a native virtual thread to its carrier. Isolated contexts are unsupported on virtual threads. This mode shares the server heap and provides neither `ISOLATED` nor `UNTRUSTED` protection.

## Verify both phases

```sh
integration/native/check-sandbox dist/bazel-native
```

The [offline check](../native/check-sandbox) builds a local `/bin/cp` action in separate batch output bases for workspace and constrained package modes. It checks evaluator traces, copied bytes and exactly one successful uncached spawn with the required execution-log runner. A separate constrained query must fail with Bazel's `--max_computation_steps=1` diagnostic.

The check requests `--spawn_strategy=darwin-sandbox` on macOS or `--spawn_strategy=linux-sandbox` on Linux. If the host lacks Linux namespaces, explicitly passing `--strategy processwrapper-sandbox` tests the weaker symlink-based runner. Bazel's generic `sandboxed` strategy can select that runner automatically. See [Bazel sandboxing](https://bazel.build/docs/sandboxing) for platform limits, including visibility of host files by absolute path.

Future enforcement belongs where Bazel grants access. Restrict repository downloads and repository-rule execution during dependency resolution, authorize host operations at the package bridge, and require approved spawn and worker strategies at execution. Test each policy independently, including denial and fallback behavior.
