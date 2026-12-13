# Native Bazel build measurements

## Apple M5 Max, 2026-12-13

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
