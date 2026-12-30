# Native host qualification

A cross-compiled client alone cannot qualify a host. Run the packaged executable on the target CPU and OS. Keep this separate from timing runs on the dedicated x86-64 benchmark runner.

## Banda platform matrix

| Host | AMD64 | ARM64 |
| --- | --- | --- |
| macOS | No native SDK in the pinned Elide release | Preview 10 tested on Apple silicon with macOS 26 |
| Linux | Preview 10 glibc and static musl, Haswell floor | Preview 10 glibc |
| Windows | Experimental MSVC build path, pending native verification | No native SDK in the pinned Elide release |

These are distribution targets for Banda. TruffleStar's standalone CLI is a development tool. [Elide .20 SDKs](https://github.com/elide-dev/graal/releases/tag/gvm-elide-25.7.0-elide.20) determine which Native Image builds can run on each host. The [Cosmo experiment](../../../tools/banda/cosmo) packages the three available macOS and Linux glibc applications. It does not change a Linux server into a Darwin or Windows executable. A six-host bundle requires each native payload and a successful test on each host. The builder rejects an incomplete manifest with `--require-all`.

## Bazel version qualification

**Disabled by default.** [Bazel version qualification](../../../.github/workflows/bazel-versions.yml) accepts manual runs on trusted main with `enabled=true`. Pushes, schedules and normal benchmark runs use the [workspace pin](../../../.bazelversion). The [source and executable checksums](../bazel-versions.json) include one release per major. Qualification never creates a tag, publishes a binary or feeds the hardware benchmark jobs.

| Upstream Bazel | Role | Native overlay status |
| --- | --- | --- |
| [7.7.3](https://github.com/bazelbuild/bazel/releases/tag/7.7.3) | Backward compatibility | [Adapted evaluator, client and server](../versions/7.7.3). Uses the 7.x JSON API and workspace semantics. Keeps the bundled gRPC and Netty pair because the older gRPC headers cannot satisfy Netty 4.2 validation. No project options or symlink reuse patch. |
| [8.9.0](https://github.com/bazelbuild/bazel/releases/tag/8.9.0) | Backward compatibility | [Adapted launcher and evaluator](../versions/8.9.0) with static Unix JNI. Uses upstream symlink handling and project options. |
| [9.4.0](https://github.com/bazelbuild/bazel/releases/tag/9.4.0) | Current release and bootstrap | Current overlays apply without fuzz. |
| [10.0.0rc5](https://github.com/bazelbuild/bazel/releases/tag/10.0.0rc5) | Forward compatibility | [Adapted gRPC server, startup options and filesystem watcher](../versions/10.0.0rc5). Uses the stock JNI library during qualification. |

Inspect the plan locally without downloading anything or starting CI.

```sh
python3 integration/native/release_matrix.py plan
python3 integration/native/release_matrix.py plan --expanded
python3 integration/native/release_matrix.py plan --expanded --line 10 --target linux-arm64
```

The default dispatch scope, `compare`, checks TruffleStar against each stock executable on Linux AMD64. It compares filegroup labels and sources in the catalog and package examples, follows symlinks and checks cycle and subpackage errors. The stock queries run in disposable workspaces. This test can pass before the corresponding Banda port exists.

All four stock comparisons [passed together](https://github.com/elide-dev/trufflestar/actions/runs/52140223068). Choose a native scope to also build a candidate. The Mac pool builds one version at a time.

```sh
# Compare only, across all four pins.
gh workflow run bazel-versions.yml --ref main -f enabled=true
# Compare and build just the 9.x control on glibc AMD64.
gh workflow run bazel-versions.yml --ref main -f enabled=true -f line=9 -f scope=linux-x86_64
# Compare and build 8.x on Apple silicon.
gh workflow run bazel-versions.yml --ref main -f enabled=true -f line=8 -f scope=macos-arm64
# Four comparisons and twelve native jobs, at most two native jobs at once.
gh workflow run bazel-versions.yml --ref main -f enabled=true -f line=all -f scope=all
```

Each native job verifies the chosen source and stock binary and applies the [version overlays](../port.py) to private source copies. Bazel 9.4.0 compiles TruffleStar. The selected release supplies the Bazel sources, server JAR, client build, training commands and stock reference.

### Native builds verified on December 27, 2026

These manual runs passed the optimized EE build with fresh PGO and ThinLTO, [package checks](../check), daemon reuse, persistent worker and Tier 2 compilation tests. The [Linux jobs](../../../.github/workflows/build-linux.yml) also matched stock Bazel on `rules_python` queries and documentation extraction. The downloaded artifacts matched their checksums. **Only Bazel 9.4.0 ships in Preview 10.** The candidates below are unpublished seven-day CI artifacts.

| Bazel source | Host | TruffleStar | Workflow run | `bazel-native` SHA-256 |
| --- | --- | --- | --- | --- |
| [7.7.3](https://github.com/bazelbuild/bazel/commit/90ec89d47183f40dc9c320e4a53a3b5a4a52dc69) | Linux AMD64 glibc | [dc7216f](https://github.com/elide-dev/trufflestar/commit/dc7216f6d4371debaae51f34a7cc3b9869aea1f5) | [52149361490](https://github.com/elide-dev/trufflestar/actions/runs/52149361490) | `f0c69ac7d7c076cb7db517794deb976a05bf3525bfe5bebed0e19eb734bc49d2` |
| [8.9.0](https://github.com/bazelbuild/bazel/commit/b8ba1a3e027f566d2b22b9a51d2f946cadc9830d) | Linux AMD64 glibc | [dc7216f](https://github.com/elide-dev/trufflestar/commit/dc7216f6d4371debaae51f34a7cc3b9869aea1f5) | [52149364595](https://github.com/elide-dev/trufflestar/actions/runs/52149364595) | `12207b8f0cbb63e2e0e359d6d67754c369f144e1c05a8588470d548edefeab29` |
| [10.0.0rc5](https://github.com/bazelbuild/bazel/commit/220b36d59e63de2472a7eb56fc42f5385eac6642) | Linux AMD64 glibc | [288e492](https://github.com/elide-dev/trufflestar/commit/288e4923833ed4f6aea000202f6609484aa6df5c) | [52146223479](https://github.com/elide-dev/trufflestar/actions/runs/52146223479) | `d765cdc7bbc00d0dd21669f9de5b74c6c66e8cdab44dbd917f934522de7fed28` |
| [7.7.3](https://github.com/bazelbuild/bazel/commit/90ec89d47183f40dc9c320e4a53a3b5a4a52dc69) | macOS ARM64 | [288e492](https://github.com/elide-dev/trufflestar/commit/288e4923833ed4f6aea000202f6609484aa6df5c) | [52146079273](https://github.com/elide-dev/trufflestar/actions/runs/52146079273) | `7eb9d0f369699e2554b8f783056502fe06fb69f32b639e3c486dc3e7d468458a` |

All four builds passed the [JIT regression test for conditionals](../../../tools/check-jit) with the default first-tier compilation threshold of 5,000 for workspace loads.

### Local qualification

For a local macOS ARM64 or Linux overlay check, use a fresh directory and the exact pin. This checks the current host's patch set only. Add `--static-musl` for the Linux AMD64 static variant.

```sh
work=$(mktemp -d)
version=9.4.0
python3 integration/native/release_matrix.py fetch "$work" --version "$version"
BANDA_QUALIFY_BAZEL="$version" integration/native/build-bazel \
  --bazel-archive "$work/bazel.tar.gz" --check-patches
```

For a full local build, put `$work/bin` first on `PATH`, export `BANDA_QUALIFY_BAZEL="$version"` and set `BANDA_BOOTSTRAP_BAZEL="$work/bootstrap/bazel"` when the version differs from the workspace pin. Follow the [optimized build](../README.md#optimized-build) using that same archive. Keep each version's outputs separate.

## CPU targets

[The shared CPU settings](../cpu.py) apply to the server, both PGO stages, the client, musl JNI and Zstandard, and the native profiling tools. They never use the builder's native CPU as a release target. The Elide LLVM check verifies the C and C++ feature macros before building.

| Host | Native Image | Native compiler |
| --- | --- | --- |
| Linux AMD64, glibc and musl | Haswell | x86-64-v3 with AES and PCLMUL, tuned for Haswell |
| Linux ARM64 | Armv8.1-A with AES and SHA2 | Armv8-A with CRC, LSE and crypto |
| macOS ARM64 | Apple M1 | Apple M1 |
| Windows AMD64, experimental | Haswell | MSVC `/arch:AVX2` |

On x86-64 the Native Image baseline requires AVX2, AES and carry-less multiplication. The compiler may use AVX-512F and AVX-512BW in eligible intrinsics after runtime checks. Bemo and TruffleData also carry specialized native routines with their own runtime checks. The JIT can use additional host features. The pinned SDK has no corresponding ARM64 runtime checks for ahead-of-time code.

**Prebuilt code can raise the minimum.** ThinLTO preserves target attributes on imported functions. Elide's Linux ARM64 libraries target `armv8.2-a+crypto+crc+dotprod`. Use that hardware level for the optimized Linux ARM64 distribution. Stock Bazel supplies embedded tools and JNI libraries outside the static musl rebuild. The Cosmo launcher keeps its portable startup code and selects a separately built payload.

For release qualification, exercise the same x86-64 binary on a Haswell-class host without AVX-512 and on a host with AVX-512F and BW. Record CPU features and hashes with each result. Check the full package, daemon edits and a Tier 2 guest compilation on each host before comparing latency or instruction counts.

## macOS ARM64

The Preview 10 ARM64 client and server both declare macOS 11.0 in `LC_BUILD_VERSION`. We tested the package on macOS 26. The published Preview 6 server declares macOS 26 as its minimum. For the [Preview 8 candidate on Elide .17](../results/instructions/stock17.json), the launcher, embedded server, profiler library and helper tools all declare macOS 11.0 for ARM64 in `LC_BUILD_VERSION`. The package tests ran on macOS 26.6.2. Run the same tests on older systems before claiming support there. A deployment target alone cannot establish that every required API is available.

To inspect a package, run `otool -arch arm64 -l` on the launcher, then extract its ZIP payload and inspect `bazel-server` and the helpers separately. Check both architectures of any universal helper before including it in another distribution.

## Linux arm64

Dispatch from trusted main using a fresh glibc build.

```sh
gh workflow run benchmarks.yml --ref main -f qualify_arm64=true
```

The [workflow](../../../.github/workflows/benchmarks.yml) checks for Linux aarch64 and verifies the arm64 Bazel and Elide LLVM digests. It uses the same EE, PGO, Clang and ThinLTO build as x86-64, leaving CPU selection to the arm64 compilers. The Apple M1 and Haswell flags are host-specific. The static musl distribution remains x86-64 only.

Require all of the following before recording a pass.

* [Package verification](../check) launches the combined executable with a fresh installation and requires Tier 2 compilation of guest code.
* [Daemon verification](../check-daemon) checks the server PID across edits and verifies shutdown.
* [Worker verification](../worker/check) forces a sandboxed copy and checks the worker PID, request count and output over two builds. A process-wrapper sandbox qualifies for this test. This does not prove kernel namespace isolation.
* Download the verified pair and validate the checksums. Save the run ID, source commit and native digest with the result.

```sh
gh run download "$RUN_ID" -n verified-bazel-linux-arm64 -D "$OUT"
(cd "$OUT" && sha256sum -c SHA256SUMS)
```

### Verified on Linux arm64

[Run 49228597972](https://github.com/elide-dev/trufflestar/actions/runs/49228597972) at [06ad8f9](https://github.com/elide-dev/trufflestar/commit/06ad8f9b7a2b473cd45cb005e0944c0745d52208) passed on the self-hosted Linux arm64 runner. The package check verified Shenandoah, no embedded JVM, TLS and Tier 2 compilation. The daemon reused its PID across a module reload and BUILD edit and shut down. Both worker builds used a process-wrapper sandbox and the same persistent worker. The downloaded stock and native checksums matched. The native binary also extracted and ran `version` offline in an Ubuntu 24.04 arm64 container.

The SHA-256 of the native executable is `dec6064f09bd2a82e7e220f5e632bae6a17dfaf7058b07b0f91723f9380f5c86`.

## Windows AMD64 qualification

Run [windows.yml](../../../.github/workflows/windows.yml) manually on a branch containing the port. The job verifies the Bazel and Elide EE inputs, configures the MSVC x64 toolchain, shortens build paths and invokes the native builder. PGO is on by default. To run in a local x64 Visual Studio developer prompt with Git, patch, curl, Python and Bazel 9.4.0 available, use the same [source archive](../../../README.md#build-banda-from-source).

```powershell
python integration/native/build-bazel --windows-amd64 --ee --no-obfuscate --pgo --bazel-archive C:\ts\bazel.tar.gz --output dist/banda.exe
```

The port selects Serial GC because the [Elide Shenandoah feature](https://github.com/elide-dev/graal/blob/gvm-elide-25.7.0-elide.20/substratevm/src/com.oracle.svm.hosted/src/com/oracle/svm/hosted/gc/shenandoah/ShenandoahFeature.java#L294-L296) supports macOS and Linux. Windows still requests continuations, lazy deoptimization and Truffle runtime compilation. The [Windows tests](../test_windows.py) cover inputs and packaging without running a Windows application.

Keep Windows out of the release manifest until the packaged client and server pass on Windows itself. Exercise extraction on NTFS, UTF-16 paths with spaces, concurrent first launch, daemon reuse, edits, shutdown and cleanup. Compare stock and native queries, runfiles, sandbox and persistent worker behavior. A WSL run exercises the Linux payload.
