## Upstream builds on darwin-arm64 · Apple M5 Max

2026-12-27 UTC · `d2a3fa01df31` · 1 paired round · 4 jobs · CodSpeed 5.8.3 with profiling

bazel 9.4.0 vs bazel 9.4.0-trufflestar.7 · JDK 25.0.2+10-69 · rules_elide `b597d600ccdc` · Elide 1.7.0-rc.3

Cold starts a new server after fetching dependencies. Warm edits one source and recompiles it. Hot rebuilds unchanged on the same server.

Each pair shows stock → candidate medians. Speedup is the median of baseline time divided by candidate time. Above 1× favors the candidate. RSS is sampled peak MiB. The tree sums the server and its descendants at each sample. Δ tree is the median paired difference.

Banda uses the stock compiler. Routes show the requested target / all observed dispatches, including fallbacks.

**Exploratory single round.** Repeat before drawing performance conclusions.

### dagger · `//hilt-compiler/main/java/dagger/hilt/processor/internal/root/ir:ir`

[google/dagger @ 6d328d76a9](https://github.com/google/dagger/tree/6d328d76a9a01a08dd4b95ec75871b0f54a0596e) · edit `AggregatedRootIrValidator.kt`

Banda · 26 classes · matching class bytes

| Candidate | Phase | Time (ms) | Speedup | Server RSS | Tree RSS | Δ tree |
|---|---|---:|---:|---:|---:|---:|
| Banda | cold | 9894.8 → 7725.3 | 1.28× | 745 → 684 | 1598 → 1556 | -42 |
| Banda | warm | 720.7 → 657.8 | 1.10× | 750 → 688 | 1651 → 1599 | -52 |
| Banda | hot | 123.3 → 44.8 | 2.75× | 762 → 686 | 1659 → 1595 | -64 |

### flogger · `//google:flogger`

[google/flogger @ 1861ca553a](https://github.com/google/flogger/tree/1861ca553a7e4a595143f6daf93eb906771ad20c) · edit `GoogleLogger.java`

Banda · 8 classes · matching class bytes

| Candidate | Phase | Time (ms) | Speedup | Server RSS | Tree RSS | Δ tree |
|---|---|---:|---:|---:|---:|---:|
| Banda | cold | 8278.0 → 6808.8 | 1.22× | 722 → 833 | 2217 → 2355 | +138 |
| Banda | warm | 218.0 → 150.8 | 1.45× | 752 → 835 | 1357 → 1481 | +123 |
| Banda | hot | 94.3 → 53.6 | 1.76× | 749 → 835 | 1369 → 1486 | +116 |

### guice · `//core/src/com/google/inject:inject`

[google/guice @ c818bde03b](https://github.com/google/guice/tree/c818bde03b14b803871777a3b176db3ac2c6184e) · edit `Guice.java`

Banda · 473 classes · matching class bytes

| Candidate | Phase | Time (ms) | Speedup | Server RSS | Tree RSS | Δ tree |
|---|---|---:|---:|---:|---:|---:|
| Banda | cold | 8972.8 → 7268.9 | 1.23× | 716 → 642 | 2176 → 2037 | -139 |
| Banda | warm | 1071.5 → 964.0 | 1.11× | 730 → 644 | 1407 → 1254 | -153 |
| Banda | hot | 89.2 → 45.2 | 1.97× | 734 → 644 | 1417 → 1254 | -163 |

### trufflecel · `//:trufflecel`

[elide-dev/trufflecel @ a40ead8204](https://github.com/elide-dev/trufflecel/tree/a40ead8204c7b8643097d007c91174b165dbb1c5) · edit `Parser.java`

Banda · 193 classes · matching class bytes

| Candidate | Phase | Time (ms) | Speedup | Server RSS | Tree RSS | Δ tree |
|---|---|---:|---:|---:|---:|---:|
| Banda | cold | 11098.0 → 9572.0 | 1.16× | 742 → 751 | 2136 → 2209 | +74 |
| Banda | warm | 898.6 → 855.6 | 1.05× | 752 → 752 | 1307 → 1314 | +6 |
| Banda | hot | 126.2 → 46.3 | 2.73× | 751 → 754 | 1312 → 1308 | -4 |

### closure-compiler · `//:compiler_lib_no_runtime_libs`

[google/closure-compiler @ 0c5173d5f3](https://github.com/google/closure-compiler/tree/0c5173d5f3b7bbdb2213e8fb0cbd7fa19a43ed11) · edit `Compiler.java`

Banda · 2,172 classes · matching class bytes

| Candidate | Phase | Time (ms) | Speedup | Server RSS | Tree RSS | Δ tree |
|---|---|---:|---:|---:|---:|---:|
| Banda | cold | 15219.5 → 13106.5 | 1.16× | 720 → 723 | 2128 → 2101 | -27 |
| Banda | warm | 4744.4 → 4578.2 | 1.04× | 737 → 725 | 2129 → 2536 | +407 |
| Banda | hot | 97.9 → 49.0 | 2.00× | 737 → 724 | 2144 → 2535 | +390 |

### flogger-checks · `//api:checks`

[google/flogger @ 1861ca553a](https://github.com/google/flogger/tree/1861ca553a7e4a595143f6daf93eb906771ad20c) · edit `Checks.java`

Banda · 1 class · matching class bytes

| Candidate | Phase | Time (ms) | Speedup | Server RSS | Tree RSS | Δ tree |
|---|---|---:|---:|---:|---:|---:|
| Banda | cold | 8200.1 → 5399.6 | 1.52× | 738 → 616 | 2128 → 2107 | -20 |
| Banda | warm | 168.4 → 92.2 | 1.83× | 757 → 619 | 1067 → 946 | -121 |
| Banda | hot | 105.0 → 50.0 | 2.10× | 766 → 619 | 1083 → 953 | -129 |
