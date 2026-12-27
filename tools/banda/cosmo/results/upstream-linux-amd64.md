## Upstream builds on linux-x86_64 · AMD Ryzen Threadripper PRO 9965WX 24-Cores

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
| Cosmo | cold | 1/10 | 6/10 | 0/10 |
| Cosmo | warm | 0/10 | 6/10 | 0/10 |
| Cosmo | hot | 0/10 | 6/10 | 0/10 |

### guice · `//core/src/com/google/inject:inject`

[google/guice @ c818bde03b](https://github.com/google/guice/tree/c818bde03b14b803871777a3b176db3ac2c6184e) · edit `Guice.java`

Cosmo · 473 classes · matching class bytes

| Candidate | Phase | Time (ms) | Speedup | Server RSS | Δ RSS |
|---|---|---:|---:|---:|---:|
| Cosmo | cold | 8344.6 → 8695.7 | 0.96× [0.94–0.97] | 1124 → 1119 | -27 |
| Cosmo | warm | 1296.9 → 1462.4 | 0.89× [0.85–0.91] | 1125 → 1120 | -28 |
| Cosmo | hot | 25.9 → 209.5 | 0.12× [0.10–0.14] | 1125 → 1120 | -28 |

### flogger · `//google:flogger`

[google/flogger @ 1861ca553a](https://github.com/google/flogger/tree/1861ca553a7e4a595143f6daf93eb906771ad20c) · edit `GoogleLogger.java`

Cosmo · 8 classes · matching class bytes

| Candidate | Phase | Time (ms) | Speedup | Server RSS | Δ RSS |
|---|---|---:|---:|---:|---:|
| Cosmo | cold | 7492.4 → 7804.3 | 0.97× [0.96–0.98] | 1270 → 1294 | +12 |
| Cosmo | warm | 168.7 → 335.2 | 0.50× [0.47–0.56] | 1270 → 1294 | +11 |
| Cosmo | hot | 34.2 → 233.9 | 0.14× [0.11–0.17] | 1270 → 1295 | +11 |

### trufflecel · `//:trufflecel`

[elide-dev/trufflecel @ a40ead8204](https://github.com/elide-dev/trufflecel/tree/a40ead8204c7b8643097d007c91174b165dbb1c5) · edit `Parser.java`

Cosmo · 193 classes · matching class bytes

| Candidate | Phase | Time (ms) | Speedup | Server RSS | Δ RSS |
|---|---|---:|---:|---:|---:|
| Cosmo | cold | 10575.7 → 10698.5 | 1.01× [0.97–1.17] | 1252 → 1280 | +17 |
| Cosmo | warm | 1110.5 → 1322.3 | 0.85× [0.83–0.88] | 1253 → 1280 | +16 |
| Cosmo | hot | 58.7 → 209.7 | 0.28× [0.13–0.35] | 1254 → 1280 | +14 |

### closure-compiler · `//:compiler_lib_no_runtime_libs`

[google/closure-compiler @ 0c5173d5f3](https://github.com/google/closure-compiler/tree/0c5173d5f3b7bbdb2213e8fb0cbd7fa19a43ed11) · edit `Compiler.java`

Cosmo · 2,172 classes · matching class bytes

| Candidate | Phase | Time (ms) | Speedup | Server RSS | Δ RSS |
|---|---|---:|---:|---:|---:|
| Cosmo | cold | 16108.1 → 16953.7 | 0.95× [0.94–0.95] | 1229 → 1226 | +37 |
| Cosmo | warm | 5582.0 → 5718.6 | 0.98× [0.93–0.99] | 1232 → 1226 | +35 |
| Cosmo | hot | 82.8 → 260.2 | 0.32× [0.31–0.33] | 1234 → 1226 | +33 |

### dagger · `//hilt-compiler/main/java/dagger/hilt/processor/internal/root/ir:ir`

[google/dagger @ 6d328d76a9](https://github.com/google/dagger/tree/6d328d76a9a01a08dd4b95ec75871b0f54a0596e) · edit `AggregatedRootIrValidator.kt`

Cosmo · 26 classes · matching class bytes

| Candidate | Phase | Time (ms) | Speedup | Server RSS | Δ RSS |
|---|---|---:|---:|---:|---:|
| Cosmo | cold | 8639.6 → 8721.4 | 0.99× [0.98–0.99] | 1166 → 1120 | -39 |
| Cosmo | warm | 945.3 → 1108.4 | 0.85× [0.84–0.87] | 1167 → 1121 | -41 |
| Cosmo | hot | 26.6 → 229.3 | 0.12× [0.10–0.12] | 1167 → 1121 | -41 |

### flogger-checks · `//api:checks`

[google/flogger @ 1861ca553a](https://github.com/google/flogger/tree/1861ca553a7e4a595143f6daf93eb906771ad20c) · edit `Checks.java`

Cosmo · 1 class · matching class bytes

| Candidate | Phase | Time (ms) | Speedup | Server RSS | Δ RSS |
|---|---|---:|---:|---:|---:|
| Cosmo | cold | 5795.2 → 5975.2 | 0.97× [0.90–0.99] | 1145 → 1126 | -21 |
| Cosmo | warm | 96.0 → 295.2 | 0.33× [0.33–0.34] | 1146 → 1127 | -22 |
| Cosmo | hot | 25.8 → 205.2 | 0.13× [0.12–0.17] | 1146 → 1127 | -22 |

### brotli · `//:brotlienc`

[google/brotli @ eb91887887](https://github.com/google/brotli/tree/eb91887887564007363be8e098a1809bae3967b0) · edit `encode.c`

Cosmo · 23 objects · matching object bytes

| Candidate | Phase | Time (ms) | Speedup | Server RSS | Δ RSS |
|---|---|---:|---:|---:|---:|
| Cosmo | cold | 3199.6 → 3437.4 | 0.94× [0.91–0.96] | 512 → 542 | -2 |
| Cosmo | warm | 324.2 → 508.2 | 0.64× [0.64–0.64] | 513 → 543 | -2 |
| Cosmo | hot | 14.5 → 200.0 | 0.07× [0.07–0.09] | 513 → 542 | -2 |

### snappy · `//:snappy`

[google/snappy @ 9466064593](https://github.com/google/snappy/tree/946606459314e55d029c85f9a8c46f8809467f0f) · edit `snappy.cc`

Cosmo · 2 objects · matching object bytes

| Candidate | Phase | Time (ms) | Speedup | Server RSS | Δ RSS |
|---|---|---:|---:|---:|---:|
| Cosmo | cold | 2615.1 → 2745.0 | 0.94× [0.92–0.97] | 498 → 540 | +11 |
| Cosmo | warm | 329.3 → 515.0 | 0.65× [0.64–0.65] | 499 → 541 | +11 |
| Cosmo | hot | 13.8 → 200.7 | 0.07× [0.06–0.09] | 499 → 542 | +11 |

### re2 · `//:re2`

[google/re2 @ f8d59480c6](https://github.com/google/re2/tree/f8d59480c652c6ced3de7de5a54f43769c6feb1a) · edit `re2.cc`

Cosmo · 22 objects · matching object bytes

| Candidate | Phase | Time (ms) | Speedup | Server RSS | Δ RSS |
|---|---|---:|---:|---:|---:|
| Cosmo | cold | 12896.9 → 13112.1 | 0.98× [0.97–0.99] | 744 → 730 | -14 |
| Cosmo | warm | 637.9 → 828.7 | 0.77× [0.77–0.77] | 745 → 731 | -14 |
| Cosmo | hot | 22.5 → 213.5 | 0.11× [0.10–0.12] | 745 → 731 | -14 |

### abseil-cpp · `//absl/strings:strings`

[abseil/abseil-cpp @ c8713eceb8](https://github.com/abseil/abseil-cpp/tree/c8713eceb8a95713b52c067c735ef4dd8cdba460) · edit `str_cat.cc`

Cosmo · 14 objects · matching object bytes

| Candidate | Phase | Time (ms) | Speedup | Server RSS | Δ RSS |
|---|---|---:|---:|---:|---:|
| Cosmo | cold | 5584.3 → 5925.9 | 0.94× [0.93–0.95] | 813 → 801 | -12 |
| Cosmo | warm | 391.1 → 571.7 | 0.68× [0.66–0.70] | 814 → 801 | -12 |
| Cosmo | hot | 17.1 → 203.2 | 0.08× [0.08–0.09] | 814 → 801 | -12 |
