# Native Bazel with the Truffle JIT

This build produces one executable for the host. Bazel's C++ client extracts an ahead-of-time compiled Bazel server and the usual embedded tools, then runs the server in batch mode. The server enters Bazel's real `Bazel.main`. It includes Shenandoah and the Graal compiler that Truffle uses to generate machine code at runtime. The package omits the server JAR and the embedded JDK. Individual build actions can still require Java or other toolchains.

## Build and run

Use the [Bazel 9.3.3 source archive and checksum](../../README.md#try-it-inside-bazel). Build on a machine with Bazelisk or Bazel 9.3.3, Python 3.9+, `patch`, `tar`, and a local C/C++ toolchain. Use trusted sources and a temporary directory with room for the Bazel checkout, external dependencies, compiler and intermediates. Native Image uses up to 10 GiB of Java heap and seven compiler threads. The build downloads the pinned Elide distribution through `//:elide_jdk`.

```sh
integration/native/build-bazel --bazel-archive /tmp/bazel-9.3.3.tar.gz --output dist/bazel-native
./dist/bazel-native --host_jvm_args=-XX:+PrintGC version
./dist/bazel-native --host_jvm_args=-Dtrufflestar.package=//examples/catalog \
  query --output=build //examples/catalog:all
```

The script writes the destination only after verification. Use a separate `--output_base` to keep this batch client independent of an existing Bazel daemon in the same workspace.

## Trace compilation

```sh
tools/check-jit --native-bazel dist/bazel-native
./dist/bazel-native --host_jvm_args=-Dtrufflestar.package=//examples/catalog \
  --host_jvm_args=-Dpolyglot.engine.TraceCompilationDetails=true \
  --host_jvm_args=-Dpolyglot.log.file="$PWD/dist/catalog-jit.log" \
  query //examples/catalog:all
```

Look for `opt done`, `Statement.FileRoot`, `Tier 2`, a positive `CodeSize` and the BUILD source path. The [JIT test](../../tools/check-jit) loads a constant from a real `.bzl` module and computes the target name with a filtered comprehension of 10,000 items. It checks the result and rejects failed compilation, invalidation or deoptimization of this single-use program. The separate standalone CLI test heats a guest function with 10,000 calls.

[NativeBazel](NativeBazel.java) enables synchronous compilation on the first invocation of an opted-in BUILD root. This makes the compiler observable even when Skyframe evaluates a file once. It can cost more than interpretation for small packages. Pass `--host_jvm_args=-Dpolyglot.engine.CompileImmediately=false` to use Truffle's usual thresholds. The [package selection and evaluation contract](../bazel/README.md) applies to both distributions. Bazel still evaluates loaded `.bzl` modules itself and owns analysis and execution. Omit `-Dtrufflestar.package` to use Bazel's evaluator for all packages.

## Compare cold and warm builds

```sh
tools/bench-build --runs 5 --json dist/build-times.json
```

The [benchmark](../../tools/bench-build) generates a standalone `rules_cc` project with a C++ library and a binary. It compares stock Bazel with and without its daemon, native Bazel with the built-in evaluator, and native Bazel with TruffleStar in interpreter and JIT modes. Use `--stock /path/to/bazel` to time the release binary directly if your `bazel` command runs through Bazelisk.

Cold starts with a fresh output base. The installations, dependency downloads and OS caches are shared. Warm repeats the same build without changing the sources. Only the daemon keeps its in-memory state. The benchmark rotates the order each round and reports median process wall time. It checks the compiler and linker actions, runs the resulting executable outside the timer and verifies tier 2 compilation in an untimed build.

## How the build works

1. [build-bazel](build-bazel) checks the installed Bazel version and patches a temporary copy of the matching source tree. It compiles the modified Java classes and the [adapter](../bazel/BazelBuildEvaluator.java) against Bazel's release `A-server.jar`. These classes precede that archive on the Native Image classpath. Keeping the Truffle runtime JARs separate preserves their module descriptors.
2. The Native Image agent observes stock Bazel running `query`, `build`, `info` and `version` in a disposable workspace. [Additional registrations](metadata.py) cover reflection, protobuf messages, JNI and resources. The [server patch](server.patch) handles an absent `java.home` and lets Native Image register the tar reader's charset while generating its private marker at runtime.
3. Native Image compiles the combined server with `--gc=shenandoah` and `-H:-SupportCompileInIsolates`. The [client patch](client.patch) launches the extracted server directly. The build compiles `//src/main/cpp:client` and appends a ZIP with an installation key derived from its contents.
4. [check](check) inspects that ZIP, runs the binary with a missing `JAVA_HOME`, checks the GC log and JIT, compares queries against stock Bazel, builds the examples and runs a configurable `genrule`. It also checks that an evaluation error after registering a rule carries the original location. Run it again with `integration/native/check dist/bazel-native`.

The Native Image work draws on [Bazel PR 30282](https://github.com/bazelbuild/bazel/pull/30282), its [9.3 port](https://github.com/wayvz-io/bazel/pull/1) and the upstream discussions of [charset registration](https://github.com/bazelbuild/bazel/pull/30284) and [Java runtime discovery](https://github.com/bazelbuild/bazel/pull/30286).

## Current limits

* Tested on macOS arm64. The packaged client forces batch mode. There is no persistent Skyframe cache or cross-command JIT warmup.
* `--host_jvm_args` accepts Native Image runtime properties and memory options. JVM debugging, a replacement server JDK and extra classpath entries are unsupported. The client rejects VM-shaped command arguments, including after `run --`, because the runtime can consume them before Bazel sees them.
* This is an experimental build. The agent trace covers a small set of commands. Other rules, plugins, repository fetches and remote services can require more metadata. Check the [language limits](../../README.md#limits) before opting a package in.
