# Profiling TruffleStar and Banda

For paired cold, warm and hot builds of Google and Elide projects, use the [upstream suite](../upstream). It records CodSpeed walltime profiles with sampled server and process-tree RSS.

See the [Preview 7 results](../../integration/native/results/evaluator.md) for measured function calls, unchanged builds and real project edits.

The [standalone workloads](../../codspeed.yml) time a fresh evaluator process.
The [Banda runner](banda) measures a native Bazel invocation, including its
client. They exercise different Starlark implementations. Use the
[release benchmarks](../../integration/native/results/release.md) to compare
packaged executables on real projects.

Use CodSpeed CLI 5.8.3, Bazel 9.4.0 or Bazelisk, a C/C++ toolchain, Python 3
and `nm`. Run from the root of a TruffleStar checkout. On macOS install Bash
with Homebrew and put it ahead of /bin/bash in PATH. macOS prevents the
profiler from attaching through the protected system shell. On Linux use a host with systemd and access to perf counters.
Run `codspeed auth login` for [uploaded runs](https://app.codspeed.io/elide-dev/trufflestar).
Omit `--skip-upload` in the examples to upload measurements and profiles.
Check the repository and branch before uploading. Profiles can include
function names and local paths.

## Standalone evaluator

```sh
bazel --nohome_rc build --config=local //:trufflestar_profile
tools/codspeed/check
codspeed run -m walltime --enable-profiler --skip-upload
```

The CE image keeps local symbols and frame pointers. The check requires
named index-assignment code, exact results and a Tier 2 compilation. Each
sample includes startup, reading files, parsing, evaluation and printing.

| Workload | What it exercises | Result checked before profiling |
| --- | --- | --- |
| catalog | Loads, globbing and filegroups | Four exact filegroups |
| comprehensions | 4,000 lists of 100 items each | Sum of last elements is 8,394,000 |
| function calls | 50,000 calls to a single guest function | Sum is 1,250,025,000 |
| artifact index | 3,000 dictionary writes, key sort and lookup | 3,000 paths and final value 999 |

### Standalone instruction counts

Save a copy of `bazel-bin/trufflestar_profile` before rebuilding. Use the actual executables on macOS or a Linux host with performance counter access. For example, with the earlier build saved in `dist/before`, run

```sh
tools/bench-cli --compare-profiles dist/before bazel-bin/trufflestar_profile --runs 60 --json dist/cli-pairs.json
```

The [local harness](../bench-cli) runs the same four workloads as CodSpeed and validates the [exact output](cli_cases.py) before timing and after each launch. Every pair uses fresh processes. The earlier executable goes first in odd pairs and second in even pairs. The JSON records SHA-256 hashes, elapsed seconds and retired instructions per launch. The harness rejects missing counts. Darwin includes startup from process creation. Linux counts user instructions after attaching to each process. Compare runs on the same host with the same builder settings.

The [call node](../../src/main/java/dev/trufflestar/FunctionCallNode.java) caches up to three call targets by identity. It passes the current closure frame and fresh argument slots on every invocation. Other targets use indirect dispatch. The [caller](../../src/main/java/dev/trufflestar/Expression.java) exposes immutable argument names through `@CompilationFinal` and skips general binding when every parameter is supplied positionally. A polyglot `@HostAccess.Optimized` interface would apply to repeated Java calls through `Value.as(Interface.class)`. This workload calls guest functions directly.

On macOS ARM64 the [paired CodSpeed runs](https://app.codspeed.io/elide-dev/trufflestar/runs/compare/6b3043c6a31980a71c7188ea..6b3044124d874160c9dd156e)
measured **201.3 ms to 14.3 ms** for the artifact index. The profile led from
indexed assignment through dictionary construction to repeated full-map copies.
The evaluator now detaches shared storage once and updates the owned map.
CodSpeed reported no significant change for catalog or comprehensions.
This result applies to that standalone fixture only.

A separate [comparison for lazy ranges](https://app.codspeed.io/elide-dev/trufflestar/runs/compare/6b304d475ef89180edb7f51b..6b304d5e5ef89180edb7f51e)
measured **32.4 ms to 29.0 ms** for comprehensions on the same Mac.
CodSpeed reported an 11.48% improvement and no significant change for the
other two cases. The first comparison during a concurrent native build was
inconclusive. The linked repeat ran after compilation. The range test also
checks that a guest step limit can interrupt a comprehension over 2,147,483,647
elements without materializing the input first.

The [workflow](../../.github/workflows/codspeed.yml) runs the four cases
on trusted main pushes and manual dispatch. It uses OIDC and enables the
walltime profiler. Keep runner versions and fixture inputs fixed across a pair.

## Banda

Start with the [verified Bazel archive](../../README.md#build-banda-from-source)
and the native [optimized build prerequisites](../../integration/native/README.md#optimized-build).
Set `ELIDE_TOOLCHAIN` to the extracted Elide LLVM prefix. Use a separate image to preserve symbols in the C++ client and AOT server.

```sh
integration/native/build-bazel --bazel-archive /tmp/bazel-9.4.0.tar.gz \
  --pgo --optimize-client --profiling --output dist/banda-profiling
tools/codspeed/banda --check-only
tools/codspeed/banda -- --skip-upload
tools/codspeed/banda --warm -- --skip-upload
```

Use `--binary PATH` to select another local Banda. Put CodSpeed flags after
`--`. For example, `tools/codspeed/banda --package json -- --skip-upload`
runs the single-manifest JSON pair. Use `--package json_many` for 64 decodes
in one query. The wrapper checks results before sampling and runs
the executable directly from a fixed working directory.

* **Batch** copies the fixture into a temporary workspace and primes the
  module lockfile and registry cache outside measurement. This setup can
  need network access. Measured queries use a strict lockfile and a blocking
  downloader policy. Disabling repository downloads alone still allowed
  module registry requests in the initial profile. The manifest,
  loop and hot-function queries each compare workspace mode with Bazel's
  built-in evaluator. The JSON pairs decode 2,000 dependency records with
  the default decoder and with `-Dtrufflestar.json=false`. Before sampling,
  the runner checks the native decoder trace in the default process and
  verifies its absence in the control. A binary without TruffleData JSON
  cannot run this pair. This measures a whole query, including input construction,
  Starlark value conversion and startup. Batch bypasses gRPC.
* **Warm** builds the C++ sample once, checks its output, repeats the
  unchanged build and verifies the same server PID and executable output.
  The timer includes the response wait. The process profile covers the
  client. It cannot attribute work inside the detached server. Use
  [daemon tracing](../../integration/native/README.md#diagnose-unchanged-builds)
  for that. The fixture overlaps with PGO training.

### TruffleCEL edits and server profiles

Fetch the same [held-out project](../bench_project.py) used for release comparisons. Use Python 3.12 or later for safe tar extraction. The harness verifies the archive digest and checks TruffleStar execution in a separate traced daemon. It checks the initial output against a pinned digest for all 28 CI paths, then verifies both edit markers, the path list and the daemon PID after each build. Use an unprotected Bash on macOS.

```sh
curl -fL https://codeload.github.com/elide-dev/trufflecel/tar.gz/b2d861b04420fa6640a98fe9a3390358fb4d76a7 -o dist/heldout.tar.gz
tools/codspeed/banda --project dist/heldout.tar.gz --check-only
tools/codspeed/banda --project dist/heldout.tar.gz -- --skip-upload
tools/codspeed/banda --project dist/heldout.tar.gz --profile-server -- --skip-upload
```

The first measured run keeps one server warm. It times unchanged builds, edits to BUILD.bazel and edits to a loaded .bzl module separately. Each sample includes a shell, any edit, the native client, the server response and output validation. Setup primes the module lock, then the measured commands block downloads.

Use `--profile-server` to see both sides of the RPC in a single process tree. Each sample starts a foreground server with `exec-server`, builds once, repeats the three phases four times, then shuts down. These cycle times include startup and shutdown. Use the separate warm cases to compare per-build latency. Summed thread samples include idle waits and can exceed elapsed time.

### Daemon experiments

Use the packaged executable for end-to-end comparisons. Use a build with symbols to identify functions. The commands below use the pinned archive above. Run each worker comparison again in reverse order to check for warmup effects.

```sh
bin=dist/bazel-native
tools/codspeed/banda --binary "$bin" --project dist/heldout.tar.gz --filesystem 200 --filesystem default -- --skip-upload
tools/codspeed/banda --binary "$bin" --warm --filesystem default --filesystem 200 -- --skip-upload
tools/codspeed/banda --binary "$bin" --project dist/heldout.tar.gz --filesystem default --filesystem watchfs -- --skip-upload
tools/codspeed/banda --binary "$bin" --project dist/heldout.tar.gz --cold -- --skip-upload
tools/codspeed/banda --binary "$bin" --disk-tree -- --skip-upload
tools/codspeed/banda --binary "$bin" --large-glob --filesystem 200 --filesystem default -- --skip-upload
```

* `--filesystem` repeats each warm case for the given settings in one server. `default` leaves the command unchanged. A number, `auto` or `HOST_CPUS` sets `--experimental_fsvc_threads`. `watchfs` requests Bazel's watcher at the default worker count. On Linux, use [check-filesystem](../../integration/native/check-filesystem) with `--require-watcher` to confirm the watcher actually ran. On macOS the native 9.4.0 image always scans, even with `--watchfs`. Use `--require-scan` there.
* `--cold` starts a foreground server, runs one build, validates the output and PID, and shuts it down in each sample. It compares the workspace evaluator, that evaluator with compilation disabled and Bazel's built-in evaluator. Each process starts with an empty in-memory graph. The installation, repository downloads and on-disk outputs are primed. Do not interpret these measurements as a clean build.
* `--large-glob` builds a sorted listing of 12,800 local sources across 128 directories, then measures unchanged builds in one server. The [fixture](large_glob.py) verifies every path before and after profiling. It then removes one file and checks that the next build sees the deletion.
* `--disk-tree` primes [two isolated disk caches](disk_tree.py) on Unix. For each server it measures a 512-file tree with identical contents and a tree with distinct contents. One server explicitly enables timestamp reuse and the other disables it. Each sample removes one output, requests the same action and verifies a disk-cache hit, the restored file and the server PID. Preflight and teardown check the full contents. The timings include materialization and validation.

For warm macOS comparisons, `--daemon-metrics` starts CodSpeed with local profiling and upload disabled. Choose a new directory per run. Use `--tlab-kib 8` or `--tlab-kib 32` to compare the initial Shenandoah allocation buffer in separate servers.

```sh
tools/codspeed/banda --binary "$bin" --project dist/heldout.tar.gz \
  --filesystem 200 --filesystem default --daemon-metrics dist/scan-profile
```

[The sampler](daemon_metrics.py) reads the daemon's cumulative instructions and resident bytes about every 3 ms. It checks the walltime round markers against CodSpeed's counts, median and mean. In `daemon.json`, divide `daemon_instructions` by `rounds` for the mean per command, including background work between rounds. The window excludes warmup and symbolication. The RSS median and maximum describe time samples in the window. A brief peak can fall between samples. The counters exclude the client, shell and compiler subprocesses. The walltime results include the complete command.

### Idle memory and the next edit

On macOS, use the same TruffleCEL archive to compare Bazel’s idle tasks with `--noidle_server_tasks`. The script starts a fresh pair of servers four times, alternates order and retains separate output bases. Each server handles the same burst of edits. The driver samples resident memory, Darwin physical footprint and retired instructions before and after 12 seconds of inactivity. It requires exactly one idle GC event on the enabled side and none on the disabled side. Bazel can buffer these records until the next command. The driver reads the flushed log and matches its UTC timestamps to the idle window.

```sh
tools/codspeed/idle --binary "$BANDA" --project "$PROJECT" --output dist/idle
```

The wait is outside the timed window. Each local CodSpeed profile contains one subsequent module edit per daemon. The script checks PIDs and outputs and writes `idle.json` with RSS, physical footprint, instructions, collection markers and elapsed times. The final memory snapshot follows the paired run and profiler cleanup. Inspect individual pairs. Four observations are too few to estimate a tail percentile. This experiment switches all Bazel idle tasks together.

### Local gRPC buffers and leak detection

On a [Bemo preview](../../integration/native/README.md#experimental-bemo-transport), compare `pooled`, `mimalloc` and `unmanaged` with the same binary. The preflight starts and stops a separate traced daemon. It checks which allocator served the request, the requested Netty level and the final native allocation balance. The measured daemon runs without tracing. Run on macOS with the same project archive and a fresh destination per case.

```sh
for allocator in pooled mimalloc unmanaged; do
  tools/codspeed/banda --binary "$BANDA" --project "$PROJECT" \
    --rpc-allocator "$allocator" --leak-level disabled \
    --daemon-metrics "dist/rpc-$allocator"
done
```

For a separate level comparison, repeat one allocator with `--leak-level simple`. Use `paranoid` for diagnosis. The [stream harness](../bench-rpc) can also pair two settings by passing `--baseline-allocator` and `--native-allocator` or `--baseline-leak-level` and `--native-leak-level` with `--require-metrics`. Its counters cover a multi-chunk query including client startup.

### CI

For Linux AMD64 CI, dispatch [Native Bazel benchmarks](../../.github/workflows/benchmarks.yml)
on trusted main with `profile_banda` selected alone. The build job creates
a dedicated PGO executable with symbols and an isolated JSON benchmark.
A separate hosted job verifies both checksums, validates ten batch cases
and five isolated JSON cases, and uploads profiles via OIDC. Select both
`profile_banda` and `held_out` to profile the foreground TruffleCEL cycle instead.
The profiling artifact expires after one day. This path skips both the
release bundle and the hardware benchmark report. Warm profiling remains
a local command.

Use Shenandoah for the current SDK. The [G1 preflight](../../integration/native/README.md#optimized-build)
detects missing collector notifications on the tested .16 release. Reporting
a G1 comparison requires an SDK that can start the complete server.

For a change, run the same commands on both revisions on an otherwise idle
host. Compare the matching benchmark names in CodSpeed, inspect the named
frames in the flamegraphs and repeat noisy runs. Keep release measurements
separate because profiling retains symbols and disables EE obfuscation.

### Isolated JSON benchmark

This [native benchmark](../../integration/native/json/JsonBenchmark.java)
links Bazel 9.4.0's original JSON implementation and the patched version into
one process. Each sample constructs an ASCII manifest with 2,000 dependencies
once, then performs 64 operations. The benchmark uses Bazel's byte-string
semantics. Both encoders start from the same stock-decoded Starlark value.
The parse-only case opens and closes the native tape and checks the record
count. Both decode cases construct mutable Starlark values and check the last
record. A [preflight](json_cases.py) checks the selected decoder with tracing
enabled. Tracing is off during measurement.

Use the [verified source archive](../../README.md#build-banda-from-source)
and the Elide LLVM prefix from the [optimized build](../../integration/native/README.md#optimized-build).
Set `FORK` to the extracted Bazel source root and `JDK` to the Elide .16 EE
home. Use a new output directory for each build.

```sh
bazel --nohome_rc build --config=local //:trufflestar
server="$(bazel --nohome_rc info --config=local install_base)/A-server.jar"
integration/native/json/check --jdk "$JDK" --fork "$FORK" --server "$server"
integration/native/json/benchmark --jdk "$JDK" --fork "$FORK" --server "$server" \
  --toolchain "$ELIDE_TOOLCHAIN" --output dist/json-profile
codspeed run -m walltime --enable-profiler --skip-upload --config dist/json-profile/codspeed.yml
```

On an M5 Max with 48 GiB running macOS 26.6.2, the isolated image used
Shenandoah, `-O3`, Myna cells, Elide LLVM ThinLTO and local symbols without
PGO. Times include one process launch per 64 operations.

| Operation | [Original adapter](https://app.codspeed.io/elide-dev/trufflestar/runs/6b304f025ef89180edb7f559) | [Single pass](https://app.codspeed.io/elide-dev/trufflestar/runs/6b304f605ef89180edb7f565) | [Single pass with key reuse by position](https://app.codspeed.io/elide-dev/trufflestar/runs/6b304fc75ef89180edb7f579) |
| --- | ---: | ---: | ---: |
| TruffleData parse only | 15.6 ms | 15.3 ms | 14.9 ms |
| TruffleData to Starlark | 101.1 ms | 66.6 ms | **45.1 ms** |
| Bazel to Starlark | 90.7 ms | 94.7 ms | 92.2 ms |
| Bazel encode | 67.6 ms | 67.8 ms | 67.1 ms |
| Banda encode | — | — | **56.8 ms** |

The [paired comparison](https://app.codspeed.io/elide-dev/trufflestar/runs/compare/6b304f025ef89180edb7f559..6b304fc75ef89180edb7f579)
shows a 2.2× speedup in TruffleData-to-Starlark conversion including parsing.
The first profile showed recursive materialization, number reparsing and
repeated string conversions. The [adapter](../../integration/native/JsonBackend.java)
now fills pre-sized containers in one pass. The second profile exposed
per-key hashing and method handle calls for ASCII strings. The final version
checks repeated keys by position and uses the tape's ASCII string path.
The [encoder](../../integration/native/json/starlark.patch) copies plain strings
in bulk. These measurements cover this document shape. They do not predict
total build time or performance on escape-heavy data.

### macOS ARM64 query and build measurements

On an M5 Max with 48 GiB running macOS 26.6.2, the
[offline batch profile](https://app.codspeed.io/elide-dev/trufflestar/runs/6b304daf5ef89180edb7f528)
used the Elide .16 EE Shenandoah PGO image with symbols and ThinLTO.
Each value includes a fresh process and one query.

| Query | Workspace (ms) | Built-in (ms) |
| --- | ---: | ---: |
| Manifest | 178.9 | 181.0 |
| Hot function | 190.9 | 188.4 |
| Comprehensions | 197.7 | 196.3 |

With the same workspace evaluator, the JSON query took 181.8 ms with the
original TruffleData adapter and 182.5 ms with the Bazel decoder.
The JSON flamegraph showed both the native parser and our conversion code.
The query measured too much unrelated work to distinguish their costs.
The [warm client profile](https://app.codspeed.io/elide-dev/trufflestar/runs/6b304dc7930494c4554f2149)
measured 33.9 ms for the unchanged C++ build. Most client time was spent
waiting for the daemon.

For the same C++ target, a separate [stripped binary comparison](https://app.codspeed.io/elide-dev/trufflestar/runs/compare/6b304dee5ef89180edb7f531..6b304e025ef89180edb7f536)
measured 34.0 ms for published Preview 6 and 30.8 ms for the local Preview 7
candidate. The [reverse-order repeat](https://app.codspeed.io/elide-dev/trufflestar/runs/compare/6b304e545ef89180edb7f547..6b304e415ef89180edb7f541)
measured 33.5 and 31.9 ms. CodSpeed classified the repeat as unchanged.
Both pairs predate the single-pass JSON adapter. This candidate retained
client frame pointers and reused a server PGO profile collected before
switching the native library archives to ThinLTO.

### Packaged Preview 7 with single-pass JSON

The [repeated-manifest query](workspace/json/lockfile.bzl) constructs one
2,000-record document and calls `json.decode` 64 times. Each iteration reads
a different record and contributes to a checked target name. Run
`tools/codspeed/banda --binary PATH --package json_many -- --skip-upload`
for both decoders on the same executable.

| Local macOS ARM64 build | TruffleData (ms) | Bazel decoder (ms) |
| --- | ---: | ---: |
| [Original adapter](https://app.codspeed.io/elide-dev/trufflestar/runs/6b305255930494c4554f219c) | 317.9 | 280.1 |
| [Single-pass adapter with fresh PGO](https://app.codspeed.io/elide-dev/trufflestar/runs/6b30526e930494c4554f21a1) | **231.2** | 284.3 |

The [comparison](https://app.codspeed.io/elide-dev/trufflestar/runs/compare/6b305255930494c4554f219c..6b30526e930494c4554f21a1)
shows 27% less elapsed time with the default decoder. CodSpeed classified
the Bazel control as unchanged. Both builds used the same ThinLTO client
with frame pointers and stripped symbols. The second build trained a fresh
Shenandoah profile including JSON decoding and encoding. Within that binary,
the TruffleData query took 19% less time than the same query with Bazel's
decoder. A normal build may spend much less time processing JSON.

In the [unchanged C++ comparison](https://app.codspeed.io/elide-dev/trufflestar/runs/compare/6b305283930494c4554f21a5..6b3052965ef89180edb7f5af),
Preview 6 took 31.3 ms and the freshly trained Preview 7 candidate took
31.4 ms. CodSpeed classified the result as unchanged.

The local candidate used the server sources at `52325f2`. Its SHA-256 is
`c6a77af3c66259a13dccfe628ca3245924c461e394fd184b017c10e38aa9f72c`.


## Native compression, hashing and TLS

On Bemo builds, add `--bemo-gzip` to a TruffleCEL `--project` run to opt into one-shot compression of small JSON traces. A separate untimed batch build checks that the compressor ran. The default case keeps JDK gzip. Run both with the same binary, workspace archive and runner options.

The [native provider probes](../../integration/native/README.md#trace-compression-and-provider-comparisons) measure complete gzip members, contiguous SHA-256 inputs and fresh TLS handshakes separately. The [digest fixture](../../integration/native/check-digests) generates two offline CodSpeed cases for a 64 MiB Bazel copy action. Keep profiles local with `--skip-upload`.
