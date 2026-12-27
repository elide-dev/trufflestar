## Upstream builds on darwin-arm64 · Apple M4 Max

2026-12-27 UTC · `17838da1f3c8` · 3 paired rounds · 4 jobs · CodSpeed 5.8.3 with profiling

bazel 9.4.0-trufflestar.7 · JDK 25.0.2+10-69

Cold starts a new server after fetching dependencies. Warm edits one source and recompiles it. Hot rebuilds unchanged on the same server.

Each pair shows native Banda → candidate medians. Speedup is the median of baseline time divided by candidate time. Above 1× favors the candidate. RSS measures the Bazel server alone, in MiB. Δ RSS is the median paired difference in sampled peaks.

The Cosmo bundle runs via `/bin/sh` on each command, including verification and extraction. The control executes its byte-identical native payload directly. Both use the same stock compilers.

Brackets give the lowest and highest paired speedups. A range spanning 1× means the advantage was inconsistent.

### Targets ahead of the control

Each count uses the paired median for one target and phase. Ties do not count. Check the ranges below for variation between rounds.

| Candidate | Phase | Faster | Lower server RSS | Both |
|---|---|---:|---:|---:|
| Cosmo | cold | 0/10 | 7/10 | 0/10 |
| Cosmo | warm | 0/10 | 7/10 | 0/10 |
| Cosmo | hot | 0/10 | 7/10 | 0/10 |

### guice · `//core/src/com/google/inject:inject`

[google/guice @ c818bde03b](https://github.com/google/guice/tree/c818bde03b14b803871777a3b176db3ac2c6184e) · edit `Guice.java`

Cosmo · 473 classes · matching class bytes

| Candidate | Phase | Time (ms) | Speedup | Server RSS | Δ RSS |
|---|---|---:|---:|---:|---:|
| Cosmo | cold | 7602.4 → 7893.3 | 0.97× [0.96–0.97] | 1026 → 1014 | -4 |
| Cosmo | warm | 1115.3 → 1366.2 | 0.81× [0.81–0.82] | 1027 → 1014 | -4 |
| Cosmo | hot | 44.9 → 325.9 | 0.14× [0.13–0.15] | 1027 → 1014 | -5 |

### flogger · `//google:flogger`

[google/flogger @ 1861ca553a](https://github.com/google/flogger/tree/1861ca553a7e4a595143f6daf93eb906771ad20c) · edit `GoogleLogger.java`

Cosmo · 8 classes · matching class bytes

| Candidate | Phase | Time (ms) | Speedup | Server RSS | Δ RSS |
|---|---|---:|---:|---:|---:|
| Cosmo | cold | 6748.8 → 6929.9 | 0.96× [0.96–0.98] | 1053 → 1124 | +71 |
| Cosmo | warm | 211.0 → 475.1 | 0.45× [0.44–0.46] | 1055 → 1125 | +70 |
| Cosmo | hot | 50.9 → 311.3 | 0.17× [0.16–0.17] | 1054 → 1125 | +71 |

### trufflecel · `//:trufflecel`

[elide-dev/trufflecel @ a40ead8204](https://github.com/elide-dev/trufflecel/tree/a40ead8204c7b8643097d007c91174b165dbb1c5) · edit `Parser.java`

Cosmo · 193 classes · matching class bytes

| Candidate | Phase | Time (ms) | Speedup | Server RSS | Δ RSS |
|---|---|---:|---:|---:|---:|
| Cosmo | cold | 10651.4 → 10870.8 | 0.98× [0.92–1.01] | 1319 → 1390 | +68 |
| Cosmo | warm | 1023.6 → 1271.0 | 0.80× [0.80–0.81] | 1320 → 1390 | +67 |
| Cosmo | hot | 45.1 → 304.5 | 0.15× [0.13–0.15] | 1320 → 1390 | +67 |

### closure-compiler · `//:compiler_lib_no_runtime_libs`

[google/closure-compiler @ 0c5173d5f3](https://github.com/google/closure-compiler/tree/0c5173d5f3b7bbdb2213e8fb0cbd7fa19a43ed11) · edit `Compiler.java`

Cosmo · 2,172 classes · matching class bytes

| Candidate | Phase | Time (ms) | Speedup | Server RSS | Δ RSS |
|---|---|---:|---:|---:|---:|
| Cosmo | cold | 14764.1 → 15136.5 | 0.97× [0.96–0.98] | 1138 → 1119 | -157 |
| Cosmo | warm | 5691.2 → 5946.5 | 0.96× [0.94–1.05] | 1138 → 1120 | -158 |
| Cosmo | hot | 63.3 → 333.5 | 0.19× [0.16–0.20] | 1139 → 1120 | -158 |

### dagger · `//hilt-compiler/main/java/dagger/hilt/processor/internal/root/ir:ir`

[google/dagger @ 6d328d76a9](https://github.com/google/dagger/tree/6d328d76a9a01a08dd4b95ec75871b0f54a0596e) · edit `AggregatedRootIrValidator.kt`

Cosmo · 26 classes · matching class bytes

| Candidate | Phase | Time (ms) | Speedup | Server RSS | Δ RSS |
|---|---|---:|---:|---:|---:|
| Cosmo | cold | 8165.7 → 8386.8 | 0.98× [0.95–0.98] | 1016 → 986 | -60 |
| Cosmo | warm | 751.8 → 1003.4 | 0.75× [0.74–0.75] | 1017 → 986 | -60 |
| Cosmo | hot | 44.7 → 322.1 | 0.14× [0.14–0.14] | 1017 → 986 | -61 |

### flogger-checks · `//api:checks`

[google/flogger @ 1861ca553a](https://github.com/google/flogger/tree/1861ca553a7e4a595143f6daf93eb906771ad20c) · edit `Checks.java`

Cosmo · 1 class · matching class bytes

| Candidate | Phase | Time (ms) | Speedup | Server RSS | Δ RSS |
|---|---|---:|---:|---:|---:|
| Cosmo | cold | 5295.5 → 5615.7 | 0.93× [0.92–0.97] | 965 → 1004 | -21 |
| Cosmo | warm | 100.6 → 377.8 | 0.27× [0.25–0.27] | 966 → 1005 | -20 |
| Cosmo | hot | 45.3 → 302.3 | 0.15× [0.14–0.15] | 966 → 1012 | -21 |

### brotli · `//:brotlienc`

[google/brotli @ eb91887887](https://github.com/google/brotli/tree/eb91887887564007363be8e098a1809bae3967b0) · edit `encode.c`

Cosmo · 23 objects · matching object bytes

| Candidate | Phase | Time (ms) | Speedup | Server RSS | Δ RSS |
|---|---|---:|---:|---:|---:|
| Cosmo | cold | 8462.2 → 8631.1 | 0.99× [0.98–0.99] | 581 → 580 | -3 |
| Cosmo | warm | 186.1 → 441.5 | 0.42× [0.42–0.43] | 582 → 581 | -4 |
| Cosmo | hot | 38.7 → 299.1 | 0.13× [0.13–0.14] | 582 → 581 | -4 |

### snappy · `//:snappy`

[google/snappy @ 9466064593](https://github.com/google/snappy/tree/946606459314e55d029c85f9a8c46f8809467f0f) · edit `snappy.cc`

Cosmo · 2 objects · matching object bytes

| Candidate | Phase | Time (ms) | Speedup | Server RSS | Δ RSS |
|---|---|---:|---:|---:|---:|
| Cosmo | cold | 8274.9 → 8400.9 | 0.97× [0.96–0.99] | 561 → 570 | +13 |
| Cosmo | warm | 391.1 → 648.3 | 0.60× [0.59–0.62] | 563 → 571 | +12 |
| Cosmo | hot | 39.1 → 295.2 | 0.13× [0.13–0.13] | 563 → 571 | +12 |

### re2 · `//:re2`

[google/re2 @ f8d59480c6](https://github.com/google/re2/tree/f8d59480c652c6ced3de7de5a54f43769c6feb1a) · edit `re2.cc`

Cosmo · 22 objects · matching object bytes

| Candidate | Phase | Time (ms) | Speedup | Server RSS | Δ RSS |
|---|---|---:|---:|---:|---:|
| Cosmo | cold | 32413.4 → 32864.7 | 0.99× [0.98–1.01] | 926 → 929 | -33 |
| Cosmo | warm | 587.6 → 843.4 | 0.69× [0.69–0.71] | 926 → 930 | -34 |
| Cosmo | hot | 41.9 → 300.8 | 0.14× [0.13–0.14] | 926 → 931 | -33 |

### abseil-cpp · `//absl/strings:strings`

[abseil/abseil-cpp @ c8713eceb8](https://github.com/abseil/abseil-cpp/tree/c8713eceb8a95713b52c067c735ef4dd8cdba460) · edit `str_cat.cc`

Cosmo · 14 objects · matching object bytes

| Candidate | Phase | Time (ms) | Speedup | Server RSS | Δ RSS |
|---|---|---:|---:|---:|---:|
| Cosmo | cold | 14510.3 → 15029.6 | 0.97× [0.95–0.97] | 761 → 764 | -9 |
| Cosmo | warm | 820.8 → 1071.0 | 0.76× [0.75–0.77] | 762 → 765 | -9 |
| Cosmo | hot | 40.3 → 297.8 | 0.14× [0.13–0.14] | 762 → 765 | -9 |
