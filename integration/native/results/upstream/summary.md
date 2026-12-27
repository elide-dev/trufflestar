## Upstream builds on darwin-arm64 · Apple M5 Max

2026-12-27 UTC · `5568b99e1d41` · 1 paired round · 4 jobs · CodSpeed 5.8.3 with profiling

bazel 9.4.0 vs bazel 9.4.0-trufflestar.7 · JDK 25.0.2+10-69 · rules_elide `b597d600ccdc` · Elide 1.7.0-rc.3

Cold starts a new server after fetching dependencies. Warm edits one source and recompiles it. Hot rebuilds unchanged on the same server.

Each pair shows stock → candidate medians. Speedup is the median of stock time divided by candidate time. Above 1× favors the candidate. RSS is sampled peak MiB. The tree sums the server and its descendants at each sample.

Banda uses the stock compiler. Banda + Elide uses the upstream compiler router. Routes show the requested target / all observed dispatches, including fallbacks.

**Exploratory single round.** Repeat before drawing performance conclusions.

### guice · `//core/src/com/google/inject:inject`

[google/guice @ c818bde03b](https://github.com/google/guice/tree/c818bde03b14b803871777a3b176db3ac2c6184e) · edit `Guice.java`

Banda · 473 classes · matching class bytes

Banda + Elide · 473 classes · matching class bytes · routes stock / mixed

| Candidate | Phase | Time (ms) | Speedup | Server RSS | Tree RSS | Δ tree |
|---|---|---:|---:|---:|---:|---:|
| Banda | cold | 10335.8 → 10127.3 | 1.02× | 736 → 562 | 2089 → 1960 | -130 |
| Banda | warm | 1403.3 → 1971.8 | 0.71× | 585 → 461 | 1194 → 1072 | -122 |
| Banda | hot | 112.9 → 97.0 | 1.16× | 608 → 432 | 1216 → 1074 | -142 |
| Banda + Elide | cold | 10335.8 → 11557.5 | 0.89× | 736 → 917 | 2089 → 3362 | +1273 |
| Banda + Elide | warm | 1403.3 → 1237.5 | 1.13× | 585 → 432 | 1194 → 3491 | +2297 |
| Banda + Elide | hot | 112.9 → 57.3 | 1.97× | 608 → 472 | 1216 → 3064 | +1848 |

### flogger · `//google:flogger`

[google/flogger @ 1861ca553a](https://github.com/google/flogger/tree/1861ca553a7e4a595143f6daf93eb906771ad20c) · edit `GoogleLogger.java`

Banda · 8 classes · matching class bytes

Banda + Elide · 8 classes · matching class bytes · routes elide / elide

| Candidate | Phase | Time (ms) | Speedup | Server RSS | Tree RSS | Δ tree |
|---|---|---:|---:|---:|---:|---:|
| Banda | cold | 9259.1 → 6837.6 | 1.35× | 771 → 832 | 2198 → 2250 | +53 |
| Banda | warm | 261.0 → 256.7 | 1.02× | 780 → 836 | 1358 → 1393 | +35 |
| Banda | hot | 131.7 → 75.3 | 1.75× | 787 → 837 | 1373 → 1396 | +24 |
| Banda + Elide | cold | 9259.1 → 9915.3 | 0.93× | 771 → 1114 | 2198 → 3318 | +1121 |
| Banda + Elide | warm | 261.0 → 187.9 | 1.39× | 780 → 1081 | 1358 → 2407 | +1050 |
| Banda + Elide | hot | 131.7 → 49.2 | 2.68× | 787 → 1080 | 1373 → 2407 | +1035 |

### trufflecel · `//:trufflecel`

[elide-dev/trufflecel @ a40ead8204](https://github.com/elide-dev/trufflecel/tree/a40ead8204c7b8643097d007c91174b165dbb1c5) · edit `Parser.java`

Banda · 193 classes · matching class bytes

Banda + Elide · 193 classes · matching class bytes · routes stock / mixed

| Candidate | Phase | Time (ms) | Speedup | Server RSS | Tree RSS | Δ tree |
|---|---|---:|---:|---:|---:|---:|
| Banda | cold | 12996.4 → 9616.9 | 1.35× | 741 → 678 | 2124 → 2128 | +4 |
| Banda | warm | 1408.0 → 997.5 | 1.41× | 692 → 679 | 1221 → 1219 | -2 |
| Banda | hot | 145.8 → 54.3 | 2.69× | 702 → 682 | 1220 → 1220 | +0 |
| Banda + Elide | cold | 12996.4 → 17917.3 | 0.73× | 741 → 956 | 2124 → 2843 | +720 |
| Banda + Elide | warm | 1408.0 → 1023.7 | 1.38× | 692 → 526 | 1221 → 2734 | +1513 |
| Banda + Elide | hot | 145.8 → 57.4 | 2.54× | 702 → 530 | 1220 → 2732 | +1513 |

### closure-compiler · `//:compiler_lib_no_runtime_libs`

[google/closure-compiler @ 0c5173d5f3](https://github.com/google/closure-compiler/tree/0c5173d5f3b7bbdb2213e8fb0cbd7fa19a43ed11) · edit `Compiler.java`

Banda · 2,172 classes · matching class bytes

Banda + Elide · 2,172 classes · matching class bytes · routes stock / mixed

| Candidate | Phase | Time (ms) | Speedup | Server RSS | Tree RSS | Δ tree |
|---|---|---:|---:|---:|---:|---:|
| Banda | cold | 20536.5 → 17139.5 | 1.20× | 696 → 705 | 2126 → 2038 | -88 |
| Banda | warm | 5007.5 → 5063.2 | 0.99× | 692 → 486 | 2167 → 1900 | -267 |
| Banda | hot | 136.7 → 65.7 | 2.08× | 703 → 510 | 2181 → 1924 | -258 |
| Banda + Elide | cold | 20536.5 → 16216.6 | 1.27× | 696 → 1137 | 2126 → 4274 | +2148 |
| Banda + Elide | warm | 5007.5 → 4510.7 | 1.11× | 692 → 633 | 2167 → 3362 | +1195 |
| Banda + Elide | hot | 136.7 → 69.9 | 1.96× | 703 → 670 | 2181 → 3261 | +1080 |

### dagger · `//hilt-compiler/main/java/dagger/hilt/processor/internal/root/ir:ir`

[google/dagger @ 6d328d76a9](https://github.com/google/dagger/tree/6d328d76a9a01a08dd4b95ec75871b0f54a0596e) · edit `AggregatedRootIrValidator.kt`

Banda · 26 classes · matching class bytes

Banda + Elide · 25 classes · matching public signatures, excluding the synthetic Predicate adapter · routes elide / elide

| Candidate | Phase | Time (ms) | Speedup | Server RSS | Tree RSS | Δ tree |
|---|---|---:|---:|---:|---:|---:|
| Banda | cold | 9349.5 → 7950.3 | 1.18× | 766 → 628 | 1597 → 1381 | -216 |
| Banda | warm | 993.8 → 917.2 | 1.08× | 765 → 292 | 1633 → 935 | -699 |
| Banda | hot | 371.6 → 50.4 | 7.38× | 497 → 309 | 888 → 952 | +64 |
| Banda + Elide | cold | 9349.5 → 14477.7 | 0.65× | 766 → 1120 | 1597 → 2174 | +578 |
| Banda + Elide | warm | 993.8 → 330.8 | 3.00× | 765 → 960 | 1633 → 2251 | +617 |
| Banda + Elide | hot | 371.6 → 51.1 | 7.28× | 497 → 982 | 888 → 2264 | +1376 |

### flogger-checks · `//api:checks`

[google/flogger @ 1861ca553a](https://github.com/google/flogger/tree/1861ca553a7e4a595143f6daf93eb906771ad20c) · edit `Checks.java`

Banda · 1 class · matching class bytes

Banda + Elide · 1 class · matching class bytes · routes elide / elide

| Candidate | Phase | Time (ms) | Speedup | Server RSS | Tree RSS | Δ tree |
|---|---|---:|---:|---:|---:|---:|
| Banda | cold | 7244.0 → 5433.9 | 1.33× | 741 → 610 | 2103 → 1993 | -110 |
| Banda | warm | 182.4 → 103.1 | 1.77× | 733 → 612 | 1015 → 938 | -77 |
| Banda | hot | 110.5 → 49.8 | 2.22× | 730 → 613 | 1022 → 940 | -82 |
| Banda + Elide | cold | 7244.0 → 8641.5 | 0.84× | 741 → 805 | 2103 → 2909 | +806 |
| Banda + Elide | warm | 182.4 → 88.0 | 2.07× | 733 → 468 | 1015 → 2116 | +1101 |
| Banda + Elide | hot | 110.5 → 47.5 | 2.33× | 730 → 475 | 1022 → 2119 | +1097 |
