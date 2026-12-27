# Server memory on Apple silicon

**Development build.** This is a second, independent run of the [M5 Max source candidate](candidate-m5.md). It uses the same executable with the later compilation threshold and conditional fix. The public Preview 7 download shares the version label but has a different digest. The machine was also used for development and release work.

[Raw samples](post-gc-m5.json) · [Memory protocol](../../../../tools/upstream#post-gc-rss-and-peak-rss) · [Published release measurements](https://github.com/elide-dev/banda/tree/main/benchmarks/preview-7/ci)

## Upstream builds on darwin-arm64 · Apple M5 Max

2026-12-27 UTC · `da1dbec9a2f1` · 3 paired rounds · 4 jobs · CodSpeed 5.8.3 with profiling

bazel 9.4.0 vs bazel 9.4.0-trufflestar.7 · JDK 25.0.2+10-69

Cold starts a new server after fetching dependencies. Warm edits one source and recompiles it. Hot rebuilds unchanged on the same server.

Each pair shows stock → candidate medians. Speedup is the median of baseline time divided by candidate time. Above 1× favors the candidate. RSS measures the Bazel server alone, in MiB. Δ RSS is the median paired difference in sampled peaks.

Banda uses the stock compiler.

Brackets give the lowest and highest paired speedups. A range spanning 1× means the advantage was inconsistent.

### Post-GC RSS

**Banda · 183.9 MiB** vs 472.7 MiB for stock across target medians. Banda had lower post-GC RSS on 10/10 targets.

Post-GC RSS measures the Bazel server alone after a confirmed GC request and 12 seconds idle. Peak RSS is the highest reading across the three timed builds in each trial. Arrows show stock → candidate medians in MiB. Δ vs control is the median paired post-GC difference.

| Project | Candidate | Post-GC RSS | Δ vs control | Peak RSS | Before GC | At return | RSS change after GC |
|---|---|---:|---:|---:|---:|---:|---:|
| guice | Banda | 464.4 → 183.2 | -268.8 | 753.5 → 499.5 | 763.2 → 474.8 | 770.5 → 185.4 | -246.6 → -292.5 |
| flogger | Banda | 531.5 → 188.9 | -342.6 | 778.0 → 636.8 | 763.3 → 551.3 | 770.3 → 190.9 | -231.8 → -362.4 |
| trufflecel | Banda | 568.3 → 213.8 | -354.5 | 764.0 → 630.8 | 755.4 → 630.6 | 762.9 → 215.8 | -186.2 → -417.4 |
| closure-compiler | Banda | 535.8 → 197.8 | -320.3 | 753.0 → 564.2 | 739.7 → 563.7 | 752.1 → 214.2 | -173.7 → -348.2 |
| dagger | Banda | 519.9 → 184.7 | -335.3 | 759.9 → 511.4 | 743.5 → 489.1 | 752.8 → 199.9 | -223.6 → -310.5 |
| flogger-checks | Banda | 481.0 → 196.6 | -283.5 | 745.6 → 505.8 | 726.8 → 505.4 | 733.7 → 199.8 | -245.8 → -307.9 |
| brotli | Banda | 381.5 → 157.9 | -225.7 | 411.5 → 319.5 | 415.0 → 316.4 | 428.0 → 167.0 | -41.5 → -152.6 |
| snappy | Banda | 387.9 → 154.8 | -221.1 | 437.4 → 319.4 | 450.9 → 306.7 | 464.0 → 156.2 | -63.0 → -151.8 |
| re2 | Banda | 409.3 → 159.3 | -254.1 | 646.1 → 393.4 | 565.3 → 331.3 | 594.9 → 160.3 | -170.1 → -171.4 |
| abseil-cpp | Banda | 429.3 → 176.8 | -253.0 | 647.5 → 412.8 | 637.2 → 402.4 | 644.8 → 178.8 | -207.9 → -223.7 |

Before GC and At return bracket the untimed `bazel info` request. RSS change after GC is the median of settled minus pre-request RSS for each server. Negative values mean less resident memory. This includes idle work and page release and does not measure the size of discarded objects.

### Targets ahead of the control

Each count uses the paired median for one target and phase. Ties do not count. Check the ranges below for variation between rounds.

| Candidate | Phase | Faster | Lower peak RSS | Both |
|---|---|---:|---:|---:|
| Banda | cold | 10/10 | 10/10 | 10/10 |
| Banda | warm | 9/10 | 10/10 | 9/10 |
| Banda | hot | 10/10 | 10/10 | 10/10 |

### guice · `//core/src/com/google/inject:inject`

[google/guice @ c818bde03b](https://github.com/google/guice/tree/c818bde03b14b803871777a3b176db3ac2c6184e) · edit `Guice.java`

Banda · 473 classes · matching class bytes

| Candidate | Phase | Time (ms) | Speedup | Peak RSS | Δ RSS |
|---|---|---:|---:|---:|---:|
| Banda | cold | 8939.8 → 7058.9 | 1.23× [1.05–1.30] | 749 → 499 | -252 |
| Banda | warm | 1117.1 → 1046.7 | 1.10× [0.92–1.17] | 748 → 475 | -275 |
| Banda | hot | 100.3 → 42.3 | 2.37× [2.23–3.34] | 753 → 475 | -262 |

### flogger · `//google:flogger`

[google/flogger @ 1861ca553a](https://github.com/google/flogger/tree/1861ca553a7e4a595143f6daf93eb906771ad20c) · edit `GoogleLogger.java`

Banda · 8 classes · matching class bytes

| Candidate | Phase | Time (ms) | Speedup | Peak RSS | Δ RSS |
|---|---|---:|---:|---:|---:|
| Banda | cold | 8069.6 → 6591.1 | 1.22× [1.18–1.30] | 748 → 636 | -115 |
| Banda | warm | 229.5 → 151.1 | 1.52× [1.42–1.60] | 777 → 551 | -226 |
| Banda | hot | 100.6 → 50.3 | 2.10× [1.80–2.44] | 778 → 551 | -227 |

### trufflecel · `//:trufflecel`

[elide-dev/trufflecel @ a40ead8204](https://github.com/elide-dev/trufflecel/tree/a40ead8204c7b8643097d007c91174b165dbb1c5) · edit `Parser.java`

Banda · 193 classes · matching class bytes

| Candidate | Phase | Time (ms) | Speedup | Peak RSS | Δ RSS |
|---|---|---:|---:|---:|---:|
| Banda | cold | 10843.0 → 9036.0 | 1.20× [1.16–1.21] | 758 → 630 | -127 |
| Banda | warm | 939.2 → 894.7 | 1.06× [1.05–1.10] | 764 → 631 | -133 |
| Banda | hot | 111.5 → 43.1 | 2.58× [2.41–2.94] | 758 → 631 | -127 |

### closure-compiler · `//:compiler_lib_no_runtime_libs`

[google/closure-compiler @ 0c5173d5f3](https://github.com/google/closure-compiler/tree/0c5173d5f3b7bbdb2213e8fb0cbd7fa19a43ed11) · edit `Compiler.java`

Banda · 2,172 classes · matching class bytes

| Candidate | Phase | Time (ms) | Speedup | Peak RSS | Δ RSS |
|---|---|---:|---:|---:|---:|
| Banda | cold | 15484.0 → 13613.5 | 1.12× [1.11–1.21] | 734 → 562 | -178 |
| Banda | warm | 4509.7 → 4715.6 | 0.99× [0.95–1.00] | 748 → 564 | -192 |
| Banda | hot | 101.9 → 48.8 | 2.09× [1.93–2.76] | 753 → 564 | -198 |

### dagger · `//hilt-compiler/main/java/dagger/hilt/processor/internal/root/ir:ir`

[google/dagger @ 6d328d76a9](https://github.com/google/dagger/tree/6d328d76a9a01a08dd4b95ec75871b0f54a0596e) · edit `AggregatedRootIrValidator.kt`

Banda · 26 classes · matching class bytes

| Candidate | Phase | Time (ms) | Speedup | Peak RSS | Δ RSS |
|---|---|---:|---:|---:|---:|
| Banda | cold | 8961.8 → 7317.9 | 1.25× [1.22–1.29] | 751 → 510 | -245 |
| Banda | warm | 669.9 → 619.4 | 1.16× [1.08–1.27] | 743 → 489 | -253 |
| Banda | hot | 92.8 → 47.0 | 2.37× [1.92–10.17] | 760 → 489 | -264 |

### flogger-checks · `//api:checks`

[google/flogger @ 1861ca553a](https://github.com/google/flogger/tree/1861ca553a7e4a595143f6daf93eb906771ad20c) · edit `Checks.java`

Banda · 1 class · matching class bytes

| Candidate | Phase | Time (ms) | Speedup | Peak RSS | Δ RSS |
|---|---|---:|---:|---:|---:|
| Banda | cold | 6504.7 → 4833.4 | 1.35× [1.34–1.35] | 738 → 504 | -226 |
| Banda | warm | 157.7 → 85.9 | 1.80× [1.69–1.85] | 722 → 506 | -216 |
| Banda | hot | 88.7 → 40.5 | 2.15× [2.13–2.19] | 726 → 506 | -220 |

### brotli · `//:brotlienc`

[google/brotli @ eb91887887](https://github.com/google/brotli/tree/eb91887887564007363be8e098a1809bae3967b0) · edit `encode.c`

Banda · 23 objects · matching object bytes

| Candidate | Phase | Time (ms) | Speedup | Peak RSS | Δ RSS |
|---|---|---:|---:|---:|---:|
| Banda | cold | 10390.3 → 8266.0 | 1.26× [1.03–1.48] | 393 → 318 | -68 |
| Banda | warm | 207.0 → 162.2 | 1.39× [1.13–1.54] | 398 → 317 | -124 |
| Banda | hot | 82.2 → 37.0 | 2.25× [2.11–2.42] | 412 → 316 | -146 |

### snappy · `//:snappy`

[google/snappy @ 9466064593](https://github.com/google/snappy/tree/946606459314e55d029c85f9a8c46f8809467f0f) · edit `snappy.cc`

Banda · 2 objects · matching object bytes

| Candidate | Phase | Time (ms) | Speedup | Peak RSS | Δ RSS |
|---|---|---:|---:|---:|---:|
| Banda | cold | 9947.3 → 8144.7 | 1.21× [1.16–1.24] | 407 → 318 | -88 |
| Banda | warm | 395.3 → 328.1 | 1.26× [1.16–1.32] | 419 → 319 | -99 |
| Banda | hot | 75.3 → 33.8 | 2.28× [2.23–2.38] | 437 → 319 | -117 |

### re2 · `//:re2`

[google/re2 @ f8d59480c6](https://github.com/google/re2/tree/f8d59480c652c6ced3de7de5a54f43769c6feb1a) · edit `re2.cc`

Banda · 22 objects · matching object bytes

| Candidate | Phase | Time (ms) | Speedup | Peak RSS | Δ RSS |
|---|---|---:|---:|---:|---:|
| Banda | cold | 28691.2 → 26643.0 | 1.05× [1.03–1.09] | 646 → 393 | -251 |
| Banda | warm | 560.6 → 516.9 | 1.08× [0.99–1.14] | 567 → 331 | -245 |
| Banda | hot | 82.1 → 34.8 | 2.37× [2.10–2.47] | 568 → 331 | -250 |

### abseil-cpp · `//absl/strings:strings`

[abseil/abseil-cpp @ c8713eceb8](https://github.com/abseil/abseil-cpp/tree/c8713eceb8a95713b52c067c735ef4dd8cdba460) · edit `str_cat.cc`

Banda · 14 objects · matching object bytes

| Candidate | Phase | Time (ms) | Speedup | Peak RSS | Δ RSS |
|---|---|---:|---:|---:|---:|
| Banda | cold | 14345.1 → 13154.5 | 1.09× [1.07–1.22] | 590 → 413 | -182 |
| Banda | warm | 668.6 → 594.6 | 1.14× [1.10–1.15] | 637 → 403 | -238 |
| Banda | hot | 73.5 → 34.8 | 2.25× [2.01–2.41] | 648 → 402 | -252 |
