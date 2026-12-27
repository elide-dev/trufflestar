# Banda source build on an Apple M5 Max

**Unpublished candidate.** The version label matches Preview 7. The executable differs. It was built from [TruffleStar `0320441`](https://github.com/elide-dev/trufflestar/tree/03204415f244df15fc57382671ae7f9e262d381b) with fresh profile-guided optimization, ThinLTO, Shenandoah and the [conditional compilation fix and later first tier](https://github.com/elide-dev/trufflestar/commit/288e4923833ed4f6aea000202f6609484aa6df5c). Its SHA-256 is `e2543b2a4a78b3fc8d1bd996bc898f3a6cea924bea5d924b94d449760e3e3788`.

[Raw samples](candidate-m5.json) · [Published Preview 7 results](https://github.com/elide-dev/banda/tree/main/benchmarks/preview-7/ci) · [Harness and tool versions](../../../../tools/upstream)

Each row compares the same target with the same compilers on one development machine. Three pairs per target rotate the order. CodSpeed profiles the command from launch to exit. Each percentage is the median of the paired changes in peak server RSS, excluding compiler workers, client and actions. The detailed tables below use MiB. All class and object comparisons passed.

| Target | First build | Source edit | Unchanged | First RSS | Edit RSS | Unchanged RSS |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| Guice | 1.29× | 1.08× | 2.11× | −32.7% | −32.9% | −32.9% |
| Flogger | 1.28× | 1.53× | 2.30× | −11.9% | −15.9% | −16.0% |
| Flogger checks | 1.42× | 1.68× | 2.33× | −33.0% | −33.5% | −33.5% |
| TruffleCEL | 1.15× | 1.01× | 2.35× | −17.2% | −18.8% | −18.3% |
| Closure Compiler | 1.19× | 1.03× | 1.70× | −24.6% | −19.9% | −21.7% |
| Dagger · Hilt | 1.27× | 1.03× | 2.03× | −32.8% | −30.9% | −31.2% |
| Brotli | 1.29× | 1.30× | 2.07× | −25.4% | −30.2% | −33.2% |
| Snappy | 1.13× | 1.26× | 2.33× | −20.5% | −26.3% | −28.6% |
| RE2 | 1.05× | 1.12× | 2.10× | −40.3% | −41.8% | −41.8% |
| Abseil Strings | 1.10× | 1.12× | 2.24× | −26.8% | −32.5% | −33.3% |

Banda finished faster in 86 of 90 pairs, used less server memory in 89 and did both in 85. All 30 paired medians favored Banda on both measures. Some leads were small. The TruffleCEL edit ranged from 0.95× to 1.07× across the three pairs. Treat it as a close result. This host was also used for development and release work.

To repeat the experiment, [build a profiled native server](../../README.md#optimized-build), use OpenJDK 25.0.2+10 and CodSpeed 5.8.3, and run from the TruffleStar root with the stock executable at `dist/bazel`.

```sh
tools/upstream/bench --candidate banda --stock dist/bazel --banda dist/bazel-native \
  --jdk "$JAVA_HOME" --jobs 4 --rounds 3 --output dist/candidate-comparison
```

## Upstream builds on darwin-arm64 · Apple M5 Max

2026-12-27 UTC · `03204415f244` · 3 paired rounds · 4 jobs · CodSpeed 5.8.3 with profiling

bazel 9.4.0 vs bazel 9.4.0-trufflestar.7 · JDK 25.0.2+10-69

Cold starts a new server after fetching dependencies. Warm edits one source and recompiles it. Hot rebuilds unchanged on the same server.

Each pair shows stock → candidate medians. Speedup is the median of baseline time divided by candidate time. Above 1× favors the candidate. RSS measures the Bazel server alone, in MiB. Δ RSS is the median paired difference in sampled peaks.

Banda uses the stock compiler.

Brackets give the lowest and highest paired speedups. A range spanning 1× means the advantage was inconsistent.

### Targets ahead of the control

Each count uses the paired median for one target and phase. Ties do not count. Check the ranges below for variation between rounds.

| Candidate | Phase | Faster | Lower server RSS | Both |
|---|---|---:|---:|---:|
| Banda | cold | 10/10 | 10/10 | 10/10 |
| Banda | warm | 10/10 | 10/10 | 10/10 |
| Banda | hot | 10/10 | 10/10 | 10/10 |

### guice · `//core/src/com/google/inject:inject`

[google/guice @ c818bde03b](https://github.com/google/guice/tree/c818bde03b14b803871777a3b176db3ac2c6184e) · edit `Guice.java`

Banda · 473 classes · matching class bytes

| Candidate | Phase | Time (ms) | Speedup | Server RSS | Δ RSS |
|---|---|---:|---:|---:|---:|
| Banda | cold | 8948.0 → 7036.3 | 1.29× [1.21–1.31] | 733 → 524 | -254 |
| Banda | warm | 1049.4 → 932.1 | 1.08× [0.94–1.13] | 756 → 525 | -258 |
| Banda | hot | 88.9 → 42.1 | 2.11× [1.30–2.24] | 754 → 525 | -258 |

### flogger · `//google:flogger`

[google/flogger @ 1861ca553a](https://github.com/google/flogger/tree/1861ca553a7e4a595143f6daf93eb906771ad20c) · edit `GoogleLogger.java`

Banda · 8 classes · matching class bytes

| Candidate | Phase | Time (ms) | Speedup | Server RSS | Δ RSS |
|---|---|---:|---:|---:|---:|
| Banda | cold | 8122.2 → 6367.2 | 1.28× [1.26–1.29] | 727 → 639 | -86 |
| Banda | warm | 234.4 → 155.0 | 1.53× [1.43–1.60] | 764 → 641 | -121 |
| Banda | hot | 120.5 → 53.8 | 2.30× [1.61–2.37] | 766 → 642 | -122 |

### trufflecel · `//:trufflecel`

[elide-dev/trufflecel @ a40ead8204](https://github.com/elide-dev/trufflecel/tree/a40ead8204c7b8643097d007c91174b165dbb1c5) · edit `Parser.java`

Banda · 193 classes · matching class bytes

| Candidate | Phase | Time (ms) | Speedup | Server RSS | Δ RSS |
|---|---|---:|---:|---:|---:|
| Banda | cold | 10705.2 → 9329.5 | 1.15× [1.07–1.19] | 760 → 631 | -132 |
| Banda | warm | 914.4 → 866.7 | 1.01× [0.95–1.07] | 766 → 632 | -144 |
| Banda | hot | 92.4 → 39.4 | 2.35× [2.27–2.36] | 762 → 631 | -140 |

### closure-compiler · `//:compiler_lib_no_runtime_libs`

[google/closure-compiler @ 0c5173d5f3](https://github.com/google/closure-compiler/tree/0c5173d5f3b7bbdb2213e8fb0cbd7fa19a43ed11) · edit `Compiler.java`

Banda · 2,172 classes · matching class bytes

| Candidate | Phase | Time (ms) | Speedup | Server RSS | Δ RSS |
|---|---|---:|---:|---:|---:|
| Banda | cold | 15196.8 → 13288.7 | 1.19× [1.10–1.22] | 725 → 547 | -179 |
| Banda | warm | 4554.0 → 4415.9 | 1.03× [1.01–1.04] | 681 → 550 | -136 |
| Banda | hot | 96.8 → 64.9 | 1.70× [1.49–1.94] | 695 → 550 | -151 |

### dagger · `//hilt-compiler/main/java/dagger/hilt/processor/internal/root/ir:ir`

[google/dagger @ 6d328d76a9](https://github.com/google/dagger/tree/6d328d76a9a01a08dd4b95ec75871b0f54a0596e) · edit `AggregatedRootIrValidator.kt`

Banda · 26 classes · matching class bytes

| Candidate | Phase | Time (ms) | Speedup | Server RSS | Δ RSS |
|---|---|---:|---:|---:|---:|
| Banda | cold | 9735.7 → 7661.1 | 1.27× [1.22–1.33] | 750 → 493 | -241 |
| Banda | warm | 676.8 → 656.1 | 1.03× [0.94–1.21] | 745 → 494 | -235 |
| Banda | hot | 99.9 → 46.6 | 2.03× [1.97–2.96] | 750 → 494 | -238 |

### flogger-checks · `//api:checks`

[google/flogger @ 1861ca553a](https://github.com/google/flogger/tree/1861ca553a7e4a595143f6daf93eb906771ad20c) · edit `Checks.java`

Banda · 1 class · matching class bytes

| Candidate | Phase | Time (ms) | Speedup | Server RSS | Δ RSS |
|---|---|---:|---:|---:|---:|
| Banda | cold | 7042.4 → 5111.8 | 1.42× [1.38–1.44] | 742 → 494 | -243 |
| Banda | warm | 162.2 → 97.3 | 1.68× [1.55–1.69] | 747 → 497 | -250 |
| Banda | hot | 93.0 → 42.5 | 2.33× [2.19–3.18] | 747 → 496 | -251 |

### brotli · `//:brotlienc`

[google/brotli @ eb91887887](https://github.com/google/brotli/tree/eb91887887564007363be8e098a1809bae3967b0) · edit `encode.c`

Banda · 23 objects · matching object bytes

| Candidate | Phase | Time (ms) | Speedup | Server RSS | Δ RSS |
|---|---|---:|---:|---:|---:|
| Banda | cold | 10685.0 → 8708.8 | 1.29× [1.02–1.37] | 432 → 319 | -110 |
| Banda | warm | 210.8 → 162.3 | 1.30× [1.01–1.50] | 460 → 320 | -140 |
| Banda | hot | 75.6 → 36.0 | 2.07× [1.16–2.41] | 483 → 320 | -161 |

### snappy · `//:snappy`

[google/snappy @ 9466064593](https://github.com/google/snappy/tree/946606459314e55d029c85f9a8c46f8809467f0f) · edit `snappy.cc`

Banda · 2 objects · matching object bytes

| Candidate | Phase | Time (ms) | Speedup | Server RSS | Δ RSS |
|---|---|---:|---:|---:|---:|
| Banda | cold | 9403.7 → 8031.3 | 1.13× [1.10–1.23] | 402 → 318 | -82 |
| Banda | warm | 389.1 → 329.2 | 1.26× [1.17–1.42] | 440 → 320 | -116 |
| Banda | hot | 77.4 → 33.3 | 2.33× [2.19–2.34] | 455 → 320 | -130 |

### re2 · `//:re2`

[google/re2 @ f8d59480c6](https://github.com/google/re2/tree/f8d59480c652c6ced3de7de5a54f43769c6feb1a) · edit `re2.cc`

Banda · 22 objects · matching object bytes

| Candidate | Phase | Time (ms) | Speedup | Server RSS | Δ RSS |
|---|---|---:|---:|---:|---:|
| Banda | cold | 28096.6 → 26723.7 | 1.05× [1.03–1.16] | 657 → 394 | -265 |
| Banda | warm | 554.4 → 468.2 | 1.12× [0.75–1.23] | 681 → 394 | -287 |
| Banda | hot | 77.3 → 38.4 | 2.10× [1.61–2.38] | 677 → 393 | -283 |

### abseil-cpp · `//absl/strings:strings`

[abseil/abseil-cpp @ c8713eceb8](https://github.com/abseil/abseil-cpp/tree/c8713eceb8a95713b52c067c735ef4dd8cdba460) · edit `str_cat.cc`

Banda · 14 objects · matching object bytes

| Candidate | Phase | Time (ms) | Speedup | Server RSS | Δ RSS |
|---|---|---:|---:|---:|---:|
| Banda | cold | 13380.0 → 11977.9 | 1.10× [1.08–1.17] | 584 → 439 | -160 |
| Banda | warm | 628.2 → 553.0 | 1.12× [1.07–1.14] | 621 → 440 | -211 |
| Banda | hot | 72.4 → 32.3 | 2.24× [2.22–2.25] | 639 → 439 | -220 |
