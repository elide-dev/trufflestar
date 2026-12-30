# How Banda runs Bazel natively

[Banda Preview 9](https://github.com/elide-dev/banda/releases/tag/v9.4.0-trufflestar.9)
builds a native server from [Bazel 9.4.0](https://github.com/bazelbuild/bazel/tree/ae695b6c4615882b8eb53c87ee9f324028f11776).
The C++ client starts the server once and reuses it across commands. Skyframe
still tracks dependencies and invalidates work. Bazel still resolves modules,
configures targets, schedules actions and talks to remote services.

## What gets compiled when

**At distribution build time**, [Elide’s GraalVM fork](https://github.com/elide-dev/graal/releases/tag/gvm-elide-25.7.0-elide.17)
compiles the Java server ahead of time with Native Image. The
[release build](../integration/native/README.md#optimized-build) profiles an
instrumented server through builds, queries and edits, then uses that profile
to compile the final executable. The server starts without HotSpot and retains
Shenandoah garbage collection, virtual threads and a Graal compiler for Starlark.
Individual build actions can still require a JDK.

**When a workspace loads**, Bazel parses and resolves Starlark. After Bazel
binds a function’s arguments, a [small change to `StarlarkFunction`](../integration/bazel/resolved.patch)
hands the frame and resolved body to [TruffleStar](../integration/bazel/TruffleEvaluator.java).
TruffleStar executes every Starlark body in Preview 9 using Bazel’s own values
and host APIs. Truffle initially interprets the nodes and compiles hot functions
to machine code. Skyframe can reuse a loaded package without running its macros again.
When an edit changes a resolved function, its new identity selects a
[new call target](../integration/bazel/README.md#workspace-execution).

## Where native libraries fit

On Apple silicon and glibc Linux x86-64, [Bemo](../integration/native/BemoTransport.java)
uses Rust for the local daemon’s TCP listener and event loops.
[Myna generates the C ABI bindings](https://github.com/elide-dev/bemo/blob/v0.7.0/docs/generated-seam.md)
that connect Native Image to Bemo’s static library. Netty and gRPC handle
HTTP/2 framing and flow control. Outbound execution and cache requests use
Bazel’s channel builders. Myna’s [ThinLTO integration](https://github.com/elide-dev/myna/blob/main/docs/thinlto.md)
describes how Rust and C/C++ bitcode link alongside a Native Image object.

[TruffleData](../integration/native/README.md#daemon-transport-and-serialization)
compiles the command protobuf schema into a plan for streaming stdout and
stderr. On Apple silicon and glibc Linux, Myna also binds TruffleData’s
[C++ JSON decoder](https://github.com/elide-dev/truffledata/blob/v0.30.0/json/native/api.cc)
for Starlark. The [LLVM toolchain](../integration/native/elide_llvm.py) applies
ThinLTO to the C++ client and eligible library inputs. Graal emits the server
machine code separately.

## Checking behavior and performance

- [Evaluator tests](../integration/bazel/ResolvedProgramTest.java) compare
  values, debugger events and error stacks against stock Bazel at each step
  limit. [Workspace tests](../integration/bazel/check-workspace) compare
  lockfiles, transitions, aspects and actions.
- [TruffleStar](../tools/fuzz) checks generated programs against starlark-go.
  [Bemo](https://github.com/elide-dev/bemo/blob/v0.7.0/docs/native-safety.md),
  [Myna](https://github.com/elide-dev/myna/blob/v0.30.0/.github/workflows/check.native.yml)
  and [TruffleData](https://github.com/elide-dev/truffledata/blob/v0.30.0/docs/FUZZING.md)
  document their component-level fuzzing and sanitizer coverage.
- [TruffleData CI](https://github.com/elide-dev/truffledata/actions/runs/52632183666/job/162873077700)
  runs `bazel test //...` with [Preview 9 pinned in Bazelisk](https://github.com/elide-dev/truffledata/blob/15e42655a5fd13efc5b6c4cd7570090dbbaf00f9/.bazeliskrc).
  Trusted builds use [remote execution and caching](https://github.com/elide-dev/truffledata/blob/15e42655a5fd13efc5b6c4cd7570090dbbaf00f9/.bazelrc#L47-L95).
  In that run Bazel configured 37,820 targets and reported 585 remote cache
  hits and 142 remote processes. All 147 tests passed, including 132 cached
  results. A separate [loopback test](../integration/native/remote)
  compares action digests, cache hits and failure behavior with stock Bazel.

The [Preview 9 results](https://github.com/elide-dev/banda/tree/main/benchmarks/preview-9/ci)
and [benchmark harness](../tools/upstream) separate fresh builds, edits and
unchanged rebuilds. Peak RSS is the highest sampled server memory during
the builds. Hot RSS measures what remains resident after a confirmed
collection and 12 idle seconds. Across ten local targets, hot RSS fell on all
ten and peak RSS rose on seven. The [third configuration](https://github.com/elide-dev/banda#adding-native-compilers)
also changes the compiler workers. These measurements do not establish
performance on a large, remote-cache-heavy graph.

[Try the native server with Bazelisk](https://github.com/elide-dev/banda#bazelisk)
or use the experimental [Cosmo bundle](../tools/banda/cosmo) for offline installation.

## Relation to upstream work

[@sluongng’s Native Image prototype](https://github.com/bazelbuild/bazel/pull/30282)
measured startup, loading and analysis across 30 revisions. In the
[Truffle interpreter discussion](https://github.com/bazelbuild/bazel/issues/31842#issuecomment-6280983626),
@jesses-canva suggested combining Truffle with Native Image. Preview 9
lets developers try that combination in an existing workspace. One
[question from the upstream discussion](https://github.com/bazelbuild/bazel/issues/7884#issuecomment-4981416429)
is how a native server compares with a warmed JVM on much larger graphs.

We can run the existing Skyframe and action execution code natively today.
Compiling the server ahead of time still leaves the build graph on a managed heap.
[Project Skymetal](https://github.com/bazelbuild/bazel/issues/32824) proposes
moving core types such as `PathFragment` into compact Rust storage. A future
experiment could integrate one such type into the native server and measure
peak RSS, CPU time and wall time on the same large, cache-heavy build before
and after the change. That would show how much one change contributes toward
Skymetal’s targets of at least 50% lower peak RSS and at least 25% lower
CPU and wall time. Preview 9 includes no Skymetal code.
