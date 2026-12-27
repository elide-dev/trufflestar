# Contributing to TruffleStar

Use Bazelisk, Python 3.11+, Go 1.25+ and a C/C++ toolchain. A normal checkout is enough for the engine and native build. The optional `banda` submodule contains distribution documentation and historical benchmarks.

The root build uses Elide 1.7.0-rc.4 for Java 21 on Linux x86-64, Linux ARM64 and Apple silicon. Bazel downloads the compiler. A clean compile prints `[elide-javabuilder] ELIDE`. If you see a stock retry, run `bazel build --experimental_java_classpath=off //:starlark` to surface the full diagnostic. Projects that depend on TruffleStar keep their own toolchains.

1. Reproduce the issue with the smallest BUILD, .bzl or standalone input you can share. Identify the evaluator mode, OS, architecture and Bazel version.
2. Add a regression case alongside the affected code. See the [compatibility ledger](LEDGER.md) for gaps and the [corpus guide](tools/corpus/README.md) for changes to parsing.
3. Run `bazel --nohome_rc test //... --config=local` and [`tools/verify`](tools/VERIFY.md). For native changes, include the [build configuration and relevant native checks](integration/native/README.md).
4. Include the commands and results in your pull request. For performance changes, attach raw samples and report regressions as well as improvements. Keep profiles, symbol maps and machine-specific logs out of Git.

Contributions of original work are offered under both [Apache-2.0](LICENSE-APACHE) and [MIT](LICENSE-MIT), so recipients can choose either. Identify third-party sources and preserve their notices.
