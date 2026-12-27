## Upstream builds on darwin-arm64 · Apple M5 Max

2026-12-27 UTC · `5568b99e1d41` · 3 paired rounds · 4 jobs · CodSpeed 5.8.3 with profiling

bazel 9.4.0 vs bazel 9.4.0-trufflestar.7 · JDK 25.0.2+10-69 · rules_elide `b597d600ccdc` · Elide 1.7.0-rc.3

Cold starts a new server after fetching dependencies. Warm edits one source and recompiles it. Hot rebuilds unchanged on the same server.

Each pair shows stock → candidate medians. Speedup is the median of stock time divided by candidate time. Above 1× favors the candidate. RSS is sampled peak MiB. The tree sums the server and its descendants at each sample.

Banda uses the stock compiler. Banda + Elide uses the upstream compiler router. Routes show the requested target / all observed dispatches, including fallbacks.

Brackets give the lowest and highest paired speedups. A range spanning 1× means the advantage was inconsistent.

### dagger · `//hilt-compiler/main/java/dagger/hilt/processor/internal/root/ir:ir`

[google/dagger @ 6d328d76a9](https://github.com/google/dagger/tree/6d328d76a9a01a08dd4b95ec75871b0f54a0596e) · edit `AggregatedRootIrValidator.kt`

Banda · 26 classes · matching class bytes

Banda + Elide · 25 classes · matching public signatures, excluding the synthetic Predicate adapter · routes elide / elide

| Candidate | Phase | Time (ms) | Speedup | Server RSS | Tree RSS | Δ tree |
|---|---|---:|---:|---:|---:|---:|
| Banda | cold | 9565.4 → 8078.9 | 1.20× [0.94–1.22] | 754 → 653 | 1616 → 1503 | -98 |
| Banda | warm | 781.8 → 801.9 | 0.97× [0.74–1.47] | 758 → 656 | 1673 → 1501 | -173 |
| Banda | hot | 94.0 → 55.0 | 1.71× [1.69–1.82] | 762 → 654 | 1677 → 1494 | -183 |
| Banda + Elide | cold | 9565.4 → 13439.0 | 0.70× [0.67–0.76] | 754 → 1114 | 1616 → 2938 | +1322 |
| Banda + Elide | warm | 781.8 → 363.9 | 1.68× [1.66–2.84] | 758 → 1114 | 1673 → 2987 | +1318 |
| Banda + Elide | hot | 94.0 → 81.9 | 1.23× [1.09–1.51] | 762 → 1116 | 1677 → 2984 | +1313 |
