# Native Bazel with the Truffle JIT

This build produces one executable for the host. Bazel's C++ client extracts an ahead-of-time compiled Bazel server and the usual embedded tools. It starts the server once per output base and sends commands over Bazel's normal gRPC connection. The server enters `Bazel.main` and includes Shenandoah and the Graal compiler that Truffle uses to generate machine code at runtime. The package omits the server JAR and the embedded JDK. Individual build actions can still require Java or other toolchains.

[TruffleStar](../bazel/README.md#which-evaluator-runs) runs every resolved Starlark program with Bazel’s parser and binder. The builder removes the stock evaluator from the Native Image input and checks the release symbols before stripping. [Published Preview 8](https://github.com/elide-dev/trufflestar/tree/v9.4.0-trufflestar.8/integration/bazel) predates that change. The [release revision](version.py) is independent of the pinned upstream Bazel version. The native checks require Tier 2 machine code for a hot .bzl function and an exact-package BUILD root. The latter uses immediate compilation. Workspace functions use normal hotness thresholds.

Banda normally runs as `bazel`. The Bazel 9.4.0 Preview 11 client reports `bazel 9.4.0-trufflestar.11` and supports [`bazel mcp`](mcp) in a trusted workspace. It keeps one connection open for repeated queries, builds and tests over stdio. The regular CLI can use the same server between tool calls.

In [Tern](tern) with the Bazel plugin, ordinary commands such as `bazel build //...` open a dashboard automatically. Use `TERN_TSP=0` for plain output. The [VS Code extension](../../editors/vscode) can install the verified plugin, select a Banda executable and enable MCP per folder.

## Linux virtual threads

Linux builds keep compressed runtime compilation data in the mapped image with `-H:-OutlineHeapBlobs`. The mapped image can be larger. Elide [fixed a virtual-thread failure](https://github.com/elide-dev/graal/commit/463a4d360de3617bc2047d74d412a727fd4bda74) on first compilation. Before switching back to lazy loading, run the module extension regression below on glibc and musl and compare startup and RSS. Leave external data sidecars disabled because of [a Linux shutdown crash](https://github.com/elide-dev/graal/issues/489).

The [documentation check](check-doc-extract) reproduces [Banda #2](https://github.com/elide-dev/banda/issues/2). The Linux workflow compares the generated binary proto with stock Bazel. Native Image registers generated Protobuf enum methods so descriptor lookups work after obfuscation.

[The regression check](check-rules-python) runs the [reported query](https://github.com/elide-dev/banda/issues/1) with a fresh output root for each executable. The Linux release workflow compares the targets with stock Bazel before packaging. This check needs network access for rules_python 1.9.2 and Python 3.13.

## Build and run

Use the [Bazel 9.4.0 source archive and checksum](../../docs/how-it-works.md#build-banda-from-source). Build on a machine with Bazelisk or Bazel 9.4.0, Python 3.9+, `curl`, `patch`, `tar`, and a local C/C++ toolchain. Use trusted sources and a temporary directory with room for the Bazel checkout, external dependencies, compiler and intermediates. Native Image uses up to 18 GiB of Java heap and nine compiler threads. The default build uses the checksummed Elide CE distribution in `//:elide_jdk`. On glibc Linux, install `libc++-dev libc++abi-dev` alongside GCC for a system-toolchain build. The [optimized build](#optimized-build) selects the Elide C++ archives instead.

The native builder needs the upstream server JAR and JVM training agent. If your normal `bazel` is Banda, point `BANDA_STOCK_BAZEL` at an upstream executable for the build and comparison checks. The [fetcher](release_matrix.py) verifies the pinned binary. This leaves your normal PATH and workspace settings intact. On Windows, use the path ending in `bazel.exe`.

```sh
python3 integration/native/release_matrix.py fetch dist/stock --binary-only
export BANDA_STOCK_BAZEL="$PWD/dist/stock/bin/bazel"
```

```sh
integration/native/build-bazel --bazel-archive /tmp/bazel-9.4.0.tar.gz --output dist/bazel-native
./dist/bazel-native --batch --host_jvm_args=-XX:+PrintGC version
pkg=--host_jvm_args=-Dtrufflestar.package=//examples/catalog
./dist/bazel-native "$pkg" info server_pid
./dist/bazel-native "$pkg" build //examples/catalog:all
./dist/bazel-native "$pkg" build //examples/catalog:all
./dist/bazel-native "$pkg" info server_pid
./dist/bazel-native "$pkg" shutdown
```

The script writes the destination only after verification. Keep the startup options the same to reuse the server. Changing the selected package or switching installations can restart it. Use a separate `--output_base` to run multiple servers in one workspace. Set `--max_idle_secs` to control idle shutdown or use `--batch` for one command.

For a local Unix server iteration, `--quick` uses `-Ob`, skips obfuscation, enables heap dumps and jcmd, and runs the daemon smoke test. Optionally reuse a trusted same-version Banda client for this host. Omit `--reuse-client` after changing launcher code or patches. Use the normal build for release verification and performance measurements.

```sh
integration/native/build-bazel --bazel-archive /tmp/bazel-9.4.0.tar.gz \
  --quick --reuse-client dist/bazel-native --output dist/banda-dev
dist/banda-dev build //examples/catalog:all
pid=$(dist/banda-dev info server_pid)
jcmd "$pid" GC.heap_dump "$PWD/dist/live.hprof"
dist/banda-dev shutdown
```

Heap dumps can contain workspace contents and credentials. Keep them local. The default dump requests a collection. Use `GC.heap_dump -all` with a different output path to include unreachable objects before collection. Collect diagnostics separately from timed commands.

Skyframe can reuse an unchanged package without executing its BUILD file. When a dependency changes, TruffleStar can evaluate the same compiled BUILD root again. The [code cache](../../src/main/java/dev/trufflestar/StarlarkEngine.java) retains up to 128 exact-package entries and shares a Truffle engine. Each evaluation enters a new context and receives the current Bazel host, loaded symbols and package builder. A changed file gets a new source. The set of predeclared names is part of the key. Workspace mode separately caches up to 512 resolved call targets and passes the live Bazel frame to each call.

Run `integration/native/check-daemon dist/bazel-native` to check PID reuse, macOS resume handling with `SIGCONT`, an unchanged rebuild, a loaded module edit, a BUILD edit and shutdown. On Shenandoah it also checks that the packaged server starts with a 32 KiB thread-local allocation buffer (TLAB) and keeps adaptive resizing enabled. It checks heap caps and heuristics with and without overrides in both batch and daemon mode.

### Incremental builds

On Bazel 9.4.0, the [package root worker pool](symlink_threads.patch) uses up to eight processors reported by the running server. This pool creates missing symlinks in the execution root. It is separate from the filesystem value checker. [The worker test](SymlinkThreadsTest.java) checks reuse and shutdown.

Use the same output base and startup options for successive commands. Bazel keeps the Skyframe graph, action cache and resolved functions in its normal server. A cold walk of the module registry can create hundreds of distinct top-level programs. TruffleStar still executes each `MODULE.bazel` root but leaves it out of the shared 512-entry target cache so it cannot displace a frequently used function.

On Bazel 9.4.0, Preview 7 changes the [filesystem value checker](filesystem.patch) default from `200` to `auto`. For builds, the checker uses one worker per host CPU, with a minimum of one and a maximum of eight. Output checking and paths without build options keep Bazel’s own worker counts. This also changes an explicit `auto` and the base of expressions such as `auto*2`. The checker still uses Bazel's per-scan executor, interruption handling and timestamp guard. Action parallelism (`--jobs`) is independent.

| Build option | When to use it |
| --- | --- |
| Omit the flag or pass `--experimental_fsvc_threads=auto` | Start here for local development. |
| `--experimental_fsvc_threads=HOST_CPUS` | Try all host CPUs on a large workspace. |
| `--experimental_fsvc_threads=200` | Restore the Bazel 9.4.0 worker limit. Other positive counts also work. |
| `--watchfs` | Try Bazel's inotify integration on a local Linux checkout. |
| `--nowatchfs` | Return to scans in the same daemon. Bazel can warn about the transition. |

Watch mode stays opt-in. Use scans on network mounts that other machines can edit. Bazel can also scan when the watcher lacks a complete view or needs to check files outside the workspace. Windows requires `--experimental_windows_watchfs` in addition to `--watchfs`.

On macOS the [Darwin patch](darwin-scan.patch) always selects Skyframe's full scan, even with `--watchfs`. In stress tests a build immediately following a local rename could receive an empty FSEvents diff and reuse a stale glob result. The failure recurred after adding a synchronous flush. The package uses Bazel's existing fallback for missing diff information.

The [offline Unix test](check-filesystem) covers glob membership, replacements, renames, BUILD and module edits, symlinks and switching off `--watchfs`. Run `integration/native/check-filesystem dist/bazel-native --require-scan --cycles 300` on macOS to repeat the rename, recreate and delete sequence without delays. On a local Linux volume use `--require-watcher` in place of `--require-scan` to require real watcher events. See the [worker and memory measurements](results/instructions/daemon.md) and [CodSpeed commands](../../tools/codspeed#daemon-experiments).

Disk-cache hits keep Bazel’s per-reference timestamp checks. To try [reusing successful updates](disk_cache) within one output tree, pass `--host_jvm_args=-Dtrufflestar.diskCache.deduplicate=true` before the command. The experiment reduced filesystem operations but increased median restore times here.

### Daemon memory

Starting in Preview 8, the native workspace evaluator waits for a first-tier compilation threshold of 5,000. Many macros run hundreds of times while Bazel loads a project, then Skyframe reuses their outputs. Delaying compilation limits temporary compiler allocations during that burst. Hot functions can still reach the optimizing tier. The [JIT check](../../tools/check-jit) requires Tier 2 machine code and verifies the result across both kinds of conditional.

To try the same threshold on Preview 7, pass `--host_jvm_args=-Dpolyglot.engine.FirstTierCompilationThreshold=5000` before the command. Use `400` to compare with the earlier threshold. Keep startup options consistent across commands to reuse the same server. A specific package selected with `trufflestar.package` retains its own compilation policy.

The [ten-target comparison](results/upstream/candidate-m5.md) measures a fresh PGO build with this default and the conditional fix on a development Mac. It includes wall time, server RSS and variability for all three phases.

Keep Bazel’s idle tasks enabled for interactive use. The [paired idle test](results/memory/README.md#memory-after-an-idle-period) records the RSS, physical footprint and instruction cost after a 12-second pause and the first module edit after it.

Bazel starts many short-lived workers during incremental builds. A large initial allocation buffer per thread can drive up heap commitment even when little live data survives collection. The Shenandoah image sets `-R:TLABSize=32768` in both training and production builds. Windows Serial and experimental G1 keep their own buffer and heap defaults.

**Batch commands and persistent daemons both use compact Shenandoah heuristics with a 512 MiB heap cap.** The same runtime defaults apply during PGO training. The image uses `adaptive-svm` mode with no explicit active heap target. Shenandoah can return empty regions after one second of low allocation. Bazel keeps its ten-second idle collection delay when retaining build state. RSS includes native allocations and mapped code, so it can exceed the heap cap.

Startup flags override each setting independently. For larger workspaces, pass `--host_jvm_args=-Xmx2g` before the command. To favor throughput at the cost of higher active RSS, try `--host_jvm_args=-XX:ShenandoahGCHeuristics=adaptive`. A nonzero `ShenandoahActiveHeapTarget` requires adaptive heuristics. To persist both overrides, put the following in a Banda-specific rc file.

```text
startup --host_jvm_args=-Xmx2g
startup --host_jvm_args=-XX:ShenandoahGCHeuristics=adaptive
```

Inspect the running daemon without requesting a collection. Use a separate output base to try a different initial buffer.

```sh
dist/bazel-native info used-heap-size committed-heap-size max-heap-size gc-count gc-time
dist/bazel-native --output_base="$PWD/dist/tlab64" --host_jvm_args=-XX:TLABSize=64k build //examples/catalog:all
dist/bazel-native --output_base="$PWD/dist/tlab64" --host_jvm_args=-XX:TLABSize=64k shutdown
```

For startup diagnostics use `--host_jvm_args=-XX:+PrintFlagsFinal` and inspect `server/jvm.out` under the output base for `MaxHeapSize`, `ShenandoahGCHeuristics`, `TLABSize` and `ResizeTLAB`. Use `--host_jvm_args=-XX:+PrintGC` for collection logs. Avoid setting `-XX:VerboseGCLevel` on Elide .16. The Shenandoah runtime aborted when processing the string value `trace` on macOS ARM64.

On macOS, run `integration/native/check-memory-pressure dist/bazel-native` to reproduce [Banda #3](https://github.com/elide-dev/banda/issues/3). The check uses Clang to give the test server a private notification name. It sends warning and normal events through Bazel's Darwin JNI callback and checks that the same server builds a new target. Preview 6 registers `SystemMemoryPressureMonitor.memoryPressureCallback(int)` explicitly because the Native Image training run can finish without a pressure event.

### Native lookup paths

On Bazel 9.4.0 the [launcher](launcher.patch) polls for a new server every 10 ms for the first 400 ms, then every 100 ms. The existing startup timeout and server checks still apply. Quiet clients skip the logging sink's local time zone lookup. Use `--client_debug` for diagnostics. Setting `GRPC_TRACE` or `GRPC_VERBOSITY` also keeps the original logging initialization.

The [persistent action cache](action_cache.patch) skips an empty journal write on a clean flush. Existing journal entries still participate in compaction. A failed append or clear keeps the original write path until a full save succeeds. The [recovery test](ActionCacheJournalTest.java) exercises both stock and patched caches. See the [launcher and incremental results](results/instructions/launcher.md) for timing, instruction counts and RSS.

Run `integration/native/check-installation dist/bazel-native` to exercise installation reuse and corruption recovery with a temporary archive. [Directory-relative lookups](results/instructions/daemon.md#launcher) produced mixed timing results, so Banda keeps Bazel’s original member checks.

The macOS launcher checks the output mount with `statfs` before loading Core Foundation volume metadata. Local mounts skip that lookup. A failed check or a nonlocal mount still takes Bazel’s original warning path.

On every command Bazel prepares a default failure result. The [Native Image substitution](Target_com_google_devtools_build_lib_util_DetailedExitCode.java) reads its protobuf command field directly. For other categories it looks up only the active field. The [build-time parity test](DetailedExitCodeTest.java) compares every category and the missing-category diagnostic with the pinned server JAR. Bazel still determines the exit code.

### Project options

Banda validates every flag and its default in Bazel’s original iteration order. The [option patch](project-options.patch) avoids allocating an intermediate description for each omitted flag during validation. It delays sorting documented option names until Bazel applies a project configuration. [The offline test](check-project-options) checks both boolean spellings, invalid options, missing and invalid defaults, and commands that bypass the project.

### Workspace symlinks

On Bazel’s Unix filesystem, Banda [checks existing execution root links](symlinks.patch) each time it prepares a single source root. It keeps a link only if its name matches exactly, the source is eligible and unambiguous, and the raw target matches the expected path. It removes stale entries and repairs changed links. It still cleans up external repositories and handles names that differ only by case through Bazel’s conflict logic. Windows uses the upstream implementation.

Run `integration/native/check-symlinks --expect-reuse dist/bazel-native` to check link identity, output after edits and recovery from damaged links. Pass `--host_jvm_args=-Dtrufflestar.reuseSymlinks=false` before a Banda command to force recreation. For stock Bazel omit `--expect-reuse` from the check.

## Sharing startup options with JVM Bazel

Keep common settings such as `startup --host_jvm_args=-Xmx4g` in the workspace `.bazelrc`. Move JVM-only startup lines into a separate `.bazelrc.jvm` file, for example

```bazelrc
startup --host_jvm_args=-XX:+UseG1GC
startup --server_javabase=/path/to/jdk
```

Load that file explicitly when running JVM Bazel. A named `--config` takes effect too late to choose startup options.

```sh
bazel --bazelrc=.bazelrc.jvm build //...
./dist/bazel-native build //...
./dist/bazel-native --experimental_strict_native_bazel build //...
```

By default, native Bazel warns and continues for both rc and command-line settings. It skips known HotSpot options such as collector selection, G1 periodic collection intervals and compact object headers, JVM arguments outside the native runtime syntax, `--host_jvm_debug` and `--extra_classpath`. It passes the selected `--server_javabase` path to the server for reporting and future JVM class loading. The server still runs as a native executable and does not load classes from that JDK.

Use the startup flag `--experimental_strict_native_bazel` to make these warnings fatal. The last setting wins, so `--noexperimental_strict_native_bazel` can override a native rc file. Other `-XX:` options go to Native Image for validation. Unknown options and invalid runtime values can still fail startup.

## Daemon transport and serialization

The [Bemo 0.7.0](https://github.com/elide-dev/bemo/tree/v0.7.0) listener and [TruffleData 0.30.0](https://github.com/elide-dev/truffledata/tree/v0.30.0) codecs keep the Bazel command protocol intact. The build checks SHA-256 pins for [RPC dependencies](rpc.lock.json) and [JSON dependencies](json/lock.json) and includes packaged notices in `rpc-notices.txt`.

| Host | Local gRPC transport | Command output | Starlark JSON |
| --- | --- | --- | --- |
| macOS ARM64, glibc Linux AMD64 | Bemo with Netty 4.2.22 | TruffleData | TruffleData with Myna cells |
| glibc Linux ARM64 | Bazel Netty | TruffleData | TruffleData with Myna cells |
| musl Linux AMD64, experimental Windows AMD64 | Bazel Netty | TruffleData | Bazel |

**gRPC.** Bemo owns the TCP listener and event loops. Netty and gRPC handle HTTP/2 framing, flow control and status trailers. On Bemo hosts the build replaces the bundled Netty classes and Native Image configuration in a temporary server JAR. Outbound cache, remote execution and BES connections use Bazel's channel builders. Batch mode bypasses the daemon.

The Bemo command listener and accepted sockets share a Netty allocator with two heap arenas, two direct arenas and 256 KiB chunks. The arenas match the two event loops. Chunk size does not limit message size or total memory. Explicit `io.netty.allocator.*` or `io.grpc.netty.useCustomAllocator` properties leave allocator selection to gRPC. To compare the two pools on a single Bemo build, run [the stream benchmark](../../tools/bench-rpc). It checks every byte of a 2 MiB query response and alternates the two daemons.

```sh
tools/bench-rpc dist/bazel-native dist/bazel-native --grpc-baseline --json dist/stream.json
```

**Protobuf.** The [build-time generator](protobuf/GenerateRunResponsePlan.java) compiles the pinned Bazel descriptors into a TruffleData RPC plan. It checks the method path, stream direction, types and field presence before emitting constant tags. [RunResponseCodec](RunResponseCodec.java) writes stdout and stderr into a sized buffer and lets gRPC drain it directly. Bazel's generated marshaller handles status, extensions, unknown fields and all other messages. The [wire tests](RunResponseCodecTest.java) compare exact bytes and exercise partial reads before each image build.

**JSON decoding.** The image binds Myna decode and release calls at build time. Starlark accepts arbitrary record shapes, so the [adapter](JsonBackend.java) uses TruffleData's single-pass `TapeSink` export. It preallocates lists and dictionaries from container counts, accepts typed integers directly and checks the decoded bytes before reusing a field name from a previous record. Each container belongs to the caller's Starlark thread. No view into native storage survives document close.

The tape represents both integer `-0` and floating-point `-0.0` as negative zero. Banda sends these documents back through Bazel's decoder to preserve their types. Duplicate keys, malformed inputs and unsupported encodings or sizes also use Bazel's decoder to preserve defaults and diagnostics. Build with `--no-json-cells` to compare direct TruffleData calls.

**JSON encoding.** The [Bazel overlay](json/starlark.patch) copies strings without escapes or surrogates in one append. Bazel handles escaping, deterministic key ordering and custom values. TruffleData 0.30.0's `writeCompact` operates on an existing JSON document. It cannot serialize an arbitrary mutable Starlark value. See the [isolated profiles](../../tools/codspeed#isolated-json-benchmark) for separate parsing, decoding and encoding measurements. These paths run inside Banda. The standalone library has no matching native data boundary.

Use any of these runtime controls separately. They select the stock channel on the packaged Netty version, the generated protobuf marshaller and the Bazel JSON decoder, respectively.

```sh
./dist/bazel-native --host_jvm_args=-Dtrufflestar.bemo=false query //...
./dist/bazel-native --host_jvm_args=-Dtrufflestar.truffledata=false query //...
./dist/bazel-native --host_jvm_args=-Dtrufflestar.json=false query //...
integration/native/check-rpc dist/bazel-native
integration/native/remote/check dist/bazel-native
```

[check-rpc](check-rpc) checks multi-chunk output, errors, malformed JSON with a default, mutable nested records, signed zero, key order and trace markers across separate daemons. Use `--static-musl` for musl. Add `--release` for images built with `--release-files` to check the default and explicit leak levels on Bemo hosts and exercise unmanaged buffers on Bemo previews. Set `--host_jvm_args=-Dtrufflestar.rpc.trace=true` to inspect the selected routes in `java.log`.

To isolate JSON without compiling Banda, build `//:trufflestar` first. Set `JDK` to the extracted Elide GraalVM home and `FORK` to the extracted Bazel source root.

```sh
integration/native/json/check --jdk "$JDK" --fork "$FORK" \
  --server "$(bazel --nohome_rc info --config=local install_base)/A-server.jar"
integration/native/json/check --native --jdk "$JDK" --toolchain "$ELIDE_TOOLCHAIN"
```

The first check compares the direct and cells routes with Bazel on the JVM, including Unicode and raw-byte strings. The native check counts calls and releases for valid and malformed input with assertions enabled. On macOS the linker must keep C++ unwind information. On Linux the static C++ and ABI archives must precede the default C++ runtime so parser exceptions reach the correct handler.

### Netty release settings

For Bazel 9.4.0, the [native debug server](debug-loopback.patch) binds the experimental Starlark debugger to `127.0.0.1`. The [VS Code build debugger](../../editors/vscode#debug-a-banda-build) runs in the workspace extension host and connects locally. Older binaries may bind all interfaces. The protocol allows evaluating expressions and has no authentication.

The [POSIX argv patch](posix-argv.patch) preserves the bytes delivered by Native Image with `-H:DefaultCharset=ISO-8859-1`. Re-encoding them as UTF-8 at startup corrupts non-ASCII workspace paths and can make a daemon reject its own client’s working directory. [check-arguments](check-arguments) exercises both startup modes in a Unicode workspace and checks the arguments received by an executable. Windows uses its own launcher conversion.

For images built with `--release-files`, [NativeBazel](NativeBazel.java) disables Netty leak tracking before opening channels. This is a process-wide choice, including outbound clients. [Netty 4.2.22](https://netty.io/4.2/xref/io/netty/util/ResourceLeakDetector.html) normally samples allocations at `SIMPLE`. Disabling the detector removes its leak reports. Reference counting and the Bemo backend’s own allocation accounting remain active.

Use a separate daemon for diagnostics. Pass `--host_jvm_args=-Dio.netty.leakDetection.level=simple` for sampling, `advanced` for sampled access records or `paranoid` to track every allocation that uses the detector. See [the level definitions](https://netty.io/4.2/api/io/netty/util/ResourceLeakDetector.Level.html). The launcher reapplies the property at startup because Netty classes can initialize in the image builder. The current key takes precedence over `io.netty.leakDetectionLevel`. Invalid values select `SIMPLE`.

The [Bemo listener](BemoTransport.java) limits the local [Netty pool](https://netty.io/4.2/api/io/netty/buffer/PooledByteBufAllocator.html) to 32 small and eight normal cache entries per size class on release builds, down from 256 and 64. It keeps `useCacheForAllThreads=false`. These constructor settings apply only to the two-loop command server when it uses pooled buffers. Outbound gRPC keeps its own pool. Setting `io.netty.allocator.*` explicitly hands selection back to gRPC. Some Netty defaults are captured during image generation, so this opt-out alone does not guarantee a property is reread at startup.

### Experimental Bemo transport

Read the [instruction and memory comparison](results/instructions) before choosing a build. Use this build to measure [Bemo PR #124](https://github.com/elide-dev/bemo/pull/124) on macOS ARM64 or glibc Linux AMD64. The standard build still uses Bemo 0.7.0. The experiment requires a clean checkout at the [pinned revision](bemo_source.py) and a local archive built for the same host. It is excluded from the static musl and Windows builds. The Cosmo launcher has no dependency on this checkout or Cargo.

Start with the [optimized build](#optimized-build) prerequisites, including `ELIDE_TOOLCHAIN`. Bemo uses its own [pinned build tools](https://github.com/elide-dev/bemo/blob/5e6036e6ecf986a304b86822db00a82e026b176a/docs/generated-seam.md#bitcode-archive-variant) for the archive. Run these commands from TruffleStar.

```sh
git clone https://github.com/elide-dev/bemo.git ../bemo-preview
(
  set -e
  cd ../bemo-preview
  git checkout --detach 5e6036e6ecf986a304b86822db00a82e026b176a
  python3 tools/setup_llvm.py
  export ELIDE_TOOLCHAIN_HOME="$(PYTHONPATH=tools python3 -c 'import setup_llvm; print(setup_llvm.home())')"
  export LLVM_BIN="$ELIDE_TOOLCHAIN_HOME/bin"
  export PATH="$LLVM_BIN:$PATH"
  make build-bitcode
  make test-bitcode
)
bin=dist/banda-bemo
integration/native/build-bazel --bazel-archive /tmp/bazel-9.4.0.tar.gz \
  --pgo --optimize-client --bemo-source ../bemo-preview --output "$bin"
integration/native/check-rpc "$bin" --bemo-preview
tools/bench-rpc "$bin" "$bin" --require-metrics --no-mimalloc baseline --no-native-data both --json dist/allocator.json
tools/bench-rpc "$bin" "$bin" --require-metrics --no-native-data baseline --no-mimalloc both --json dist/headers.json
```

The build checks the Git revision, Myna fingerprint, target, compiler versions, linker-plugin LTO and archive digest. It compiles the changed Bemo classes over the 0.7.0 JARs and uses only the checkout's headers and ThinLTO archive. [The frame reader](bemo_source.py) comes from checksum-pinned Netty sources. [Regression tests](test/BemoFrameReaderTest.java) run against stock Netty and the patched reader in both modes.

* **Direct buffers.** A Native Image substitution selects a Bemo allocator for the local command sockets. Apple builds use Elide's prefixed mimalloc functions. Linux builds require the copy in Bemo. The link checks reject global allocator overrides and duplicate copies. Shenandoah still manages Java objects. Use `--host_jvm_args=-Dtrufflestar.rpc.allocator=mimalloc` (the preview default), `pooled` or `unmanaged`. The explicit selector takes priority over the original `trufflestar.rpc.mimalloc=false` opt-out. The standard build has no native allocator substitution.
* **Allocation lifetime.** [The backend](MimallocBuffers.java) pairs 16-byte-aligned, zero-filled mimalloc storage with `mi_free`. The comparison backend uses [UnmanagedMemory.calloc and free](https://www.graalvm.org/sdk/javadoc/org/graalvm/nativeimage/UnmanagedMemory.html). The pinned SDK delegates those calls to libc on macOS. Bemo keeps the owner with each direct buffer and frees it on final release, including when another thread releases the buffer. Neither backend replaces the process allocator or changes the managed heap.
* **Inbound DATA frames.** Bemo reads only nine contiguous bytes from direct buffers. Netty verifies frame size and stream state, handles padding, HPACK, flow control and trailers, and processes any unsupported input. Pass `--host_jvm_args=-Dtrufflestar.rpc.nativeData=false` to use Netty for every header.
* **Diagnostics.** Pass `--host_jvm_args=-Dtrufflestar.rpc.trace=true` and inspect `java.log` after shutdown. The allocator reports its backend, the mimalloc version when applicable, allocation count and cumulative, peak and live requested bytes. These counters exclude allocator metadata and retained pages. They measure a different quantity from process RSS.

The loopback command channel uses plaintext HTTP/2. Bemo also provides a [Rustls/AWS-LC engine](https://github.com/elide-dev/bemo/blob/5e6036e6ecf986a304b86822db00a82e026b176a/docs/guide/netty.md#tls). Outbound TLS continues to use the JDK. See [TLS-01](../../LEDGER.md#tls-01-outbound-grpc) for the client-side qualification plan.

## BuildBuddy

The native client reads the workspace rc directly. With the [organization header configured](../../tools/VERIFY.md#buildbuddy), select the remote profile explicitly. This manual probe opts a BUILD package into TruffleStar, asks for a fresh remote action and downloads the output.

```sh
./dist/bazel-native --batch \
  --host_jvm_args=-Dtrufflestar.package=//examples/buildbuddy \
  build --config=remote --remote_download_outputs=toplevel --noremote_accept_cached \
  //examples/buildbuddy:execution_platform
cat bazel-bin/examples/buildbuddy/machine.txt
```

Check for `TruffleStar evaluating`, a remote process in the action summary and `Linux x86_64` in the file. Use a fresh output base to exclude local action reuse on repeated runs. The probe covers one genrule. See [NATIVE-02](../../LEDGER.md) for broader protocol coverage.

The server uses the JDK TLS provider for gRPC. The native smoke test checks that the build event client sends a TLS ClientHello to a loopback listener. It needs no BuildBuddy credential. The live probe above also exercises remote execution and event uploads.

On macOS arm64 the CE image [executed the probe remotely](https://app.buildbuddy.io/invocation/4ed1481d-741d-4511-bcf5-cccf6ef99536) and a separate daemon [retrieved its output from cache](https://app.buildbuddy.io/invocation/46e98ef0-0202-45ae-ae0d-31604b659d91). With stock package evaluation, [all four Java tests ran remotely](https://app.buildbuddy.io/invocation/7566f0f4-c571-411a-8228-8aa5068ae28a) using `test --config=remote --nocache_test_results //...`. The remote runners supplied Linux x86-64 in each case.

## Trace compilation

```sh
tools/check-jit --native-bazel dist/bazel-native
./dist/bazel-native --batch --host_jvm_args=-Dtrufflestar.package=//examples/catalog \
  --host_jvm_args=-Dpolyglot.engine.TraceCompilationDetails=true \
  --host_jvm_args=-Dpolyglot.log.file="$PWD/dist/catalog-jit.log" \
  query //examples/catalog:all
```

Look for `opt done`, `Statement.FileRoot`, `Tier 2`, a positive `CodeSize` and the BUILD source path. The [JIT test](../../tools/check-jit) loads a constant from a real `.bzl` module and computes the target name with a filtered comprehension of 10,000 items. It checks the result and rejects failed compilation, invalidation or deoptimization of this single-use program. The separate standalone CLI test heats a guest function with 10,000 calls.

[NativeBazel](NativeBazel.java) enables synchronous compilation on the first invocation of an opted-in BUILD root. This makes the compiler observable even when Skyframe evaluates a file once. It can cost more than interpretation for small packages. Pass `--host_jvm_args=-Dpolyglot.engine.CompileImmediately=false` to use Truffle's usual thresholds. The [package selection and evaluation contract](../bazel/README.md) applies to both distributions. In exact-package mode TruffleStar still runs loaded `.bzl` modules on Bazel’s resolved frames. Bazel owns analysis and action execution.

## Optimized build

```sh
export ELIDE_TOOLCHAIN=/path/to/elide-toolchain
integration/native/build-bazel --bazel-archive /tmp/bazel-9.4.0.tar.gz \
  --ee --pgo --optimize-client --output dist/bazel-native-opt
```

* The server baseline is `-O2`. The EE builder applies level 3 when consuming the generated PGO profile. The [CPU targets](platforms/README.md#cpu-targets) keep x86-64 at Haswell with guarded AVX-512 paths and Apple silicon at M1. The optimized Linux ARM64 build requires Armv8.2-A with crypto, CRC and dot product support for the linked libraries.
* macOS and Linux builds select `--gc=shenandoah -H:ShenandoahGCMode=adaptive-svm` during PGO training and in the final image. The mode is fixed at image build time. Windows uses Serial GC.
* Bazel uses virtual threads for work including repository operations and certain execution paths. The [Elide continuation support](https://github.com/elide-dev/graal/blob/gvm-elide-25.7.0-elide.20/substratevm/docs/shenandoah-linux.md#L100-L110) permits Shenandoah with lazy deoptimization and runtime compilation. The build requests continuations explicitly, so incompatible combinations fail during image generation. Bazel still controls scheduling and parallelism. Bazel 9.4.0 offers virtual-thread action execution with `bazel build --experimental_async_execution //...`. The [daemon test](check-daemon) exercises an edited genrule and a repeat build with that flag after JIT warmup. Release timings preserve upstream scheduling defaults.
* `--ee` selects `//:elide_ee_jdk` and enables [advanced symbol obfuscation](https://www.graalvm.org/jdk25/security-guide/native-image/obfuscation/) and constant blinding. Netty 4.2 checks for a literal `<clinit>` stack frame during HTTP/2 setup. [Reflection metadata](metadata.py) preserves the initializer names for `Http2CodecUtil` and `DefaultHttp2FrameWriter` on Bemo builds. The symbol map stays in the temporary build directory. Use `--no-obfuscate` for debugging or to isolate the cost.
* `--pgo` implies EE. It builds a temporary instrumented server, runs a [C++ project](../../tools/bench_sample.py) in default workspace mode through a first build with JSON source metadata, an unchanged build, query, info, a BUILD edit and a loaded .bzl edit, and waits for shutdown to write the [profile](https://www.graalvm.org/jdk25/reference-manual/native-image/optimizations-and-performance/PGO/). The final build uses the profile for ahead-of-time compilation. Neither the profile nor the sample workspace ships in the executable. The timing workload uses the same project shape as training, so treat the result as an in-workload measurement.
* `--profile-heap` adds one image build. An optimized daemon records which compressed resources and heap chunks the sample touches. [Elide GraalVM](https://github.com/elide-dev/graal/blob/gvm-elide-25.7.0-elide.17/substratevm/src/com.oracle.svm.core/src/com/oracle/svm/core/compress/HeapBlobProfile.java) stores matching chunks uncompressed to save startup work. The builder ignores changed chunks whose hashes differ. This can increase installed size. The [earlier macOS experiment](results/README.md) found no clear speedup, so release builds use code PGO alone.
* `--optimize-client` builds the C++ client with Clang, `-O3`, ThinLTO and the matching release CPU target. Set `ELIDE_TOOLCHAIN` or pass `--toolchain` with the full [Elide LLVM 2026.12.5](https://github.com/elide-dev/toolchain/releases/tag/v2026.12.5) prefix. This also selects Elide Clang and LLD for the server link. The builder validates the release manifest, target configuration and libraries. Local builds without a prefix can still use system Clang. `--release-files` requires the optimized Elide toolchain.
* The LLVM-backed build checks Bemo's ThinLTO manifest and archive digest. It also checks the TruffleData JSON archive for a ThinLTO summary on macOS or embedded LLVM IR in Linux fat objects. Linux uses Elide's matching libc++, libc++abi and unwind libraries. Darwin uses the Apple SDK and Elide's target libraries. Graal emits machine code for the AOT server and compiles hot Starlark at runtime. Only LLVM inputs participate in ThinLTO.
* [Elide .17](https://github.com/elide-dev/graal/blob/gvm-elide-25.7.0-elide.17/substratevm/src/com.oracle.svm.core/src/com/oracle/svm/core/thread/ContinuationsFeature.java#L82-L116) rejects G1 combined with continuation-backed virtual threads and runtime compilation. `--experimental-g1` requires `--pgo --profiling` on Apple silicon or glibc Linux. Without continuations, G1 can execute Truffle code but cannot start the full Bazel 9.4.0 server. The SDK [returns an empty collector list](https://github.com/elide-dev/graal/blob/gvm-elide-25.7.0-elide.17/substratevm/src/com.oracle.svm.core.g1/src/com/oracle/svm/core/g1/G1RelatedMXBeans.java) and [Bazel needs notifications from a tenured collector](https://github.com/bazelbuild/bazel/blob/ae695b6c4615882b8eb53c87ee9f324028f11776/src/main/java/com/google/devtools/build/lib/runtime/MemoryPressureListener.java#L53-L83). The [G1 preflight](G1Compatibility.java) checks this contract before the expensive client and PGO builds. On macOS ARM64 with EE .17 the probe compiled and ran, but found no tenured collector that emits memory pressure notifications. Keep Shenandoah for this release. There is no comparable G1 performance result.

### Executable startup

The optimized macOS client requests `-dead_strip`, `-dead_strip_dylibs` and `-no_exported_symbols`. The server keeps its JNI exports. The Linux client requests `--gc-sections` and `--as-needed`. Both platform builds keep the existing minimum OS and CPU requirements.

For a local Linux AMD64 or ARM64 build, add `--no-pie` to the optimized Elide LLVM command. This opts the main client and server executables out of address randomization. The client applies `-fno-pie` to its C++ sources and `-no-pie` at link time. Native Image passes the corresponding options to its native compiler and linker, including during PGO training. The [builder](build-bazel) requires ELF64 `ET_EXEC` for both packaged executables. Other memory mappings and system policy remain unchanged. The option weakens exploit mitigation and is off by default in release workflows.

Elide LLVM 2026.12.5 ignores `-no_pie` on Apple silicon. Both Mach-O executables retain `PIE`. The option is rejected on macOS and Windows. Cross-link probes on macOS verified Linux ELF types for both architectures. A complete Linux build remains to be qualified. See [compiler and linker options](https://gcc.gnu.org/onlinedocs/gcc/Link-Options.html) and [Mach-O driver handling](https://github.com/llvm/llvm-project/blob/main/lld/MachO/Driver.cpp).

### Static JNI

On Bazel 9.4.0, the optimized Elide LLVM build for Apple silicon and Linux links [Bazel's Unix JNI library](unix_jni.py) and [zstd-jni](unix_zstd.py) into the server. The regular Bazel launcher still installs the server and embedded tools into the install base once. OS frameworks, the optional profiler and tools requested by a project can have their own dependencies. Other builds keep the platform loader.

[StaticBazel](StaticBazel.java) and [JniLoader](JniLoader.java) use constant library names. Native Image's `JNILibraryLoadFeature` resolves them using `-H:JNILibraryLinkage`, the corresponding archive symbol lists and named initializers. Missing bindings fail startup. Netty's optional shared transports are disabled. On supported targets Bemo still handles local command RPCs. The Zstandard dictionary trainer in Bazel's pin has a different ABI from the SDK's copy. The build isolates those symbols before linking.

```sh
integration/native/check dist/bazel-native-opt --static-jni
integration/native/check-tls dist/bazel-native-opt
integration/native/check-digests dist/bazel-native-opt --config-dir /tmp/banda-digests
codspeed run --config /tmp/banda-digests/codspeed.yml --mode walltime --enable-profiler --skip-upload
```

The builder runs the first check automatically. It points both JVM and Zstandard extraction settings at a regular file, writes a compressed execution log and checks SHA-256 and BLAKE3 input and output digests. [The TLS check](check-tls) uses OpenSSL and Python with ALPN to create disposable loopback peers. It exercises trusted and mutual TLS, rejected certificates, incorrect authority, missing client identity and failure to negotiate HTTP/2. It needs no external service. [The digest check](check-digests) accepts a new configuration directory to include a 64 MiB file and generate offline CodSpeed cases. These cover the batch process, local copy and execution log. The copy cases use Bazel's existing digest selection.

### Trace compression and provider comparisons

Bemo builds for 9.4.0 can try `--host_jvm_args=-Dtrufflestar.traceGzip=true`. This only affects compressed JSON traces. [The adapter](gzip/TraceGzip.java) uses the Myna-generated Bemo binding for one write smaller than the trace writer’s 256 KiB buffer. It switches to JDK streaming for full buffers or multiple writes. A native allocation failure before writing selects JDK gzip. The adapter never retries a partial write. Bazel's file actions, downloads, genquery and action keys are unchanged. Zstandard execution logs use the separate JNI binding.

On Apple silicon, the [gzip](gzip), [SHA-256](hashing) and [TLS](tls) experiments build their own small Native Image executables. Their timings include process startup. The [profile results](results/instructions/profile-guided.md) separate these experiments from CLI timings. Banda retains JDK TLS, Bazel's digest selection and the JDK trace writer by default.

### Local profiling and flamegraphs

Use `--profiling` for a separate build with named stack frames. This example retains the optimized client and trains the server with PGO.

```sh
integration/native/build-bazel --bazel-archive /tmp/bazel-9.4.0.tar.gz \
  --profiling --pgo --optimize-client --output dist/banda-profiling
dist/banda-profiling --batch --ignore_all_rc_files query //examples/catalog:all
```

Use the [CodSpeed guide](../../tools/codspeed) to check the fixtures and capture batch and warm profiles. The client and server retain local symbols and frame pointers. Profiling disables EE obfuscation and constant blinding. The builder checks for named client and evaluator code with `nm` before packaging. Use `--batch` to sample server work in the client process with CodSpeed. For a persistent server, sample the daemon PID reported by `info server_pid`. The native symbols cover ahead-of-time code. JIT-generated guest frames can still appear without names.

Keep profiling artifacts out of releases and measure production performance separately. `--release-files` strips both executables and cannot be combined with `--profiling`. To check option handling without compiling, run `python3 -m unittest discover -s integration/native -p test_profiling.py`.

## Static Linux x86-64 distribution

On a Linux x86-64 builder, use the [Elide LLVM Linux amd64 bundle](https://github.com/elide-dev/toolchain/releases/tag/v2026.12.5). The build uses its [optimized musl sysroot and Clang drivers](https://github.com/elide-dev/toolchain/blob/v2026.12.5/docs/reference.md#use) for the server, launcher and embedded executables. Install `curl` and `readelf` from binutils on the builder.

```sh
export ELIDE_TOOLCHAIN=/path/to/elide-toolchain
integration/native/build-bazel --bazel-archive /tmp/bazel-9.4.0.tar.gz \
  --static-musl --ee --pgo --output dist/bazel-native-linux-amd64-musl
integration/native/check-scratch dist/bazel-native-linux-amd64-musl
```

The build checks the client, server and all six embedded ELF tools for a program interpreter or shared library requirements. It also checks compressed execution logs, the JIT and daemon reuse. The separate [scratch check](check-scratch) requires Docker. It runs `version` offline and a TruffleStar query with access to the Bazel Central Registry. Both containers start as an unprivileged user with only the Bazel binary and a sample workspace in the image.

* `--static-musl` implies `--optimize-client`. It uses [Native Image static linking](https://www.graalvm.org/jdk25/reference-manual/native-image/guides/build-static-executables/) with `--static --libc=musl` and ThinLTO. An instrumented build trains the musl server itself when `--pgo` is set.
* [Bazel's Unix JNI bindings](unix_jni.py) and [the matching zstd-jni release](unix_zstd.py) link into the image. Netty uses NIO and JDK TLS. The optional glibc CPU profiler is omitted. The distribution still needs a compatible CPU, a Linux kernel, procfs and a writable executable cache directory. A project's actions can still require a shell, compiler or other tools. Fetching dependencies can require network access.
* To build and measure this variant in [Actions](../../.github/workflows/benchmarks.yml), dispatch the workflow on main with `static_musl` enabled and leave `verified_run_id` empty. Download `verified-bazel-linux-amd64-musl`, verify `SHA256SUMS` and use the `bazel-native` file. The accompanying `bazel` file is the stock benchmark control. The scheduled and main-push runs continue to use glibc.

## Compare cold and warm builds

For public comparisons, measure the distribution as installed. `--release` runs stock Bazel, Banda defaults and the same native binary with Truffle guest compilation disabled. The untimed preflight checks the TruffleStar trace in both native configurations. Add `--baseline-native /path/to/previous` for an earlier distribution with its defaults. Choose a multiple of the number of configurations to balance the rotation.

```sh
tools/bench-build --release --native dist/bazel-native-opt --runs 9 --require-metrics --retention --json dist/release.json
tools/report-bench dist/release.json
```

Use `--retention` with `--release` or an unpaired `--held-out` run for [post-GC RSS and peak RSS](../../tools/upstream#post-gc-rss-and-peak-rss). After the final timed command, each daemon receives one collection request. The harness checks its PID and GC counters, then leaves the server idle for 12 seconds before reading post-GC RSS. The release matrix uses the median across trials. The held-out edit series takes one reading per daemon.

For two local Banda builds, use [the held-out project archive](../../tools/codspeed#trufflecel-edits-and-server-profiles) and an even number of paired cycles. Omit `--baseline-native` to pair Banda directly with stock Bazel. This needs memory for two simultaneous daemons. Each gets an independent checkout and output base. The preflight verifies both against stock Bazel and primes both lockfiles. Timed builds block downloads, check each output and reject daemon restarts. Each cycle runs an unchanged build, a BUILD edit and a module edit, alternating which binary goes first.

```sh
tools/bench-build --paired --held-out dist/heldout.tar.gz --runs 60 \
  --native dist/bazel-native-opt --baseline-native dist/previous \
  --json dist/paired.json
```

Use `tools/report-bench --paired dist/paired.json` for the client and daemon instruction counts. Repeat with the binary paths swapped and use `--reverse dist/reverse.json` to pool both orders. On macOS the report also separates work between commands from work during an RPC. For two native daemons, `--native-tlab-kib 8` changes one side and `--baseline-tlab-kib 8` swaps the override for a reverse run. Use `--trace-gc` in a separate pair to count logged Shenandoah events during each command. The [instruction report](results/instructions) includes raw samples and the exact matrix.

Repeat with `--diagnose` and a new output file to compare both binaries with TruffleStar enabled and disabled. The [memory report](results/memory) explains how to interpret RSS, client milestones, command thread gaps and explicit timestamp waits. After each pair finishes timing, the diagnostic run requests a collection with `info used-heap-size-after-gc`. It then measures the effect of replacing the cached call targets. Keep these runs separate from timing baselines. The normal summary gives the median, maximum and last sampled command peak per phase in `server_mib`, `server_max_mib` and `server_last_mib`.

See the [release measurements](results/release.md) for a held-out incremental workload and [earlier experiments](results/README.md) for other platforms. For a separate exact-package experiment with explicit interpreter and JIT controls, run the following.

```sh
tools/bench-build --native dist/bazel-native-opt \
  --daemons --runs 5 --json dist/perf.json
tools/report-bench dist/perf.json
```

The [benchmark](../../tools/bench-build) creates a fresh standalone `rules_cc` project with a C++ library and a binary. Each trial rotates configuration order. Cold starts a new server with an empty output base. Installation, repository downloads and OS caches are primed. Warm repeats the unchanged build on the same PID. Each pair must compile and link on cold, run no actions on warm and produce the right executable output both times. The exact-package preflight also requires a Tier 2 compilation for the sample BUILD. An unchanged Skyframe cache hit can skip evaluation.

Repeat `--baseline-native` to compare multiple TruffleStar distributions in the same rotation. Omit it for one native distribution. Omit `--daemons` to include batch processes, which reuse on-disk state only. Use `--native-only` to skip the stock JVM controls. The script resolves Bazelisk's pinned binary or accepts a direct executable via `--stock`. A wrapper that forks can invalidate process measurements.

Wall time covers client launch through exit, including build actions. [Counters](../../tools/bench_metrics.py) cover the client and daemon separately, excluding compiler subprocesses. Batch reports the single process in the server column. RSS is sampled about every 10 ms, so short peaks can be missed. macOS uses task instruction deltas. Linux counts user instructions via `perf_event_open` from attachment, which can miss early startup. The Linux runner needs kernel 5.13+ and permission to read hardware counters. Unavailable measurements are null with diagnostic notes. Use `--require-metrics` to fail on missing counters. Avoid comparing instructions across operating systems.

The [Actions workflow](../../.github/workflows/benchmarks.yml) uses the Linux CI pool for compilation and verification. It downloads [Elide LLVM 2026.12.5](https://github.com/elide-dev/toolchain/releases/tag/v2026.12.5) and checks the platform-specific archive digest before compiling. The benchmark job verifies checksums of both executables before timing them on a separate host.

Measurements run only on `linux-amd64-hwbench` in the `Components hardware benchmarks` group. The guest needs a C++ compiler, permission to count user instructions and a host pre-job hook that admits this repository's `measure` job on main. The workflow requires instruction counts and RSS for every process. The build runs on main pushes with code changes, the weekly schedule and manual dispatch. To repeat measurements without rebuilding, supply `verified_run_id` on manual dispatch. Use a main push run for glibc. For a previous static build, select `static_musl` and the original main dispatch run. The workflow checks the source repository, workflow, branch, event and commit, then requires a successful build job and package upload. A later measurement failure leaves the verified executables eligible for replay.

Before timing the exact-package JIT control, the harness requires Tier 2 machine code for the sample’s BUILD file. It rejects invalidation or deoptimization of that target, identified by its engine and target IDs. Compilation failures also fail the check. Unrelated functions in loaded rules can specialize independently.

The workflow keeps verified binaries for seven days and measurement JSON for 90 days. It reports median changes against the previous successful main push if an artifact exists for the same host, OS, architecture and CPU model. For local comparisons use `tools/report-bench dist/perf.json --baseline dist/previous.json`.

## How the build works

1. [build-bazel](build-bazel) checks the installed Bazel version and patches a temporary copy of the matching source tree. It compiles the modified Java classes and the [adapter](../bazel/BazelBuildEvaluator.java) against Bazel's release `A-server.jar`. These classes precede that archive on the Native Image classpath. Keeping the Truffle runtime JARs separate preserves their module descriptors.
2. At build time the Native Image agent observes stock JVM Bazel running `version` in batch mode and `query`, `build`, `info` and `shutdown` through its daemon. This collects reflection metadata for gRPC and Netty. [Additional registrations](metadata.py) cover protobuf messages, JNI and resources. The [server patch](server.patch) handles an absent `java.home` and lets Native Image register the tar reader's charset while generating its private marker at runtime.
3. Native Image compiles the combined server with `--gc=shenandoah` and `-H:-SupportCompileInIsolates`. Runtime Java class loading is explicitly disabled with `-H:-RuntimeClassLoading`. Truffle compiles guest code using the compiler included in the image. Netty initializes its scheduler clock at runtime. Capturing the build host's monotonic clock can reset gRPC streams when the binary runs on a machine with a shorter uptime. The [client patch](client.patch) launches the extracted server directly. The build compiles `//src/main/cpp:client` and appends a ZIP with an installation key derived from its contents.
4. [check](check) inspects that ZIP, runs the binary with a missing `JAVA_HOME`, checks the GC log and JIT, compares queries against stock Bazel, builds the examples and runs a configurable `genrule`. It also checks that an evaluation error after registering a rule carries the original location. Run it again with `integration/native/check dist/bazel-native`.

The Native Image work draws on [Bazel PR 30282](https://github.com/bazelbuild/bazel/pull/30282), its [9.3 port](https://github.com/wayvz-io/bazel/pull/1) and the upstream discussions of [charset registration](https://github.com/bazelbuild/bazel/pull/30284) and [Java runtime discovery](https://github.com/bazelbuild/bazel/pull/30286).

## Sandbox and persistent workers

[Constrained BUILD evaluation](../bazel/sandbox.md) can restrict a selected package’s Polyglot context. The default resolved workspace evaluator has no such context. Bazel still controls actions and workers. On a supported host run `integration/native/check-sandbox dist/bazel-native` to check both evaluation modes, Bazel’s step accounting and the actual execution-log runner.

Every native build runs [a two-build worker probe](worker/check). A sandboxed action copies an input using `/bin/cp`. A sandboxed persistent Python 3 worker reads the copy and records its PID and request count. Changing the input must produce the new output with the same PID and a second request. Check the printed strategy to distinguish Linux namespace isolation from the process-wrapper sandbox in restricted containers.

The probe needs host tools for its actions, including `/bin/cp`, `/usr/bin/env` and Python 3. The standalone client and server can be statically linked while builds still need toolchains, a writable executable cache and access to configured registries or their cached contents. Profiling tools and hardware counters are only needed for the corresponding profiling or benchmark runs. The scratch image query tests a smaller environment and does not exercise workers.

## Project and command checks

Run from the TruffleStar checkout with Bazelisk, a JDK 21 or newer and a configured BuildBuddy login. [The project check](check-projects) archives pinned commits from both trusted local repositories. Each checkout must contain the listed revision. On macOS, use a case-sensitive directory with space for the extracted SDKs.

```sh
integration/native/check-projects dist/bazel-native \
  --trufflecel ../trufflecel --truffledata ../truffledata \
  --output-user-root "$BAZEL_CASE_SENSITIVE_ROOT"
integration/native/commands/check dist/bazel-native
integration/native/sanitizers/check /path/to/bazel-9.4.0
```

| Project | Revision | Tests after the whole-tree query |
| --- | --- | --- |
| trufflecel | b2d861b | `//...` |
| truffledata | 1fb81a7 | `//tests:test //tests:compiled` |

The project check compares `query --output=label_kind //...` byte for byte with the project's pinned stock Bazel and checks passing test labels. It requires a Truffle activation trace, disables cached test results for the native run and keeps the stock test cache available. The disposable rc files use default compute by removing the remote profile's pool and self-hosted routing headers. The checks use batch mode and disable lockfile writes. Pass `--query-only` for a shorter run. Use `--analyze-tests` to compare configured test labels from JSON build events without executing actions. This selects `//...` in each checkout. See the [recorded results](results/projects-973f6d9.md).

[The command check](commands/check) launches stock and native daemons with a custom executable test rule. It compares the generated file, application output, query results, configured labels, file-write actions and module graph. Passing and failing tests must produce the expected process exit, test status and complete JSON and binary build-event streams. A separate Java helper decodes the binary stream with the stock server's protobuf schema.

[The sanitizer check](sanitizers/check) extracts the VM option classifier and batch argument loop from the patched C++ source. It uses Bazel's string helpers and substitutes a return for the fatal logger. On macOS arm64 with Elide Clang 23.1.6 (2026.12.2), compilation took 2.75 seconds and execution including ASan and UBSan failing controls took 0.79 seconds. This covers argument handling only. Pass `--cxx /path/to/clang++` to select the compiler.

## Current limits

* Tested on Linux x86-64 and macOS arm64. Each daemon retains its own state until shutdown. Only the frontend for one BUILD file can be changed with a package selector.
* [Startup compatibility](#sharing-startup-options-with-jvm-bazel) applies to server options. The batch client quotes application arguments after the `run` separator so the runtime cannot consume them as VM options. [The argument check](check-arguments) covers startup settings and compares batch and daemon output.
* This is an experimental build. The agent trace covers a small set of commands. Other rules, plugins, repository fetches and remote services can require more metadata. Check the [language limits](../../README.md#limits) before opting a package in.

## Additional native checks

* [Independent toolchains](toolchains/README.md) build and inspect Java, Rust, Go, Swift and Android artifacts on stock Bazel and Banda.
* [Host qualification](platforms/README.md) describes the arm64 build and the remaining Windows work.
* [Loopback execution](remote/README.md) compares TLS, cache invalidation, execution, downloads and build events with stock Bazel.

## Diagnose unchanged builds

Use a successful main push run that still has a verified glibc artifact. The diagnostic job uses only the dedicated hardware runner for measurements.

```sh
gh workflow run benchmarks.yml --ref main -f diagnose=true -f verified_run_id="$BUILD_RUN_ID"
```

The `warm-rpc-diagnostics` artifact contains client output times since process launch and Bazel phase times relative to server command initialization. Client timestamps record when the parent read each marker. Linux samples the client main thread's wait channel and process thread count every 100 ms during stalls. A wait channel of `0` is inconclusive. Raw gRPC traffic and profile files stay out of the artifact.

The idle control verifies rejection of a stopped process with zero retired instructions. An unavailable, zero or multiplexed counter during an actual trial still fails the job. Diagnostic traces and newly recorded incomplete samples are ineligible for comparison via `tools/report-bench`.

See the [RPC diagnosis](results/rpc-diagnostics.md) for stalls after the build success message and the [held-out project matrix](results/trufflecel-incremental.md) for warm module reuse and edit latency.

## Release artifacts

Add `--release-files` to the optimized Elide LLVM and EE build to retain symbols separately and generate a Native Image build report and CycloneDX SBOM. The CI builds use this option. For `--output dist/bazel-native`, look in `dist/bazel-native.files/`. Verify with `(cd dist/bazel-native.files && shasum -a 256 -c SHA256SUMS)`.

* `symbols.tar.gz` contains symbols from the client and server before the ZIP is appended. Linux stores ELF symbol files and a GNU debug link in each stripped executable. Static builds include symbols for the rebuilt helper programs. macOS stores UUIDs and sorted address maps from `nm`. Use the matching Mach-O UUID and account for the image slide when looking up addresses. These files provide symbol names, with no guarantee of source line information. The obfuscation mapping stays out of the archive.
* `build-report.html` is the final server's Native Image build report.
* `sbom.json` is the final server's Native Image CycloneDX inventory with component hashes. Static analysis can leave classes unattributed, particularly in merged JARs. The C++ launcher, embedded tools and dependencies fetched by a user's build are outside its scope.

The PGO trainer and final server set [`-da` and `-dsa`](https://www.graalvm.org/latest/reference-manual/native-image/overview/Options/) to disable application and system assertions. The optimized client and static JNI objects compile with `-DNDEBUG`. The host JVM used for correctness tests can still enable assertions. The release image retains buffer bounds, reference-count safety, protocol validation and Bazel policy enforcement. To check the effective settings on a Bemo build, run `integration/native/check-rpc dist/bazel-native --release`.

The release build strips the client and server before packaging and runs the native checks on the finished executable. Running a strip tool directly on the self-extracting file can destroy its appended archive.
