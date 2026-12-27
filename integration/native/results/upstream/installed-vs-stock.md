## Upstream builds on darwin-arm64 · Apple M5 Max

2026-12-27 UTC · `0e32dbf707b8` · 1 paired round · 4 jobs · CodSpeed 5.8.3 with profiling

bazel 9.4.0 vs bazel 9.4.0-trufflestar.7 · JDK 25.0.2+10-69 · rules_elide `b597d600ccdc` · Elide 1.7.0-rc.3

Cold starts a new server after fetching dependencies. Warm edits one source and recompiles it. Hot rebuilds unchanged on the same server.

Each pair shows stock → candidate medians. Speedup is the median of baseline time divided by candidate time. Above 1× favors the candidate. RSS is sampled peak MiB. The tree sums the server and its descendants at each sample. Δ tree is the median paired difference.

Banda uses the stock compiler. Banda + Elide uses the tuned workers. Routes show the requested target / all observed dispatches, including fallbacks.

All Elide trials share a verified installation. Compiler and Java version probes ran before timing. Each trial starts fresh workers.

**Exploratory single round.** Repeat before drawing performance conclusions.

### dagger · `//hilt-compiler/main/java/dagger/hilt/processor/internal/root/ir:ir`

[google/dagger @ 6d328d76a9](https://github.com/google/dagger/tree/6d328d76a9a01a08dd4b95ec75871b0f54a0596e) · edit `AggregatedRootIrValidator.kt`

Banda + Elide · 26 classes · same names, different class bytes, matching public JVM signatures · routes elide / elide

| Candidate | Phase | Time (ms) | Speedup | Server RSS | Tree RSS | Δ tree |
|---|---|---:|---:|---:|---:|---:|
| Banda + Elide | cold | 11445.1 → 7041.9 | 1.63× | 766 → 1214 | 1553 → 2225 | +672 |
| Banda + Elide | warm | 846.3 → 289.1 | 2.93× | 770 → 1215 | 1594 → 2264 | +670 |
| Banda + Elide | hot | 103.9 → 47.8 | 2.17× | 772 → 1216 | 1599 → 2222 | +623 |

### flogger · `//google:flogger`

[google/flogger @ 1861ca553a](https://github.com/google/flogger/tree/1861ca553a7e4a595143f6daf93eb906771ad20c) · edit `GoogleLogger.java`

Banda + Elide · 8 classes · matching class bytes · routes elide / elide

| Candidate | Phase | Time (ms) | Speedup | Server RSS | Tree RSS | Δ tree |
|---|---|---:|---:|---:|---:|---:|
| Banda + Elide | cold | 8129.1 → 7109.5 | 1.14× | 727 → 1106 | 2170 → 2931 | +761 |
| Banda + Elide | warm | 245.1 → 145.4 | 1.69× | 754 → 1107 | 1315 → 2043 | +728 |
| Banda + Elide | hot | 92.1 → 89.2 | 1.03× | 755 → 1108 | 1323 → 2045 | +722 |
