## Upstream builds on darwin-arm64 · Apple M5 Max

2026-12-27 UTC · `0e32dbf707b8` · 3 paired rounds · 4 jobs · CodSpeed 5.8.3 with profiling

bazel 9.4.0-trufflestar.7 · JDK 25.0.2+10-69 · rules_elide `b597d600ccdc` · Elide 1.7.0-rc.3

Cold starts a new server after fetching dependencies. Warm edits one source and recompiles it. Hot rebuilds unchanged on the same server.

Each pair shows Elide defaults → candidate medians. Speedup is the median of baseline time divided by candidate time. Above 1× favors the candidate. RSS is sampled peak MiB. The tree sums the server and its descendants at each sample. Δ tree is the median paired difference.

Both configurations use the same Banda and Elide binaries. Routes show the requested target / all observed dispatches, including fallbacks.

All Elide trials share a verified installation. Compiler and Java version probes ran before timing. Each trial starts fresh workers.

Brackets give the lowest and highest paired speedups. A range spanning 1× means the advantage was inconsistent.

### dagger · `//hilt-compiler/main/java/dagger/hilt/processor/internal/root/ir:ir`

[google/dagger @ 6d328d76a9](https://github.com/google/dagger/tree/6d328d76a9a01a08dd4b95ec75871b0f54a0596e) · edit `AggregatedRootIrValidator.kt`

Tuned Elide · 26 classes · matching class bytes, matching public JVM signatures · routes elide / elide

| Candidate | Phase | Time (ms) | Speedup | Server RSS | Tree RSS | Δ tree |
|---|---|---:|---:|---:|---:|---:|
| Tuned Elide | cold | 9636.1 → 7003.3 | 1.39× [1.29–1.41] | 1098 → 1049 | 2759 → 2091 | -605 |
| Tuned Elide | warm | 332.7 → 376.7 | 0.88× [0.71–1.03] | 1035 → 1050 | 2806 → 2129 | -599 |
| Tuned Elide | hot | 46.3 → 60.0 | 0.81× [0.77–0.87] | 1034 → 1043 | 2808 → 2070 | -605 |

### flogger · `//google:flogger`

[google/flogger @ 1861ca553a](https://github.com/google/flogger/tree/1861ca553a7e4a595143f6daf93eb906771ad20c) · edit `GoogleLogger.java`

Tuned Elide · 8 classes · matching class bytes · routes elide / elide

| Candidate | Phase | Time (ms) | Speedup | Server RSS | Tree RSS | Δ tree |
|---|---|---:|---:|---:|---:|---:|
| Tuned Elide | cold | 9040.9 → 7355.2 | 1.21× [1.17–1.30] | 1036 → 1027 | 3015 → 3177 | +162 |
| Tuned Elide | warm | 203.3 → 199.8 | 1.03× [0.76–1.14] | 1038 → 1027 | 2378 → 1998 | -380 |
| Tuned Elide | hot | 69.4 → 54.6 | 1.36× [0.91–1.50] | 1038 → 1031 | 2377 → 2001 | -375 |
