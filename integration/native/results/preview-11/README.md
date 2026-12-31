# Banda Preview 11 release measurements

These runs used the [published executables](https://github.com/elide-dev/banda/releases/tag/v9.4.0-trufflestar.11) with their default settings. Their SHA-256 digests match the [signed manifest](https://github.com/elide-dev/banda/blob/v9.4.0-trufflestar.11/releases/v9.4.0-trufflestar.11/SHA256SUMS). Both use compact Shenandoah heuristics and a 512 MiB heap. RSS covers the Bazel server alone.

## Linux x86-64

The [release workflow](https://github.com/elide-dev/trufflestar/actions/runs/52864572522) ran on an AMD Ryzen Threadripper PRO 9965WX. The upstream suite completed all 78 trials, including six targets with Elide workers. With the same compilers, Banda finished first in 89 of 90 paired timings against stock Bazel 9.4.0.

| Configuration | Peak RSS | Post-GC RSS | Cold | Edit | Unchanged |
| --- | ---: | ---: | ---: | ---: | ---: |
| Stock Bazel | 549.7 MiB | 535.5 MiB | 1× | 1× | 1× |
| Banda | 270.3 MiB | 182.9 MiB | 1.30× | 1.23× | 3.70× |

Each of ten targets contributes the median of three rounds. RSS uses the median across targets. Speedups use the geometric mean of the target medians of paired time ratios. Post-GC readings follow a confirmed collection and 12 seconds idle.

[Upstream report](linux/upstream/summary.md) · [Trials](linux/upstream/results.json) · [C++ fixture](linux/build.md) · [Build data](linux/build.json)

## Apple silicon

On an Apple M5 Max, we compared the final binaries against Preview 10 and stock Bazel. Each fixture started after at least 90% CPU idle over 30 seconds. The eight-trial C++ fixture tested each configuration eight times. The TruffleCEL fixture used 30 edit cycles on one server per configuration. In the raw reports, Baseline 1 and baseline refer to Preview 10. Banda and default refer to Preview 11.

| Measurement | Preview 10 | Preview 11 |
| --- | ---: | ---: |
| Median cold build | 4.55 s | 4.57 s |
| Median unchanged build | 19.97 ms | 20.06 ms |
| Median peak server RSS | 293.55 MiB | 201.91 MiB |
| Median post-GC server RSS | 147.10 MiB | 144.39 MiB |
| TruffleCEL loop peak RSS | 326.91 MiB | 168.58 MiB |
| Median BUILD edit | 19.74 ms | 18.37 ms |
| Median module edit | 19.66 ms | 17.95 ms |

[C++ fixture](mac/build.md) · [Build data](mac/build.json) · [Edit retention](mac/edits.md) · [Edit data](mac/edits.json)

## Reading the tuning charts

The [cross-platform charts](https://github.com/elide-dev/banda/tree/v9.4.0-trufflestar.11/benchmarks/preview-11) used Preview 10 with explicit flags to isolate the effect of the new defaults. They preceded the final optimized build. The Linux stock baseline varied substantially between runs, and the small Mac edit-time difference changed direction. Compare within each run. Peak RSS savings were consistent.

To repeat the fixtures, use the [release benchmark workflow](../../../../.github/workflows/release-benchmarks.yml) with Preview 11 and Preview 10. The [upstream guide](../../../../tools/upstream) describes the project builds and profiling protocol.
