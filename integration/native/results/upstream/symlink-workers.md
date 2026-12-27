## Upstream builds on darwin-arm64 · Apple M5 Max

2026-12-27 UTC · `322b84776d65` · 1 paired round · 4 jobs · CodSpeed 5.8.3 with profiling

bazel 9.4.0 vs bazel 9.4.0-trufflestar.7 · JDK 25.0.2+10-69 · rules_elide `b597d600ccdc` · Elide 1.7.0-rc.3

Cold starts a new server after fetching dependencies. Warm edits one source and recompiles it. Hot rebuilds unchanged on the same server.

Each pair shows stock → candidate medians. Speedup is the median of baseline time divided by candidate time. Above 1× favors the candidate. RSS is sampled peak MiB. The tree sums the server and its descendants at each sample. Δ tree is the median paired difference.

Banda uses the stock compiler. Routes show the requested target / all observed dispatches, including fallbacks.

**Exploratory single round.** Repeat before drawing performance conclusions.

Changes vs `d2a3fa01df31` show candidate time and tree RSS. Negative values favor the new build.

### dagger · `//hilt-compiler/main/java/dagger/hilt/processor/internal/root/ir:ir`

[google/dagger @ 6d328d76a9](https://github.com/google/dagger/tree/6d328d76a9a01a08dd4b95ec75871b0f54a0596e) · edit `AggregatedRootIrValidator.kt`

Banda · 26 classes · matching class bytes

| Candidate | Phase | Time (ms) | Speedup | Server RSS | Tree RSS | Δ tree | Δ time vs prior | Δ tree vs prior |
|---|---|---:|---:|---:|---:|---:|---:|---:|
| Banda | cold | 9733.6 → 7379.1 | 1.32× | 756 → 698 | 1649 → 1574 | -75 | -4.5% | +1.1% |
| Banda | warm | 674.4 → 599.1 | 1.13× | 768 → 699 | 1707 → 1619 | -88 | -8.9% | +1.2% |
| Banda | hot | 93.3 → 39.3 | 2.37× | 777 → 699 | 1713 → 1613 | -100 | -12.1% | +1.1% |

### flogger · `//google:flogger`

[google/flogger @ 1861ca553a](https://github.com/google/flogger/tree/1861ca553a7e4a595143f6daf93eb906771ad20c) · edit `GoogleLogger.java`

Banda · 8 classes · matching class bytes

| Candidate | Phase | Time (ms) | Speedup | Server RSS | Tree RSS | Δ tree | Δ time vs prior | Δ tree vs prior |
|---|---|---:|---:|---:|---:|---:|---:|---:|
| Banda | cold | 8225.8 → 6605.4 | 1.25× | 759 → 741 | 2272 → 2254 | -18 | -3.0% | -4.3% |
| Banda | warm | 225.1 → 141.8 | 1.59× | 789 → 743 | 1331 → 1284 | -46 | -5.9% | -13.2% |
| Banda | hot | 95.9 → 52.9 | 1.81× | 787 → 743 | 1329 → 1285 | -44 | -1.3% | -13.5% |

### guice · `//core/src/com/google/inject:inject`

[google/guice @ c818bde03b](https://github.com/google/guice/tree/c818bde03b14b803871777a3b176db3ac2c6184e) · edit `Guice.java`

Banda · 473 classes · matching class bytes

| Candidate | Phase | Time (ms) | Speedup | Server RSS | Tree RSS | Δ tree | Δ time vs prior | Δ tree vs prior |
|---|---|---:|---:|---:|---:|---:|---:|---:|
| Banda | cold | 8884.3 → 7486.3 | 1.19× | 710 → 624 | 2162 → 2123 | -39 | +3.0% | +4.2% |
| Banda | warm | 1132.8 → 916.0 | 1.24× | 730 → 626 | 1406 → 1344 | -63 | -5.0% | +7.1% |
| Banda | hot | 94.3 → 40.4 | 2.33× | 743 → 626 | 1426 → 1343 | -82 | -10.5% | +7.1% |

### trufflecel · `//:trufflecel`

[elide-dev/trufflecel @ a40ead8204](https://github.com/elide-dev/trufflecel/tree/a40ead8204c7b8643097d007c91174b165dbb1c5) · edit `Parser.java`

Banda · 193 classes · matching class bytes

| Candidate | Phase | Time (ms) | Speedup | Server RSS | Tree RSS | Δ tree | Δ time vs prior | Δ tree vs prior |
|---|---|---:|---:|---:|---:|---:|---:|---:|
| Banda | cold | 11015.4 → 9680.1 | 1.14× | 759 → 791 | 2202 → 2248 | +46 | +1.1% | +1.8% |
| Banda | warm | 951.7 → 863.9 | 1.10× | 768 → 792 | 1301 → 1462 | +160 | +1.0% | +11.3% |
| Banda | hot | 128.9 → 39.1 | 3.29× | 766 → 792 | 1306 → 1462 | +156 | -15.5% | +11.7% |

### closure-compiler · `//:compiler_lib_no_runtime_libs`

[google/closure-compiler @ 0c5173d5f3](https://github.com/google/closure-compiler/tree/0c5173d5f3b7bbdb2213e8fb0cbd7fa19a43ed11) · edit `Compiler.java`

Banda · 2,172 classes · matching class bytes

| Candidate | Phase | Time (ms) | Speedup | Server RSS | Tree RSS | Δ tree | Δ time vs prior | Δ tree vs prior |
|---|---|---:|---:|---:|---:|---:|---:|---:|
| Banda | cold | 14995.7 → 14418.8 | 1.04× | 726 → 700 | 2256 → 2334 | +77 | +10.0% | +11.1% |
| Banda | warm | 4545.9 → 5324.9 | 0.85× | 745 → 702 | 2324 → 2315 | -9 | +16.3% | -8.7% |
| Banda | hot | 133.2 → 47.4 | 2.81× | 748 → 702 | 2340 → 2162 | -178 | -3.3% | -14.7% |

### flogger-checks · `//api:checks`

[google/flogger @ 1861ca553a](https://github.com/google/flogger/tree/1861ca553a7e4a595143f6daf93eb906771ad20c) · edit `Checks.java`

Banda · 1 class · matching class bytes

| Candidate | Phase | Time (ms) | Speedup | Server RSS | Tree RSS | Δ tree | Δ time vs prior | Δ tree vs prior |
|---|---|---:|---:|---:|---:|---:|---:|---:|
| Banda | cold | 6941.5 → 5083.1 | 1.37× | 764 → 604 | 2210 → 2079 | -131 | -5.9% | -1.3% |
| Banda | warm | 152.8 → 89.8 | 1.70× | 774 → 605 | 1072 → 910 | -162 | -2.6% | -3.8% |
| Banda | hot | 91.9 → 39.6 | 2.32× | 773 → 606 | 1075 → 910 | -164 | -20.8% | -4.5% |
