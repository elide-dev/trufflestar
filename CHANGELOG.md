# Release notes

## Bazel 9.4.0 Preview 11

- Native macOS and Linux builds default to a 512 MiB heap and compact Shenandoah heuristics in both batch and daemon mode. Override them independently with `--host_jvm_args=-Xmx2g` and `--host_jvm_args=-XX:ShenandoahGCHeuristics=adaptive` before the command.
- Added a quick native development build and an option to reuse a matching client.

## Bazel 9.4.0 Preview 10

- Updated GraalVM, Truffle and the GraalPy parser to [Elide 25.7.0-elide.20](https://github.com/elide-dev/graal/releases/tag/gvm-elide-25.7.0-elide.20). The VS Code extension 0.1.2 uses the same libraries.
- Enabled Shenandoah’s `adaptive-svm` mode for macOS and Linux in training and release images.
- Updated the Cosmo install instructions to grant the owner read and execute access. CI now checks a direct Bash launch on each bundled platform.

## Bazel 9.4.0 Preview 9

[Install Banda](https://github.com/elide-dev/banda#install-preview-9) · [Download the VS Code extension](https://github.com/elide-dev/trufflestar/releases/download/v9.4.0-trufflestar.9/trufflestar-0.1.1.vsix) · [Compare the evaluators](integration/bazel#which-evaluator-runs)

- TruffleStar now runs all Starlark in Banda and the JVM overlay. Builds exclude Bazel’s interpreter. Legacy workspace and extension selectors are ignored. Use a separate stock Bazel binary for comparisons.
- TruffleStar 0.1.1 for VS Code uses Elide 1.7.0-rc.4 for frozen npm installs and bundling. The upstream compiler benchmarks use the same release.
- The root project compiles Java with Elide on Apple silicon and Linux x86-64 and ARM64. Downstream Bazel modules retain their own toolchains.

## Bazel 9.4.0 Preview 8

[Install Banda](https://github.com/elide-dev/banda/tree/v9.4.0-trufflestar.8#install-preview-8) · [Native builds](integration/native) · [Run the benchmarks](tools/upstream)

- **Less compiler work during workspace loading.** Banda now waits for a first-tier Truffle compilation threshold of 5,000 in workspace and `.bzl` mode. Skyframe often reuses the result before the macro runs again. To compare with Preview 7, set `--host_jvm_args=-Dpolyglot.engine.FirstTierCompilationThreshold=400` before the command.
- **Better code for hot conditionals.** TruffleStar keeps the two branches of `if` statements and conditional expressions separate during compilation. The [JIT test](tools/check-jit) requires optimized machine code and checks the result.
- Fixed a [shutdown race](integration/native/PidShutdownTest.java) between the Bazel PID watcher and cleanup hooks that could interrupt profile writes.
- The [upstream benchmarks](tools/upstream#post-gc-rss-and-peak-rss) now cover C and C++ alongside Java and Kotlin. They report peak Bazel server RSS and settled RSS after a confirmed collection and 12 idle seconds for both stock and Banda.
- Added opt-in [native qualification](integration/native/platforms#bazel-version-qualification) for Bazel 7.7.3, 8.9.0 and 10.0.0rc5. The four downloadable packages use Bazel 9.4.0.
- The [VS Code extension](editors/vscode) remains at 0.1.0. It includes the language server and debugger and can register [Banda MCP](integration/native/mcp) for a trusted workspace.

## Bazel 9.4.0 Preview 7

[Install Banda](https://github.com/elide-dev/banda#install-preview-7) · [Download the VS Code extension](https://github.com/elide-dev/trufflestar/releases/download/v9.4.0-trufflestar.7/trufflestar-0.1.0.vsix) · [Compare the release binaries](https://github.com/elide-dev/banda/tree/v9.4.0-trufflestar.7/benchmarks/preview-7)

- TruffleStar now runs selected resolved Starlark bodies directly. [Workspace tests](integration/bazel/check-workspace) exercise the backend with Bazel’s interpreter unavailable. Bazel still supplies parsing, name resolution, call binding and host operations.
- The standalone evaluator supports sets, `print`, `struct`, `depset`, closures and nested functions. Experimental type syntax is opt-in and does not enforce types. The [feature checks](integration/bazel/check-features) compare the standalone package host, Banda and upstream Bazel.

- Added a [VS Code extension](editors/vscode) with a bundled language server, a Truffle statement debugger, inline BUILD actions and optional Banda, Bazel and Tern integration. Banda automatically displays [build and query dashboards](integration/native/tern) in interactive Tern panes with the Bazel plugin.
- Skipped unnecessary private index writes in [compact range comprehensions](integration/native/results/instructions/launcher.md#skipping-intermediate-index-writes). The standalone loop retired 31% fewer instructions in 60 paired runs on Apple silicon.
- Added an optional [TruffleStar language server](README.md#use-trufflestar-in-an-editor) with syntax diagnostics, completion, hover, symbols and same-document definitions.
- Added [`bazel mcp`](integration/native/mcp) (also available as `banda mcp`) for trusted local clients. Fifteen tools share the existing Bazel daemon. The [benchmark](integration/native/mcp/bench) includes initialization, command output and closing the session.
- Reduced the [Banda launcher](integration/native/results/instructions/launcher.md) delay when a new server becomes ready. Quiet commands skip time zone setup for logging. Debug and gRPC diagnostic modes keep their existing setup.
- Limited [symlink workers](integration/native/README.md#incremental-builds) to eight per build, skipped clean action-cache journal writes and grouped string-only lists and tuples in resolved Starlark. The [Java and Kotlin comparisons](integration/native/results/upstream) check class bytes against stock.
- Reduced standalone TruffleStar allocations in [range comprehensions and function calls](integration/native/results/instructions/launcher.md#standalone-trufflestar). The evaluator keeps per-iteration step and interruption checks, recursion errors and instrumented returns.
- Added [constrained BUILD evaluation](integration/bazel/sandbox.md) for one explicitly selected package and Truffle statement probes for the standalone language. A new check verifies the Bazel sandbox used to run an action.
- Tuned [Netty release settings](integration/native/README.md#netty-release-settings) and added a native memory comparison for the Bemo preview. Diagnostic daemons can override leak tracking at startup.
- Disabled assertions in optimized native builds, dropped two direct macOS client dependencies and added [optional fixed-address linking](integration/native/README.md#executable-startup) for Linux.
- Fixed a macOS daemon crash when the suspension monitor delivered a resume event. The [daemon check](integration/native/check-daemon) now sends `SIGCONT` to its private server before editing a loaded module.
- Linked [Unix JNI and Zstandard](integration/native/README.md#static-jni) into the optimized Elide LLVM server on Apple silicon and Linux. The native check writes a compact execution log with both library extraction paths blocked.
- Preallocated bounded single-range list comprehensions in standalone TruffleStar. Added [CodSpeed comparisons](integration/native/results/instructions/profile-guided.md), an opt-in Bemo gzip path for small JSON profiles, and offline [digest](integration/native/check-digests) and [gRPC TLS](integration/native/check-tls) checks.
- Updated the GraalVM SDK, Java libraries and GraalPy parser to [Elide 25.7.0-elide.17](https://github.com/elide-dev/graal/releases/tag/gvm-elide-25.7.0-elide.17) and Elide LLVM to 2026.12.5.
- Extended TruffleStar to all resolved Starlark programs in workspace mode, including REPO.bazel and file and inline `cquery` formatters. The `.bzl` selector and built-in evaluator opt-out still work.
- Changed [Skyframe filesystem checks](integration/native/README.md#incremental-builds) to use up to eight host CPUs by default. Set `--experimental_fsvc_threads=200` for Bazel 9.4.0's previous limit. Added [CodSpeed comparisons](tools/codspeed#daemon-experiments) for worker counts, file watching, cold servers and disk-cache hits.
- On macOS, Banda now uses [Skyframe scans](integration/native/darwin-scan.patch) even with `--watchfs`. Rapid local renames could leave a glob result stale after a successful build.
- Kept top-level `MODULE.bazel` programs out of the shared Truffle target cache. Specialized range loops and list comprehensions over local slots. Standalone `for` loops now visit a range lazily, including when they exit early.
- Added a [disk-cache experiment](integration/native/disk_cache) that reuses successful timestamp updates for repeated content within a single output tree. It remains off by default. New installation tests cover reuse, corruption detection and repair.
- Cached standalone call targets with guards for changing functions. In Banda, read local slots directly, reuse immutable literals and specialize integer addition. Keep Bazel’s step accounting and errors.
- Delayed sorting the project flag catalog until a project needs it and removed temporary wrappers from option validation. [Offline project tests](integration/native/check-project-options) cover successful and rejected configurations.
- Reused [unchanged workspace symlinks](integration/native/README.md#workspace-symlinks) on Unix. Banda checks the names and raw targets on every build and repairs damaged entries.
- Avoided a macOS volume metadata lookup on local mounts and a reflective protobuf scan on the native command path.
- Trained Banda's PGO build on the default workspace evaluator with both BUILD and module edits. The server retains Shenandoah, continuations, runtime compilation and lazy deoptimization. The daemon check now rebuilds with virtual-thread action execution.
- Reduced [median daemon RSS](integration/native/results/memory) from 597 to 268 MiB on the TruffleCEL edit benchmark on macOS ARM64. Shenandoah starts with smaller per-thread buffers. The local Bemo channel sizes its Netty allocator for two event loops. The [latest .17 build](integration/native/results/instructions) measured 233 MiB against 446 MiB for stock Bazel.
- Added standalone EE and EE with PGO targets alongside CE. See the [CLI comparison](integration/native/results/release.md#standalone-cli) before selecting one.
- Added [CodSpeed profiling](tools/codspeed) for guest function calls, offline queries, warm builds and foreground daemon cycles. See the [evaluator and launcher results](integration/native/results/evaluator.md). Avoided repeated dictionary copies during indexed writes and eager allocation of ranges in comprehensions. [Reused small range indices](integration/native/results/instructions/standalone.md) on the standalone evaluator.
- Added an [experimental Bemo build](integration/native/README.md#experimental-bemo-transport) with command-scoped mimalloc buffers, native HTTP/2 DATA header parsing and allocation counters.
- Updated Banda to Bemo 0.7.0 and TruffleData 0.30.0. Banda compiles the command RPC schema at build time and binds native JSON through Myna cells on [supported hosts](integration/native/README.md#daemon-transport-and-serialization).
- Export JSON directly into Starlark lists and dictionaries in one pass. Copy plain strings in bulk during encoding. Added [isolated CodSpeed comparisons](tools/codspeed#isolated-json-benchmark) with Bazel 9.4.0.
- Added an experimental [Cosmo bundle](tools/banda/cosmo) for published Banda payloads and a [Windows x64 qualification workflow](.github/workflows/windows.yml).
- Added benchmark controls for distribution defaults, previous releases and the built-in evaluator. On macOS arm64 an earlier candidate used less server memory than Preview 6 and finished the held-out edits sooner. The unchanged C++ build took 23% longer. [Full results and limitations](integration/native/results/release.md).
- Added the [Apache-2.0 OR MIT license choice](LICENSE) for original project work. Dependencies keep their own terms.

## Bazel 9.4.0 Preview 6

Fixed the [macOS memory pressure crash](https://github.com/elide-dev/banda/issues/3). See the [source](https://github.com/elide-dev/trufflestar/tree/v9.4.0-trufflestar.6) and [public distribution](https://github.com/elide-dev/banda/releases/tag/v9.4.0-trufflestar.6).
