# Native host qualification

A cross-compiled client alone cannot qualify a host. Run the packaged executable on the target CPU and OS. Keep this separate from timing runs on the dedicated x86-64 benchmark runner.

## Banda platform matrix

| Host | AMD64 | ARM64 |
| --- | --- | --- |
| macOS | No native SDK in the pinned Elide release | Preview 6 published and tested on Apple silicon |
| Linux | Preview 6 glibc and static musl, Haswell floor | Preview 6 glibc |
| Windows | Experimental MSVC build path, pending native verification | No native SDK in the pinned Elide release |

These are distribution targets for Banda. TruffleStar's standalone CLI is a development tool. [Elide .17 SDKs](https://github.com/elide-dev/graal/releases/tag/gvm-elide-25.7.0-elide.17) determine which Native Image builds can run on each host. The [Cosmo experiment](../../../tools/banda/cosmo) packages the three available macOS and Linux glibc applications. It does not change a Linux server into a Darwin or Windows executable. A six-host bundle requires each native payload and a successful test on each host. The builder rejects an incomplete manifest with `--require-all`.

## macOS ARM64

The published Preview 6 server declares macOS 26 as its minimum. For the [Preview 7 candidate on Elide .17](../results/instructions/stock17.json), the launcher, embedded server, profiler library and helper tools all declare macOS 11.0 for ARM64 in `LC_BUILD_VERSION`. The package tests ran on macOS 26.6.2. Run the same tests on older systems before claiming support there. A deployment target alone cannot establish that every required API is available.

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

The port selects Serial GC because the [Elide Shenandoah feature](https://github.com/elide-dev/graal/blob/gvm-elide-25.7.0-elide.17/substratevm/src/com.oracle.svm.hosted/src/com/oracle/svm/hosted/gc/shenandoah/ShenandoahFeature.java#L294-L296) supports macOS and Linux. Windows still requests continuations, lazy deoptimization and Truffle runtime compilation. The [Windows tests](../test_windows.py) cover inputs and packaging without running a Windows application.

Keep Windows out of the release manifest until the packaged client and server pass on Windows itself. Exercise extraction on NTFS, UTF-16 paths with spaces, concurrent first launch, daemon reuse, edits, shutdown and cleanup. Compare stock and native queries, runfiles, sandbox and persistent worker behavior. A WSL run exercises the Linux payload.
