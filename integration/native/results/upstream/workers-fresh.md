## Upstream builds on darwin-arm64 · Apple M5 Max

2026-12-27 UTC · `aed087554a0e` · 1 paired round · 4 jobs · CodSpeed 5.8.3 with profiling

bazel 9.4.0-trufflestar.7 · JDK 25.0.2+10-69 · rules_elide `b597d600ccdc` · Elide 1.7.0-rc.3

Cold starts a new server after fetching dependencies. Warm edits one source and recompiles it. Hot rebuilds unchanged on the same server.

Each pair shows Elide defaults → candidate medians. Speedup is the median of baseline time divided by candidate time. Above 1× favors the candidate. RSS is sampled peak MiB. The tree sums the server and its descendants at each sample. Δ tree is the median paired difference.

Both configurations use the same Banda and Elide binaries. Routes show the requested target / all observed dispatches, including fallbacks.

**Exploratory single round.** Repeat before drawing performance conclusions.

### dagger · `//hilt-compiler/main/java/dagger/hilt/processor/internal/root/ir:ir`

[google/dagger @ 6d328d76a9](https://github.com/google/dagger/tree/6d328d76a9a01a08dd4b95ec75871b0f54a0596e) · edit `AggregatedRootIrValidator.kt`

Tuned Elide · 26 classes · matching class bytes, matching public JVM signatures · routes elide / elide

| Candidate | Phase | Time (ms) | Speedup | Server RSS | Tree RSS | Δ tree |
|---|---|---:|---:|---:|---:|---:|
| Tuned Elide | cold | 14457.1 → 12980.7 | 1.11× | 1170 → 1143 | 2492 → 2178 | -315 |
| Tuned Elide | warm | 332.8 → 426.5 | 0.78× | 1173 → 1144 | 2544 → 2228 | -316 |
| Tuned Elide | hot | 48.0 → 60.0 | 0.80× | 1174 → 1146 | 2541 → 2227 | -313 |

### flogger · `//google:flogger`

[google/flogger @ 1861ca553a](https://github.com/google/flogger/tree/1861ca553a7e4a595143f6daf93eb906771ad20c) · edit `GoogleLogger.java`

Tuned Elide · 8 classes · matching class bytes · routes elide / elide

| Candidate | Phase | Time (ms) | Speedup | Server RSS | Tree RSS | Δ tree |
|---|---|---:|---:|---:|---:|---:|
| Tuned Elide | cold | 13709.5 → 13008.0 | 1.05× | 1020 → 1163 | 3161 → 3266 | +105 |
| Tuned Elide | warm | 161.2 → 183.0 | 0.88× | 1023 → 1165 | 2447 → 2130 | -317 |
| Tuned Elide | hot | 48.5 → 59.7 | 0.81× | 1026 → 1165 | 2447 → 2129 | -318 |

### trufflecel · `//:trufflecel`

[elide-dev/trufflecel @ a40ead8204](https://github.com/elide-dev/trufflecel/tree/a40ead8204c7b8643097d007c91174b165dbb1c5) · edit `Parser.java`

Tuned Elide · 193 classes · matching class bytes · routes stock / mixed

| Candidate | Phase | Time (ms) | Speedup | Server RSS | Tree RSS | Δ tree |
|---|---|---:|---:|---:|---:|---:|
| Tuned Elide | cold | 21137.4 → 17794.7 | 1.19× | 1015 → 1044 | 3206 → 3281 | +75 |
| Tuned Elide | warm | 941.5 → 966.8 | 0.97× | 1017 → 1045 | 3148 → 2632 | -516 |
| Tuned Elide | hot | 65.7 → 97.4 | 0.67× | 1017 → 1046 | 3155 → 2633 | -521 |

### closure-compiler · `//:compiler_lib_no_runtime_libs`

[google/closure-compiler @ 0c5173d5f3](https://github.com/google/closure-compiler/tree/0c5173d5f3b7bbdb2213e8fb0cbd7fa19a43ed11) · edit `Compiler.java`

Tuned Elide · 2,172 classes · matching class bytes · routes stock / mixed

| Candidate | Phase | Time (ms) | Speedup | Server RSS | Tree RSS | Δ tree |
|---|---|---:|---:|---:|---:|---:|
| Tuned Elide | cold | 21905.3 → 20187.7 | 1.09× | 1143 → 996 | 4239 → 3611 | -628 |
| Tuned Elide | warm | 6139.5 → 4754.7 | 1.29× | 1146 → 999 | 4755 → 3597 | -1158 |
| Tuned Elide | hot | 74.3 → 69.1 | 1.07× | 1146 → 997 | 4679 → 3496 | -1183 |

### guice · `//core/src/com/google/inject:inject`

[google/guice @ c818bde03b](https://github.com/google/guice/tree/c818bde03b14b803871777a3b176db3ac2c6184e) · edit `Guice.java`

Tuned Elide · 473 classes · matching class bytes · routes stock / mixed

| Candidate | Phase | Time (ms) | Speedup | Server RSS | Tree RSS | Δ tree |
|---|---|---:|---:|---:|---:|---:|
| Tuned Elide | cold | 16522.7 → 14283.9 | 1.16× | 840 → 840 | 3601 → 3016 | -584 |
| Tuned Elide | warm | 1025.8 → 1005.6 | 1.02× | 844 → 840 | 3814 → 2600 | -1214 |
| Tuned Elide | hot | 49.2 → 63.4 | 0.78× | 842 → 845 | 3814 → 2605 | -1209 |

### flogger-checks · `//api:checks`

[google/flogger @ 1861ca553a](https://github.com/google/flogger/tree/1861ca553a7e4a595143f6daf93eb906771ad20c) · edit `Checks.java`

Tuned Elide · 1 class · matching class bytes · routes elide / elide

| Candidate | Phase | Time (ms) | Speedup | Server RSS | Tree RSS | Δ tree |
|---|---|---:|---:|---:|---:|---:|
| Tuned Elide | cold | 13211.7 → 10737.2 | 1.23× | 871 → 885 | 3111 → 3061 | -50 |
| Tuned Elide | warm | 63.3 → 59.2 | 1.07× | 872 → 888 | 2105 → 1745 | -359 |
| Tuned Elide | hot | 56.1 → 44.9 | 1.25× | 876 → 888 | 2109 → 1748 | -360 |
