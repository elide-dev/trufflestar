# Upstream Bazel builds

Use this suite to compare Banda with stock Bazel on the same real source trees. Start with the [published results](https://github.com/elide-dev/banda/tree/main/benchmarks/preview-11) or [run the suite](#run-locally). The benchmark builds the named production libraries. It does not time a repository-wide test suite.

| Workload | What the edit exercises | Language |
| --- | --- | --- |
| [Brotli](https://github.com/google/brotli) | Encoder library, editing `c/enc/encode.c` | C |
| [Snappy](https://github.com/google/snappy) | Small compression library, editing `snappy.cc` | C++17 |
| [RE2](https://github.com/google/re2) | Regular expression engine and Abseil dependencies, editing `re2/re2.cc` | C++17 |
| [Abseil](https://github.com/abseil/abseil-cpp) | String utilities, editing `absl/strings/str_cat.cc` | C++17 |
| [Flogger Checks](https://github.com/google/flogger) | One source, one class, a small control for fixed costs | Java 8 |
| [Flogger](https://github.com/google/flogger) | Three-source Google logging facade over the 72-source API and backend | Java 8 |
| [Dagger](https://github.com/google/dagger) | Hilt processor intermediate representation and root validation, three Kotlin sources | Kotlin 2.2 |
| [TruffleCEL](https://github.com/elide-dev/trufflecel) | Parser and Truffle annotation processing, 65 sources | Java 25 |
| [Guice](https://github.com/google/guice) | Core dependency injection library, 249 sources | Java 11 |
| [Closure Compiler](https://github.com/google/closure-compiler) | Compiler library, generated protobufs and annotation processing, 767 sources | Java 21 |

[projects.json](projects.json) pins each repository commit, source archive SHA-256, target, edited file, expected archive or JAR and compatibility flags. The source counts describe the requested compile. Flogger contributes two different targets from the same archive. TruffleData core remains an optional case, selectable with `--project truffledata`.

Native targets use the same host C/C++ toolchain with stock and Banda. The Elide worker comparison applies to Java and Kotlin only. In a disposable checkout the native edit appends one external marker function to a translation unit. The original BUILD files stay intact. The [native checks](native.py) require the requested compile and archive actions, the marker in the edited object, unchanged hot output, no extra actions and byte-for-byte object parity in archive order. Archive timestamps and symbol directories are excluded from the comparison.

## Read the comparisons

* **Stock** runs the checksum-verified [Bazel 9.4.0 release](https://github.com/bazelbuild/bazel/releases/tag/9.4.0) with upstream compiler rules and local OpenJDK 25.0.2+10.
* **Banda** runs the current native server with its default TruffleStar settings and the same compiler configuration. Compare this pair first to isolate the server and client changes.
* **Banda + Elide** adds [rules_elide at 091d8906](https://github.com/elide-dev/rules_elide/tree/091d8906e7869c6ebd4e8ebb7fa43405a929babf) and [Elide 1.7.0-rc.4](https://github.com/elide-dev/elide/releases/tag/v1.7.0-rc.4). The compiler shim, extra dependencies, tool builds and fallback costs are part of this comparison. This measures the combined stack. It cannot isolate the speed of a compiler.

The pinned Elide compiler emits JNI headers. A header output request alone no longer sends an action to stock JavaBuilder. The adapter still uses stock JavaBuilder to confirm possible strict dependency violations and to handle unsupported requests. The report distinguishes the requested target from all recorded routes. For example, `stock / mixed` means the requested target went to stock and Elide compiled something else. A retry may produce more than one log entry. The stock and Banda-only controls reject Elide dispatch. For Guice and Flogger only, the Elide overlay resolves rules_jvm_external 7.3 because earlier versions request the removed rules_java 10 compatibility extension.

Elide rejects Dagger's Kotlin 2.1 settings. All lanes use Kotlin 2.2 language and API levels with JVM target 1.8 and class-based lambdas and SAM conversions. This preserves the generated Java interface adapter across both rules versions. The stock graph resolves rules_kotlin 2.3.20 and the Elide graph resolves 2.5.0. [kotlin.py](kotlin.py) checks the actual launcher and compiler flags in build events and rejects silent Kotlin fallback. All edits and toolchain overlays take place in disposable copies.

## Run locally

Use an idle native Apple silicon Mac or Linux x86-64 host. Install Python 3.12 or newer, Git, curl, the platform build tools, [OpenJDK 25.0.2+10](https://jdk.java.net/archive/) and [CodSpeed runner 5.8.3](https://github.com/CodSpeedHQ/runner/releases/tag/v5.8.3). On macOS put Homebrew Bash first in PATH. On Linux provide systemd and permission to profile using perf events. The harness skips CodSpeed host setup and uploads. The local CodSpeed profiles and raw Bazel events may include local paths.

Build [Banda from this checkout](../../integration/native/README.md) with the release configuration and use the stock Bazel executable for the host, without a Bazelisk wrapper. Run from the repository root with JAVA_HOME pointing at the benchmark JDK.

```sh
tools/upstream/bench --stock dist/bazel --banda dist/bazel-native \
  --jdk "$JAVA_HOME" --jobs 4 --rounds 3 --output dist/upstream-01
cat dist/upstream-01/summary.md
```

Select `--suite native` for C and C++, `--suite jvm` for Java and Kotlin or omit the selector to run all ten targets. Install `ar` from the host toolchain for the native comparison. For a quick check add `--project flogger-checks --rounds 1`. Repeat `--project` to select a subset. Choose `--candidate banda` or `--candidate elide` for only that comparison with stock. Pass `--previous dist/upstream-01/results.json` and use a fresh output directory for a trend report. Use `--cache` for verified project tarballs and `--repository-cache` for Bazel's shared download cache.

### Maven downloads

The untimed fetch prefers [pkg.st](https://pkg.st/) for Maven Central. The [downloader configuration](../../bazel/maven-downloader.cfg) keeps the original Central URL as a fallback. Compiler protobuf JARs retain their pinned SHA-256 values.

Guice and Closure Compiler also resolve dependencies through Coursier. Those rules derive repository URLs from cache paths. [The fetch helper](pkgst.py) runs the project’s own Coursier command against pkg.st, stages the files under the declared Central repository in the trial’s temporary cache and reruns the original resolution. It preserves dependency versions, exclusions and checksum requirements. The temporary launcher is replaced by a link to the original Java executable before timing. Neither project needs edits for the mirror. All timed builds disable repository downloads.

## Compare the Cosmo launcher

Use a [verified Preview 11 bundle](../banda/cosmo) and the native release for the host. The example uses macOS ARM64. On Linux AMD64 use the `linux-x86_64` payload.

```sh
work="$PWD/dist/cosmo-preview-11"
native="$work/payloads/bazel-9.4.0-trufflestar-native-darwin-arm64"
chmod +x "$native"
tools/upstream/bench --release-tag v9.4.0-trufflestar.11 --banda "$native" --compare-cosmo "$work/banda.com" \
  --cosmo-sha256 "$(shasum -a 256 "$work/banda.com" | cut -d ' ' -f 1)" \
  --checksums "$work/SHA256SUMS" --jdk "$JAVA_HOME" \
  --rounds 3 --jobs 4 --output dist/cosmo-projects
```

The harness checks the bundle digest and the selected member against the release manifest. It rotates direct native execution and `/bin/sh banda.com` for each target. A speedup below 1× means the bundle took longer. Every timed Cosmo command includes the loader and payload extraction. The separate [launcher test](../banda/cosmo/bench.py) measures one-time installation and the installed copy.

## Compare native workers

Use the same Banda executable on both sides. This example reproduces the [three-round worker comparison](../../integration/native/results/upstream/workers.md) for Java with Flogger and Kotlin with Dagger.

```sh
tools/upstream/bench --banda dist/bazel-native --jdk "$JAVA_HOME" \
  --compare-workers --project flogger --project dagger \
  --jobs 4 --rounds 3 --install-elide-once --output dist/worker-comparison
```

The control uses the pinned rules' worker defaults, including resident compilers. Both sides keep the same local JDK, Error Prone behavior, Java system classes, dispatcher logging and Kotlin settings. The ordinary Banda + Elide comparison uses the tuned settings. The [launcher and toolchain](workers.bzl) change three things.

* Each builder keeps at most one resident native compiler. The native JVM tools image gets two JIT threads, a 100-invocation threshold and a 512 MiB heap cap. Persistent javac opts into Elide's digest-checked classpath cache. Elide decides which requests are eligible. Kotlin uses the native dependency reporting APIs. Single-worker reuse trades concurrency for memory on independent compiles.
* Only the JavaBuilder adapter runs with Serial GC, first-tier compilation and a 16–256 MiB JVM heap. The compiler runs in a separate process. The launcher expects the default directory-based runfiles on the supported hosts.
* The worker protocol uses the matching published protobuf-java runtime, selected from the resolved protobuf module and pinned by SHA-256. The exec-only toolchain also requires the Java shim transition for Java projects. Build events must show the two worker protocol compiles using that archive and no application compilation using it. Other protobuf versions need a verified archive in [stack.py](stack.py).

`--install-elide-once` fetches one verified Elide release into a temporary directory and checks its version, compiler capabilities and Java launcher before timing. The probes exit before the first trial. Each Elide build uses Bazel's repository override to point at that installation. Omit the flag to extract the release separately during each batch fetch and include first-launch costs on every cold build. Neither mode reuses Bazel outputs or worker processes between trials. Compare runs with the same installation policy.

The worker comparison rejects changes to compiler route counts or output class bytes. It measures the whole set of changes, including building the compiler tools. The worker timings in `elide_javac_ms` come from completed JavaBuilder dispatches. They exclude server startup, compiler bootstrapping and stock fallbacks. The suite does not turn on selective source recompilation or Kotlin incremental caches. Those modes need per-request inputs and output directories that these JAR-producing actions do not provide.

## Measurement and checks

1. Rotate the first lane by project and round. Run one lane at a time. Each starts with a new checkout and output base. All lanes ignore rc files and disable the disk action cache. A separate batch fetch populates repositories without starting a persistent server. Dependency resolution uses `--lockfile_mode=off` for the different module graphs. Project snapshots and compiler releases are pinned, while transitive registries and system tools can still change.
2. CodSpeed walltime profiles three ordered commands once per trial with zero warmups. **Cold** starts the daemon and builds with no existing outputs. Dependency downloads, tool installation and OS page-cache eviction are outside the experiment. **Warm** adds a marker function to one native source or appends a comment to one JVM source and requires recompilation on the same daemon. **Hot** repeats that command unchanged and permits only the workspace status action. The timed commands use `--nofetch --repository_disable_download`.
3. Join the daemon samples to each CodSpeed round using its monotonic timestamps. Reject missing samples, restarts, unexpected phase order and extra rounds. Sample roughly every 10 ms. Sample only the PID in Bazel’s server PID file. RSS is the peak for that daemon alone. The client, workers, compilers, actions and sampler are excluded. Short peaks can be missed. Wall time includes the launcher, client and build. macOS can prevent profiler attachment to system tools such as sandbox-exec.
4. Check the Build Event Protocol for success, actual compiler work and output digests. Check the warm and hot JAR digest against disk, ZIP integrity and the edited class. Stock and Banda must match class bytes. Cross-compiler comparisons require identical class names and disclose byte differences. Dagger compares public JVM signatures for every class using `javap`. These checks do not establish behavioral equivalence.
5. Report the median paired baseline/candidate time ratio for each phase. The bracketed range is the minimum and maximum paired speedup. The absolute columns are separate medians. The RSS delta is the median paired difference in MiB. Treat three rounds as a regression screen and repeat close calls. The runner excludes incomplete comparisons, retains successful independent trials and exits nonzero on failures.

Each run writes `results.json` with binary hashes, source pins, per-round time in nanoseconds, RSS in bytes, sample counts, Bazel analysis and execution times, critical paths and output hashes. Look in `local/<project>-<round>-<lane>/` for fetch and run logs, build events and `profile/samply-profile.json.gz`.

## Post-GC RSS and peak RSS

**Post-GC RSS** is the main memory comparison. It measures how much of the Bazel server stays resident after a confirmed collection and 12 seconds without commands. Each target gets the median of three trials. The headline gives the median of those target medians, with each target weighted equally.

**Peak RSS** is the highest sampled server RSS across all three build commands in one trial. Take the maximum first, then the median of the three trials. The phase tables also show separate peaks for the first build, source edit and unchanged build.

Once CodSpeed has closed all three timing windows, the harness samples the daemon, then sends one ordered request with the same startup options and output base.

```sh
bazel info server_pid used-heap-size committed-heap-size gc-count \
  used-heap-size-after-gc gc-count committed-heap-size
```

[Bazel processes these keys in order](https://github.com/bazelbuild/bazel/blob/9.4.0/src/main/java/com/google/devtools/build/lib/runtime/commands/InfoCommand.java#L239-L251). [The middle item calls System.gc()](https://github.com/bazelbuild/bazel/blob/9.4.0/src/main/java/com/google/devtools/build/lib/runtime/commands/info/UsedHeapSizeAfterGcInfoItem.java). We require the same PID and a higher collection count in that request. A single request can advance the counter more than once. We record RSS when the command returns and again after 12 seconds without any commands. This gives the runtime time to release pages. Bazel’s normal idle tasks remain enabled and can perform additional work.

**RSS change after GC** subtracts the pre-request reading from the settled reading in each trial. A negative number means fewer pages were resident. The difference also reflects work during idle time and when the runtime returns pages to the OS. It cannot tell us how much garbage was collected. The terms cold, warm and hot describe the build commands only.

The per-trial `retention` object records all three RSS observations in bytes, GC counts, elapsed time for the entire info request, the idle interval and Bazel’s rounded heap readings. The heap numbers exclude some native and mapped memory that contributes to RSS. Server RSS excludes the client, compiler workers and actions throughout. Results predating schema 4 have no post-collection measurement. Each trial adds at least 12 seconds outside the benchmark timings.

## Replay a published release

Use the [published release workflow](../../.github/workflows/release-benchmarks.yml) to measure the exact downloads. The Mac runs on `macos-arm64-cipool`, a shared Apple silicon CI pool. Linux runs on the dedicated `linux-amd64-hwbench` runner. The jobs use fresh workspaces, homes and caches. Hardware, compiler installation and OS caches can differ between hosts. Each suite records the host and executable digests.

```sh
gh workflow run release-benchmarks.yml -R elide-dev/trufflestar --ref main -f host=macos-arm64 -f suite=upstream
gh workflow run release-benchmarks.yml -R elide-dev/trufflestar --ref main -f host=linux-amd64 -f suite=fixtures
```

Linux is the default. The release tag defaults to `v9.4.0-trufflestar.11`. Use `host=macos-arm64` or `host=both` only when the shared Mac pool has capacity. To benchmark an older release locally, pass `--release-tag` with its full tag and select that executable with `--banda`. The [SHA-256 pins](../banda/pins) identify reviewed TruffleStar release manifests. Each job verifies the downloaded executable and version before launching it.

- **Upstream** profiles all default targets. Select `native` for C and C++ or `jvm` for Java and Kotlin. Download `published-<platform>` for `summary.md` and `results.json`. The revision in this report identifies the harness checkout. The `banda` object identifies the measured executable by version and SHA-256.
- **Fixtures** compares with stock and Preview 10. The [replay script](../banda/benchmark_release.py) records eight C++ trials in `build.json` and 30 edit cycles per configuration on a TruffleCEL rule in `edits.json`. See the [published data and charts](https://github.com/elide-dev/banda/tree/main/benchmarks/preview-11).

To test Preview 8’s compilation policy on Preview 7, select an upstream suite and set `first_tier` to `5000`. Set it to `400` for the reverse comparison. The equivalent local options are `--candidate banda --first-tier-threshold 5000`. The override applies only to Banda. Both sides use the same stock compilers. The JSON and Markdown identify the override, and trend comparisons require the same setting. Leave `first_tier` at `default` for release numbers.

## Continuous runs

[Native Bazel benchmarks](../../.github/workflows/benchmarks.yml) calls the [upstream workflow](../../.github/workflows/upstream.yml) on qualifying main pushes, weekly on Monday at 04:17 UTC and by manual dispatch with `upstream` enabled on main. Linux AMD64 reuses the verified glibc release on dedicated hardware after the existing measurements finish. Pushes and scheduled jobs leave the shared Mac pool free. A manual run with both `upstream=true` and `macos=true` also builds the same revision on macOS ARM64 with EE, PGO and the optimized client. The [bootstrapper](bootstrap-ci) verifies tools and uses a temporary home directory.

CI uses a fresh Elide extraction per trial. Each platform writes a GitHub step summary and retains only the summary and JSON artifact for 90 days. The comparison uses the last available successful main report on the same platform. Changes in host configuration, source pins, measurement code, compiler versions or job settings suppress trends. A changed router selection suppresses that candidate's trend. Keep the two platforms separate.

To refresh a case, check the upstream revision, update the archive hash and target in the manifest, and run all three lanes. Update the [Elide release and artifact hashes](../elide-release.json) together. The [overlay](stack.py) and VS Code build share this pin. Run the offline protocol tests with `python3 -m unittest discover -s tools/upstream`.
