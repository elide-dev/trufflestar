# Native host qualification

A cross-compiled client alone cannot qualify a host. Run the packaged executable on the target CPU and OS. Keep this separate from timing runs on the dedicated x86-64 benchmark runner.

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

## Windows port scope

Windows is unqualified. Start with native x86-64 Windows on NTFS. A Linux run under WSL covers the Linux executable only.

1. Pin a supported Windows GraalVM distribution and matching Bazel client sources. Teach [client_build.py](../client_build.py) to select the Windows compiler, linker and runtime libraries. Its non-Darwin optimization path currently assumes ELF linker flags. Start without PGO or ThinLTO.
2. Port the [client launch path](../client.patch) and [archive writer](../build-bazel) together. Package and locate `bazel-server.exe` and the required DLLs. Check PE executable extraction, UTF-16 paths with spaces, argument quoting, file locks and concurrent first launch.
3. Audit JNI resources in [metadata.py](../metadata.py), including compression, filesystem and local transport libraries. Verify TLS trust and remote execution with the loopback fixture. Fail if startup needs a JVM.
4. Adapt shell-dependent fixtures to Windows tools. Run batch and daemon builds with stock and native binaries on the same host. Verify junctions, runfiles, edits, persistent worker reuse, cancellation, shutdown and deletion of the output base. Require explicit evidence of the selected Windows sandbox before claiming isolation.
