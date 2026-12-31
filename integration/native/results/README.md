# Native Bazel build measurements

Start with the [Preview 11 release measurements](preview-11) for the final Linux and Mac binaries.

See the [Preview 8 release results](https://github.com/elide-dev/banda/tree/97f8d110c4d88e981ca3c0cb7d75881baa22a33a/benchmarks/preview-8/fixtures.md) for the verified downloads, peak and post-GC server memory, instruction counts and comparisons with Preview 7.

The [upstream project pilot](upstream) compares cold, incremental and unchanged builds across six Java and Kotlin targets. The [reproduction guide](../../../tools/upstream) covers macOS ARM64 and Linux AMD64, compiler routing and the CI comparison with the previous run.

See the [Preview 7 comparison on Elide .17](instructions) for end-to-end latency, client and daemon instructions, RSS and the effect of workspace link reuse. The [memory report](memory) explains the initial Shenandoah and Netty changes. The [standalone profiles](instructions/standalone.md) cover TruffleStar range iteration. See the [evaluator and launcher measurements](evaluator.md) for the end-to-end CodSpeed comparisons. See the [Bazel 9.4.0 release comparison](release.md) for default workspace builds, incremental edits and standalone CLI launches. The historical runs below used earlier binaries and evaluator settings. To reproduce a historical run, use its source revision and pinned Bazel version.

## Static Elide musl on `linux-amd64-hwbench`, 2026-12-13

The [static build](../README.md#static-linux-x86-64-distribution) at [1c11c8c](https://github.com/elide-dev/trufflestar/commit/1c11c8cd4b8ee9465aecfded2fabb9395ff51efc) ran **3.49× faster cold and 2.22× faster warm** than the stock daemon. The 91 MiB distribution includes the launcher, server and six helpers. All eight executables passed the static ELF checks. In a scratch container the binary printed its version offline and evaluated a BUILD file with access to the Bazel Central Registry.

The [first run](linux-amd64-musl.json) rotated the three distributions through ten cold and unchanged builds per configuration on the same guest. The native JIT rows use the same opt-in package. Both optimized servers used profiles trained on this project shape. The [second run](linux-amd64-musl-thp-off.json) set `MIMALLOC_ALLOW_THP=0` for the benchmark process and its children. Each file includes separate native interpreter and built-in evaluator controls. The glibc executable is `baseline-1` in both files.

| Run | Daemon | Cold | Warm | Cold instructions | Warm instructions | Cold server RSS | Warm server RSS |
| --- | --- | ---: | ---: | ---: | ---: | ---: | ---: |
| Default | Stock JVM | 1,798.14 ms | 75.43 ms | 42.097 B | 1,707 M | 343 MiB | 364 MiB |
| Default | glibc JIT | 517.52 ms | 29.59 ms | 4.228 B | 155 M | 360 MiB | 374 MiB |
| Default | musl JIT | 515.10 ms | 34.00 ms | 4.201 B | 156 M | 445 MiB | 512 MiB |
| THP off in mimalloc | Stock JVM | 1,791.14 ms | 79.00 ms | 41.732 B | 1,894 M | 343 MiB | 364 MiB |
| THP off in mimalloc | glibc JIT | 521.02 ms | 29.92 ms | 4.229 B | 155 M | 360 MiB | 375 MiB |
| THP off in mimalloc | musl JIT | 509.06 ms | 32.42 ms | 4.213 B | 157 M | 366 MiB | 390 MiB |

* The default musl build matched glibc closely on cold time. Warm time was 15% higher. In each run one of the ten musl JIT warm builds took about 784 ms. The other nine finished in 30–36 ms. Both outliers are included in the medians. Their instruction counts were similar to the other warm trials. The built-in evaluator also had warm outliers at 788 ms and 1,036 ms. The cause is unresolved.
* Disabling transparent huge pages in mimalloc reduced median musl warm server RSS by 122 MiB on this guest. The client peak fell from 20.3 to 9.7 MiB. The binary keeps the allocator defaults because the tradeoff may vary by host and workload. The setting applies to the process and does not change the kernel configuration.
* Times are end-to-end medians. Instructions combine client and server within each invocation and exclude compiler processes. RSS is the median of the sampled server peaks. The [method below](#build-and-measurement-details) covers measurement limits.

Two clean Actions builds at the same revision ran five additional trials each on the same guest. They used the default allocator settings and included batch controls.

* The [musl workflow](https://github.com/elide-dev/trufflestar/actions/runs/49177208838) measured 516.64 ms cold and 34.19 ms warm, compared with 1,809.66 ms and 78.01 ms for stock. One hardware counter returned zero on the first attempt. The [recorded samples](linux-amd64-musl-ci.json) come from the complete second attempt with the same binaries and all counters required.
* The [glibc workflow](https://github.com/elide-dev/trufflestar/actions/runs/49177209896) measured 530.38 ms cold and 32.12 ms warm, compared with 1,803.80 ms and 81.24 ms for stock. The [glibc samples](linux-amd64-glibc-ci.json) also include a 781 ms warm JIT trial, so the intermittent pauses occurred with both runtime libraries.

To repeat the comparison with both distributions on the same host, run the following twice, adding `MIMALLOC_ALLOW_THP=0` before the second invocation and choosing a new output filename.

```sh
tools/bench-build --stock /path/to/bazel-9.3.3 --daemons --runs 10 --require-metrics \
  --baseline-native dist/bazel-native-linux-amd64 \
  --native dist/bazel-native-linux-amd64-musl --json dist/perf-linux-musl.json
```

## Optimized native Bazel, 2026-12-13

On the dedicated Linux host, native Bazel with TruffleStar JIT was **3.39× faster cold and 2.81× faster warm** than the stock Bazel 9.3.3 daemon. It executed 90% and 92% fewer measured instructions. Sampled peak server RSS rose 6.8% and 4.9%.

These are medians of five rotated cold and warm pairs per configuration at [de6764e](https://github.com/elide-dev/trufflestar/commit/de6764efe8a743178e141f3330a5e3e6705973c6). The [sample](../../../tools/bench_sample.py) builds a C++ library and executable. Cold starts a server with a fresh output base and primed downloads and installation. Warm repeats the command on the same server with no changes and runs no actions. The harness checks the executable output both times and verifies Tier 2 compilation in a separate preflight.

### Linux x86-64 on `linux-amd64-hwbench`

| Daemon | Cold | Warm | Cold instructions | Warm instructions | Cold server RSS | Warm server RSS |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| Stock JVM | 1,794.68 ms | 80.03 ms | 42.140 B | 2,024 M | 337 MiB | 359 MiB |
| Native built-in | 492.75 ms | 30.20 ms | 3.801 B | 155 M | 338 MiB | 352 MiB |
| Native TruffleStar interpreter | 495.09 ms | 28.36 ms | 3.812 B | 155 M | 341 MiB | 355 MiB |
| Native TruffleStar JIT | 529.28 ms | 28.47 ms | 4.233 B | 156 M | 361 MiB | 377 MiB |

The [manual trials](linux-amd64-hwbench.json) ran inside the dedicated six-vCPU guest on an AMD Ryzen Threadripper PRO 9965WX. The file also includes the separate batch controls. The JIT daemon ranged from 526 to 535 ms cold and 27.7 to 35.0 ms warm.

An independent [GitHub Actions build](https://github.com/elide-dev/trufflestar/actions/runs/49173023535) repeated the measurements on the same guest. In these [automated trials](linux-amd64-hwbench-ci.json), stock took 1,807.12 ms cold and 85.32 ms warm. The JIT daemon took 526.61 ms and 31.01 ms, a 3.43× and 2.75× speedup. Both Linux runs used the glibc distribution.

The native daemon already had most of the speedup with the built-in evaluator. Compiling this small BUILD file immediately cost about 34 ms cold compared with interpretation. Warm builds can skip BUILD evaluation entirely. These trials cannot establish a JIT benefit for workloads that repeatedly execute Starlark.

### macOS arm64 on Apple M5 Max

| Daemon | Cold | Warm | Cold instructions | Warm instructions | Cold server RSS | Warm server RSS |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| Stock JVM | 6,149 ms | 69.67 ms | 64.221 B | 2,570 M | 508 MiB | 410 MiB |
| Previous native CE with TruffleStar JIT | 5,820 ms | 153.76 ms | 12.806 B | 2,826 M | 457 MiB | 476 MiB |
| Native built-in | 5,210 ms | 35.41 ms | 6.996 B | 462 M | 378 MiB | 396 MiB |
| Native TruffleStar interpreter | 4,666 ms | 35.96 ms | 6.694 B | 461 M | 381 MiB | 399 MiB |
| Native TruffleStar JIT | 4,939 ms | 38.43 ms | 7.173 B | 460 M | 403 MiB | 421 MiB |

In the [workstation trials](macos-arm64-final.json), the JIT daemon was 1.24× faster cold and 1.81× faster warm than stock. The historical CE binary used the original client. The client experiment below isolates its contribution.

### Build and measurement details

* The optimized builds use Elide GraalVM EE 25.7.0-elide.2, Shenandoah, obfuscation and PGO. Training used the same project structure. The server and Elide Clang ThinLTO client target Haswell on Linux and M1 on macOS. TruffleStar evaluates only the selected `//app` BUILD file. Bazel handles loaded modules, analysis and actions.
* Wall time includes compiler actions. Instructions are the median of the client and server sum for each invocation and exclude subprocesses. Linux measures user instructions from counter attachment, which can miss early startup. macOS uses task counters. Compare counts within each host. RSS is the median server peak sampled every 10 ms. Brief peaks can be missed.
* Each linked JSON file retains all samples and executable hashes. Use the [build and benchmark guide](../README.md#compare-cold-and-warm-builds) to repeat the runs. For separate client and server counters, run the following from the checkout.

```sh
tools/report-bench integration/native/results/linux-amd64-hwbench.json
tools/report-bench integration/native/results/macos-arm64-final.json
```

## Earlier Apple M5 Max client and heap experiments, 2026-12-13

Five rotated pairs per configuration on macOS arm64 with Bazel 9.3.3 and Elide GraalVM 25.7.0-elide.2. Each cold build used a fresh output base with downloads and installation primed. Each warm build reused the daemon and executed no actions. This workstation was shared with other applications. Treat small differences as inconclusive.

| Daemon | Cold | Warm | Cold instructions | Warm instructions | Cold server RSS | Warm server RSS |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| Stock JVM | 5.918 s | 69.9 ms | 64.64 B | 2.45 B | 521 MiB | 416 MiB |
| Previous native CE | 5.528 s | 149.4 ms | 12.80 B | 2.82 B | 457 MiB | 476 MiB |
| Same CE server, optimized client | 4.976 s | 40.2 ms | 10.03 B | 574 M | 457 MiB | 476 MiB |
| EE with PGO | 5.124 s | 37.7 ms | 7.54 B | 468 M | 403 MiB | 421 MiB |
| EE with PGO and heap profile | 4.979 s | 37.8 ms | 7.29 B | 463 M | 391 MiB | 409 MiB |

All native rows above use the TruffleStar JIT for the app package. Times are end-to-end medians. The instruction counts are medians of client and server counts summed per invocation. They exclude compiler subprocesses. RSS is the median sampled server peak for each interval. The [individual trials](macos-arm64.json) also include the built-in evaluator and interpreter controls. Run `tools/report-bench integration/native/results/macos-arm64.json` for separate client and server measurements.

* The optimized client used Elide Clang 23.1.6, Apple M1 code generation, ThinLTO, dead stripping and hidden exports. Warm client instructions dropped from 2.33 billion to 85 million with the same CE server. Sampling the original client caught the macOS loader resolving weak symbols.
* The original CE server used quick-build mode. The EE builds use code PGO, obfuscation, constant blinding and continuation-backed virtual threads. PGO promoted the compiler to level 3. The training project has the same structure as the benchmark. Graal reported 99.20% profile relevance and 16.72% applicability.
* With EE, the extra heap pass grew the extracted image from 216.78 to 229.88 MiB. All 61 profiled chunks changed hashes and stayed compressed. Whole reflection metadata and three resources matched. The observed wall times do not establish a benefit from that extra pass.
* In a separate EE trace, local C++ configuration took 3.05 seconds, including 2.33 seconds in `generate_system_module_map.sh`. A warm trace attributed 14 ms to filesystem change detection. These are observations from one trace outside the timed runs.

To repeat the comparison with the four distributions available, run the following from this checkout.

```sh
tools/bench-build --native dist/bazel-native-heap --daemons --runs 5 --require-metrics \
  --baseline-native dist/bazel-native-ce --baseline-native dist/bazel-native-thinlto \
  --baseline-native dist/bazel-native-opt --json dist/perf.json
tools/report-bench dist/perf.json
```

The [native guide](../README.md) describes the build and measurement options. The first two CE rows use the earlier development build and serve as historical controls.
