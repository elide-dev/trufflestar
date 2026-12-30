# Banda development builds and TruffleStar CLI benchmarks

For the published binaries, see [Preview 7 compared with Preview 6 and stock Bazel](https://github.com/elide-dev/banda/tree/v9.4.0-trufflestar.7/benchmarks/preview-7). The tables below cover an earlier build.

See the [daemon memory comparison](memory) for the latest candidate and the [evaluator and launcher measurements](evaluator.md) for CodSpeed profiles. These samples predate the CodSpeed optimizations, TruffleData 0.29.0 and Bemo 0.7.0. The original report is in [the earlier candidate tree](https://github.com/elide-dev/trufflestar/tree/d27f5f4/integration/native/results). See the [profiling guide](../../../tools/codspeed) for separate development measurements.

On an Apple M5 Max, a BUILD edit on the TruffleCEL probe took **34.09 ms** with the candidate, **45.96 ms** with Preview 6 and **56.54 ms** with stock Bazel 9.4.0. Median sampled peak server memory during that edit fell from 775.5 MiB in Preview 6 to 473.3 MiB in the candidate.

The candidate and Preview 6 were within 6 ms of each other on the first C++ build. **Unchanged C++ builds regressed by 23%** from 32.24 ms to 39.75 ms. The candidate's built-in evaluator took 40.03 ms on the same operation. Switching evaluators did little to change that result. Both native releases were faster than stock on this fixture.

These are measurements of one host and two small targets. The [method](#what-the-tables-measure) describes training overlap, warm caches and execution order. [Reproduction commands](#reproduce-the-comparison) and raw samples are below.

## C++ fixture

| Build | Configuration | Median ms | Min ms | Max ms | Server MiB |
| --- | --- | ---: | ---: | ---: | ---: |
| First | Stock | 6,142.35 | 6,096.07 | 6,443.78 | 501.6 |
| First | Preview 6 | 5,107.92 | 4,940.82 | 5,335.60 | 454.1 |
| First | Candidate | 5,113.83 | 4,910.99 | 5,358.59 | 340.6 |
| First | Candidate built-in | 5,016.23 | 4,894.06 | 5,216.22 | 305.6 |
| Unchanged | Stock | 69.55 | 65.62 | 89.88 | 414.8 |
| Unchanged | Preview 6 | 32.24 | 31.14 | 33.95 | 472.1 |
| Unchanged | Candidate | 39.75 | 38.01 | 42.44 | 355.3 |
| Unchanged | Candidate built-in | 40.03 | 38.51 | 70.80 | 320.2 |

## TruffleCEL probe

| Build | Configuration | Median ms | p95 ms | Max ms | Server MiB |
| --- | --- | ---: | ---: | ---: | ---: |
| Unchanged | Stock | 48.35 | 66.35 | 66.87 | 483.6 |
| Unchanged | Preview 6 | 40.67 | 56.71 | 56.83 | 766.9 |
| Unchanged | Candidate | 30.53 | 33.66 | 34.28 | 472.0 |
| Unchanged | Candidate built-in | 32.36 | 45.77 | 51.28 | 455.0 |
| Unchanged | Candidate interpreter | 32.70 | 47.70 | 49.22 | 452.4 |
| Unchanged | Candidate forced JIT | 32.47 | 45.91 | 55.61 | 470.2 |
| BUILD edit | Stock | 56.54 | 75.50 | 84.79 | 486.5 |
| BUILD edit | Preview 6 | 45.96 | 67.34 | 73.65 | 775.5 |
| BUILD edit | Candidate | 34.09 | 41.79 | 44.29 | 473.3 |
| BUILD edit | Candidate built-in | 37.03 | 53.59 | 64.06 | 455.4 |
| BUILD edit | Candidate interpreter | 36.88 | 46.87 | 50.85 | 455.3 |
| BUILD edit | Candidate forced JIT | 33.99 | 51.39 | 52.99 | 470.2 |
| .bzl edit | Stock | 56.11 | 78.76 | 79.01 | 487.2 |
| .bzl edit | Preview 6 | 45.30 | 60.97 | 67.98 | 783.2 |
| .bzl edit | Candidate | 33.36 | 38.39 | 43.98 | 474.4 |
| .bzl edit | Candidate built-in | 36.86 | 49.24 | 49.84 | 457.4 |
| .bzl edit | Candidate interpreter | 35.68 | 53.98 | 55.27 | 455.5 |
| .bzl edit | Candidate forced JIT | 45.11 | 54.97 | 58.04 | 471.2 |

## Standalone CLI

The unprofiled EE CLI had the lowest median on the loop. EE with PGO was 0.34 ms faster on the catalog and 12.89 ms slower on the loop. Keep the unprofiled builds available for loop-heavy packages. These are fresh process launches, so the timings do not predict throughput in a long-running Java host.

| Workload | Launcher | Median ms | Min ms | Max ms |
| --- | --- | ---: | ---: | ---: |
| catalog | `trufflestar` | 187.23 | 181.87 | 247.02 |
| catalog | `trufflestar_native` | 12.00 | 11.41 | 13.75 |
| catalog | `trufflestar_native_ee` | 11.58 | 10.76 | 13.43 |
| catalog | `trufflestar_native_pgo` | 11.24 | 10.50 | 12.02 |
| loop | `trufflestar` | 202.35 | 197.55 | 283.01 |
| loop | `trufflestar_native` | 28.60 | 28.00 | 34.81 |
| loop | `trufflestar_native_ee` | 27.04 | 26.37 | 37.26 |
| loop | `trufflestar_native_pgo` | 39.93 | 38.97 | 45.96 |

## What the tables measure

All measurements were taken on an Apple M5 Max, macOS arm64, Darwin 25.6.0, on 2026-12-26. Stock is upstream Bazel 9.4.0. Preview 6 is the published macOS executable. Candidate is the local `9.4.0-trufflestar.7` build with Elide GraalVM 25.7.0-elide.16, GraalPy parser sources 25.7.0-elide.16.2 and LLVM 2026.12.5. Both Banda defaults use workspace evaluation. The built-in control disables TruffleStar in the candidate. Client, server, JVM and runtime changes all contribute to end-to-end differences.

- **C++ fixture.** Eight trials per configuration with order rotated each time. The first build uses a fresh output base, primed downloads and warm OS caches. It compiles two source files and links an executable. The unchanged build reuses the same PID and runs no actions. Each invocation checks program output. This is the project shape used to train Banda, so it measures a familiar workload. On macOS, the first build includes local C++ toolchain configuration.
- **TruffleCEL probe.** The held-out project contains a small [added rule](../../../tools/heldout/ts_probe.bzl) that writes a version and sorted input list. Each configuration runs 30 cycles in a primed daemon in fixed configuration order. Each cycle repeats an unchanged build, changes the BUILD version and edits a loaded module. Output and PID must match expectations every time. The interpreter control disables Truffle compilation. The forced JIT control compiles the probe immediately and synchronously. A separate preflight checks module reuse, invalidation and Tier 2 compilation. Only the probe target is built. Sequential runs can be affected by host drift.
- **Server MiB.** Median of sampled peak server RSS during each command, excluding clients and compiler processes. Sampling every 10 ms can miss short peaks. Wall time includes client launch through exit. The tables retain all outliers. The p95 column uses nearest rank.
- **Standalone CLI.** Twelve rotated launches per binary per workload after an untimed validation. Each launch includes a new process and runtime. The [CLI harness](../../../tools/bench-cli) checks the catalog against starlark-go and the loop's 400,000 comprehension iterations against a separately computed sum. The CLI trained on [a different package](../../../tools/pgo/train.star). The JVM row includes Bazel's generated Java launcher. Its digest identifies the launcher script alone.

[Raw C++ samples and hashes](preview-7/build.json) · [Raw incremental samples and hashes](preview-7/edits.json) · [Raw CLI samples and hashes](preview-7/cli.json)

In the JSON, `native` is the candidate and `baseline-1` or `baseline` is Preview 6. In the incremental file, `default` uses the candidate's shipping settings and `jit` is the forced compilation control.

## Reproduce the comparison

Run from the TruffleStar root on an otherwise idle machine. Install Bazelisk as `bazel` with upstream Bazel 9.4.0, Go 1.25+, Python 3.12+, Xcode on macOS or the host C/C++ toolchain on Linux. Keep a separate copy of the [published Preview 6 binary](https://github.com/elide-dev/banda/releases/tag/v9.4.0-trufflestar.6) at `dist/preview6`. Check its digest before running it. The stock launcher and Banda must resolve to different files.

Follow the [source archive instructions](../../../docs/how-it-works.md#build-banda-from-source) and set `ELIDE_TOOLCHAIN` to the extracted Elide LLVM 2026.12.5 prefix. Use the matching platform. This run used the Apple silicon Clang 23.1.8 and LLD binaries with Xcode's SDK. The builder applies code PGO, advanced obfuscation and constant blinding. The optional heap profiling pass was off.

```sh
integration/native/build-bazel --bazel-archive /tmp/bazel-9.4.0.tar.gz \
  --pgo --optimize-client --toolchain "$ELIDE_TOOLCHAIN" --release-files \
  --output dist/banda-preview7
(cd dist/banda-preview7.files && shasum -a 256 -c SHA256SUMS)
bazel --nohome_rc build --config=local //:trufflestar //:trufflestar_native \
  //:trufflestar_native_ee //:trufflestar_native_pgo
tools/bench-cli --pgo --runs 12 --json dist/cli.json
tools/bench-build --release --runs 8 --require-metrics \
  --native dist/banda-preview7 --baseline-native dist/preview6 --json dist/build.json
tools/report-bench dist/build.json
curl -fLsS https://codeload.github.com/elide-dev/trufflecel/tar.gz/b2d861b04420fa6640a98fe9a3390358fb4d76a7 \
  -o dist/heldout.tar.gz
tools/bench-build --held-out dist/heldout.tar.gz --runs 30 --require-metrics \
  --native dist/banda-preview7 --baseline-native dist/preview6 --json dist/edits.json
```

The [C++ harness](../../../tools/bench-build) resolves Bazelisk to the underlying executable. The [incremental harness](../../../tools/bench_project.py) verifies the archive SHA-256 before extraction. Both ignore Bazel rc files and disable repository downloads for timed builds. See the [counter notes](../README.md#compare-cold-and-warm-builds) before comparing platforms. Rebuilding with fresh profiles can change executable hashes.
