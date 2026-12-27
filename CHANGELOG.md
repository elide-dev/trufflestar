# Release notes

## Bazel 9.4.0 Preview 7 candidate

This candidate is under evaluation. [Preview 6](https://github.com/elide-dev/banda/releases/tag/v9.4.0-trufflestar.6) remains the published version.

- Updated the GraalVM SDK and Java libraries to Elide 25.7.0-elide.16, the GraalPy parser to 25.7.0-elide.16.2 and Elide LLVM to 2026.12.5.
- Extended TruffleStar to all resolved Starlark programs in workspace mode, including REPO.bazel and file and inline `cquery` formatters. The `.bzl` selector and built-in evaluator opt-out still work.
- Cached standalone call targets with guards for changing functions. In Banda, read local slots directly, reuse immutable literals and specialize integer addition. Keep Bazel’s step accounting and errors.
- Avoided a macOS volume metadata lookup on local mounts and a reflective protobuf scan on the native command path.
- Trained Banda's PGO build on the default workspace evaluator with both BUILD and module edits. The server retains Shenandoah, continuations, runtime compilation and lazy deoptimization. The daemon check now rebuilds with virtual-thread action execution.
- Reduced [median daemon RSS](integration/native/results/memory) from 597 to 268 MiB on the TruffleCEL edit benchmark on macOS ARM64. Shenandoah starts with smaller per-thread buffers. The local Bemo channel sizes its Netty allocator for two event loops.
- Added standalone EE and EE with PGO targets alongside CE. See the [CLI comparison](integration/native/results/release.md#standalone-cli) before selecting one.
- Added [CodSpeed profiling](tools/codspeed) for guest function calls, offline queries, warm builds and foreground daemon cycles. See the [evaluator and launcher results](integration/native/results/evaluator.md). Avoided repeated dictionary copies during indexed writes and eager allocation of ranges in comprehensions.
- Updated Banda to Bemo 0.7.0 and TruffleData 0.29.0. Compile the command RPC schema at build time and bind native JSON through Myna cells on [supported hosts](integration/native/README.md#daemon-transport-and-serialization).
- Export JSON directly into Starlark lists and dictionaries in one pass. Copy plain strings in bulk during encoding. Added [isolated CodSpeed comparisons](tools/codspeed#isolated-json-benchmark) with Bazel 9.4.0.
- Added an experimental [Cosmo bundle](tools/banda/cosmo) for published Banda payloads and a [Windows x64 qualification workflow](.github/workflows/windows.yml).
- Added benchmark controls for distribution defaults, previous releases and the built-in evaluator. On macOS arm64 an earlier candidate used less server memory than Preview 6 and finished the held-out edits sooner. The unchanged C++ build took 23% longer. [Full results and limitations](integration/native/results/release.md).
- Added the [Apache-2.0 OR MIT license choice](LICENSE) for original project work. Dependencies keep their own terms.

## Bazel 9.4.0 Preview 6

Fixed the [macOS memory pressure crash](https://github.com/elide-dev/banda/issues/3). See the [source](https://github.com/elide-dev/trufflestar/tree/v9.4.0-trufflestar.6) and [public distribution](https://github.com/elide-dev/banda/releases/tag/v9.4.0-trufflestar.6).
