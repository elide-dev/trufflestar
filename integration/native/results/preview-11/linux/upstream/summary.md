## Upstream builds on linux-x86_64 · AMD Ryzen Threadripper PRO 9965WX 24-Cores

2026-12-31 UTC · `36b4674dec34` · 3 paired rounds · 4 jobs · CodSpeed 5.8.3 with profiling

bazel 9.4.0 vs bazel 9.4.0-trufflestar.11 · JDK 25.0.2+10-69 · rules_elide `091d8906e786` · Elide 1.7.0-rc.4

Cold starts a new server after fetching dependencies. Warm edits one source and recompiles it. Hot rebuilds unchanged on the same server.

Each pair shows stock → candidate medians. Speedup is the median of baseline time divided by candidate time. Above 1× favors the candidate. RSS measures the Bazel server alone, in MiB. Δ RSS is the median paired difference in sampled peaks.

Banda uses the stock compiler. Banda + Elide uses the tuned workers. Routes show the requested target / all observed dispatches, including fallbacks.

Brackets give the lowest and highest paired speedups. A range spanning 1× means the advantage was inconsistent.

Changes vs `279ed50d341e` show candidate time and server RSS. Negative values favor the new build.

### Post-GC RSS

**Banda · 182.9 MiB** vs 535.5 MiB for stock across target medians. Banda had lower post-GC RSS on 10/10 targets.

**Banda + Elide · 208.5 MiB** vs 547.7 MiB for stock across target medians. Banda + Elide had lower post-GC RSS on 6/6 targets.

Post-GC RSS measures the Bazel server alone after a confirmed GC request and 12 seconds idle. Peak RSS is the highest reading across the three timed builds in each trial. Arrows show stock → candidate medians in MiB. Δ vs control is the median paired post-GC difference.

| Project | Candidate | Post-GC RSS | Δ vs control | Peak RSS | Before GC | At return | RSS change after GC |
|---|---|---:|---:|---:|---:|---:|---:|
| guice | Banda | 541.8 → 182.6 | -358.1 | 580.6 → 266.6 | 577.9 → 209.2 | 584.2 → 180.0 | -36.1 → -27.2 |
| guice | Banda + Elide | 541.8 → 206.4 | -336.2 | 580.6 → 328.5 | 577.9 → 314.7 | 584.2 → 205.4 | -36.1 → -108.2 |
| flogger | Banda | 578.0 → 189.7 | -388.6 | 608.2 → 282.3 | 599.1 → 281.4 | 606.1 → 190.8 | -21.1 → -92.0 |
| flogger | Banda + Elide | 578.0 → 210.5 | -367.5 | 608.2 → 346.4 | 599.1 → 312.3 | 606.1 → 209.3 | -21.1 → -101.5 |
| trufflecel | Banda | 553.7 → 192.8 | -359.2 | 554.7 → 306.5 | 549.6 → 215.5 | 560.7 → 190.5 | 4.1 → -22.8 |
| trufflecel | Banda + Elide | 553.7 → 207.3 | -346.0 | 554.7 → 334.9 | 549.6 → 276.9 | 560.7 → 205.9 | 4.1 → -69.6 |
| closure-compiler | Banda | 569.1 → 196.8 | -372.3 | 558.8 → 302.6 | 561.2 → 246.2 | 569.0 → 196.8 | 5.4 → -49.4 |
| closure-compiler | Banda + Elide | 569.1 → 213.2 | -355.9 | 558.8 → 336.5 | 561.2 → 267.1 | 569.0 → 209.7 | 5.4 → -53.8 |
| dagger | Banda | 539.2 → 184.0 | -355.7 | 544.7 → 271.8 | 540.3 → 242.9 | 547.9 → 184.1 | -16.8 → -58.7 |
| dagger | Banda + Elide | 539.2 → 209.7 | -330.2 | 544.7 → 330.7 | 540.3 → 289.8 | 547.9 → 208.4 | -16.8 → -80.8 |
| flogger-checks | Banda | 531.8 → 183.1 | -348.2 | 572.6 → 269.6 | 568.6 → 236.5 | 578.1 → 182.1 | -41.1 → -53.5 |
| flogger-checks | Banda + Elide | 531.8 → 205.6 | -326.1 | 572.6 → 325.4 | 568.6 → 284.3 | 578.1 → 204.1 | -41.1 → -78.7 |
| brotli | Banda | 379.4 → 154.9 | -224.4 | 382.9 → 216.3 | 376.6 → 167.7 | 379.4 → 152.4 | 5.3 → -12.8 |
| snappy | Banda | 406.7 → 155.1 | -252.0 | 394.8 → 214.1 | 401.4 → 167.4 | 406.5 → 153.1 | 5.2 → -12.3 |
| re2 | Banda | 432.5 → 159.3 | -273.3 | 433.5 → 224.4 | 427.3 → 222.7 | 432.4 → 159.1 | 5.2 → -63.4 |
| abseil-cpp | Banda | 462.5 → 171.1 | -290.8 | 481.7 → 270.9 | 478.5 → 212.5 | 483.4 → 169.6 | -11.4 → -41.4 |

Before GC and At return bracket the untimed `bazel info` request. RSS change after GC is the median of settled minus pre-request RSS for each server. Negative values mean less resident memory. This includes idle work and page release and does not measure the size of discarded objects.

### Targets ahead of the control

Each count uses the paired median for one target and phase. Ties do not count. Check the ranges below for variation between rounds.

| Candidate | Phase | Faster | Lower peak RSS | Both |
|---|---|---:|---:|---:|
| Banda | cold | 10/10 | 10/10 | 10/10 |
| Banda | warm | 10/10 | 10/10 | 10/10 |
| Banda | hot | 10/10 | 10/10 | 10/10 |
| Banda + Elide | cold | 6/6 | 6/6 | 6/6 |
| Banda + Elide | warm | 5/6 | 6/6 | 5/6 |
| Banda + Elide | hot | 6/6 | 6/6 | 6/6 |

### guice · `//core/src/com/google/inject:inject`

[google/guice @ c818bde03b](https://github.com/google/guice/tree/c818bde03b14b803871777a3b176db3ac2c6184e) · edit `Guice.java`

Banda · 473 classes · matching class bytes

Banda + Elide · 473 classes · matching class bytes · routes elide / elide

| Candidate | Phase | Time (ms) | Speedup | Peak RSS | Δ RSS | Δ time vs prior | Δ RSS vs prior |
|---|---|---:|---:|---:|---:|---:|---:|
| Banda | cold | 10333.8 → 8370.9 | 1.24× [1.21–1.24] | 519 → 267 | -253 | +2.0% | -33.1% |
| Banda | warm | 1416.5 → 1322.1 | 1.07× [1.06–1.09] | 563 → 242 | -322 | +1.7% | +0.1% |
| Banda | hot | 94.8 → 28.4 | 3.42× [1.47–3.59] | 581 → 209 | -321 | +1.9% | -19.0% |
| Banda + Elide | cold | 10333.8 → 8793.7 | 1.17× [1.03–1.19] | 519 → 328 | -191 | +2.2% | -24.6% |
| Banda + Elide | warm | 1416.5 → 724.6 | 1.97× [1.90–2.05] | 563 → 284 | -272 | +2.7% | +0.4% |
| Banda + Elide | hot | 94.8 → 75.9 | 1.19× [1.15–1.38] | 581 → 315 | -259 | +190.1% | +2.3% |

### flogger · `//google:flogger`

[google/flogger @ 1861ca553a](https://github.com/google/flogger/tree/1861ca553a7e4a595143f6daf93eb906771ad20c) · edit `GoogleLogger.java`

Banda · 8 classes · matching class bytes

Banda + Elide · 8 classes · matching class bytes · routes elide / elide

| Candidate | Phase | Time (ms) | Speedup | Peak RSS | Δ RSS | Δ time vs prior | Δ RSS vs prior |
|---|---|---:|---:|---:|---:|---:|---:|
| Banda | cold | 9388.3 → 7440.4 | 1.26× [1.24–1.29] | 586 → 282 | -305 | +3.3% | -31.0% |
| Banda | warm | 288.4 → 184.3 | 1.56× [1.49–1.64] | 608 → 249 | -350 | +7.7% | -0.0% |
| Banda | hot | 111.5 → 72.1 | 1.55× [1.35–1.90] | 602 → 281 | -321 | +123.4% | +1.7% |
| Banda + Elide | cold | 9388.3 → 8569.6 | 1.10× [1.09–1.11] | 586 → 346 | -242 | +0.2% | -21.5% |
| Banda + Elide | warm | 288.4 → 131.9 | 2.06× [0.45–2.19] | 608 → 283 | -329 | +3.7% | +0.5% |
| Banda + Elide | hot | 111.5 → 38.5 | 2.57× [1.24–3.77] | 602 → 312 | -293 | +59.9% | +2.7% |

### trufflecel · `//:trufflecel`

[elide-dev/trufflecel @ a40ead8204](https://github.com/elide-dev/trufflecel/tree/a40ead8204c7b8643097d007c91174b165dbb1c5) · edit `Parser.java`

Banda · 193 classes · matching class bytes

Banda + Elide · 193 classes · matching class bytes · routes elide / elide

| Candidate | Phase | Time (ms) | Speedup | Peak RSS | Δ RSS | Δ time vs prior | Δ RSS vs prior |
|---|---|---:|---:|---:|---:|---:|---:|
| Banda | cold | 12461.5 → 10514.0 | 1.18× [1.16–1.23] | 535 → 307 | -228 | +2.8% | -26.7% |
| Banda | warm | 1221.0 → 1190.1 | 1.03× [1.00–1.11] | 555 → 251 | -306 | +7.5% | +1.7% |
| Banda | hot | 102.6 → 35.2 | 3.00× [2.73–3.08] | 551 → 216 | -328 | +6.0% | -17.3% |
| Banda + Elide | cold | 12461.5 → 12087.7 | 1.03× [1.00–1.04] | 535 → 335 | -199 | +2.7% | -23.5% |
| Banda + Elide | warm | 1221.0 → 945.6 | 1.29× [1.24–1.35] | 555 → 249 | -306 | +2.8% | -0.4% |
| Banda + Elide | hot | 102.6 → 37.9 | 2.78× [1.14–2.84] | 551 → 277 | -274 | +20.1% | +0.1% |

### closure-compiler · `//:compiler_lib_no_runtime_libs`

[google/closure-compiler @ 0c5173d5f3](https://github.com/google/closure-compiler/tree/0c5173d5f3b7bbdb2213e8fb0cbd7fa19a43ed11) · edit `Compiler.java`

Banda · 2,172 classes · matching class bytes

Banda + Elide · 2,172 classes · matching class bytes · routes elide / elide

| Candidate | Phase | Time (ms) | Speedup | Peak RSS | Δ RSS | Δ time vs prior | Δ RSS vs prior |
|---|---|---:|---:|---:|---:|---:|---:|
| Banda | cold | 18279.9 → 16454.5 | 1.11× [1.09–1.14] | 524 → 303 | -221 | +1.8% | -28.0% |
| Banda | warm | 5649.4 → 5664.3 | 1.00× [0.99–1.01] | 542 → 258 | -285 | +1.8% | -0.5% |
| Banda | hot | 151.8 → 73.8 | 2.18× [1.81–2.27] | 559 → 246 | -313 | -9.8% | +0.1% |
| Banda + Elide | cold | 18279.9 → 18540.7 | 1.00× [0.92–1.05] | 524 → 336 | -181 | -0.3% | -25.4% |
| Banda + Elide | warm | 5649.4 → 6027.9 | 0.94× [0.92–0.97] | 542 → 290 | -255 | +3.8% | -0.1% |
| Banda + Elide | hot | 151.8 → 46.4 | 3.46× [3.19–4.38] | 559 → 268 | -292 | +17.8% | +2.2% |

### dagger · `//hilt-compiler/main/java/dagger/hilt/processor/internal/root/ir:ir`

[google/dagger @ 6d328d76a9](https://github.com/google/dagger/tree/6d328d76a9a01a08dd4b95ec75871b0f54a0596e) · edit `AggregatedRootIrValidator.kt`

Banda · 26 classes · matching class bytes

Banda + Elide · 26 classes · same names, different class bytes, matching public JVM signatures · routes elide / elide

| Candidate | Phase | Time (ms) | Speedup | Peak RSS | Δ RSS | Δ time vs prior | Δ RSS vs prior |
|---|---|---:|---:|---:|---:|---:|---:|
| Banda | cold | 10520.6 → 8637.1 | 1.22× [1.20–1.25] | 512 → 272 | -240 | +1.3% | -32.3% |
| Banda | warm | 1037.9 → 937.0 | 1.10× [1.09–1.14] | 542 → 223 | -318 | +3.6% | -0.1% |
| Banda | hot | 132.5 → 32.2 | 4.21× [3.16–4.43] | 545 → 242 | -303 | +26.5% | +1.1% |
| Banda + Elide | cold | 10520.6 → 7435.9 | 1.41× [1.14–1.46] | 512 → 331 | -182 | -5.3% | -25.4% |
| Banda + Elide | warm | 1037.9 → 332.5 | 3.11× [3.07–3.19] | 542 → 263 | -276 | +3.6% | +0.6% |
| Banda + Elide | hot | 132.5 → 21.7 | 5.95× [5.00–6.71] | 545 → 286 | -260 | -18.2% | +0.3% |

### flogger-checks · `//api:checks`

[google/flogger @ 1861ca553a](https://github.com/google/flogger/tree/1861ca553a7e4a595143f6daf93eb906771ad20c) · edit `Checks.java`

Banda · 1 class · matching class bytes

Banda + Elide · 1 class · matching class bytes · routes elide / elide

| Candidate | Phase | Time (ms) | Speedup | Peak RSS | Δ RSS | Δ time vs prior | Δ RSS vs prior |
|---|---|---:|---:|---:|---:|---:|---:|
| Banda | cold | 7671.1 → 5706.1 | 1.34× [1.34–1.35] | 535 → 270 | -269 | +1.9% | -32.7% |
| Banda | warm | 189.8 → 93.5 | 1.91× [1.85–2.08] | 569 → 218 | -350 | -2.1% | +0.7% |
| Banda | hot | 130.8 → 27.6 | 5.33× [3.00–5.52] | 573 → 236 | -341 | -0.7% | +0.9% |
| Banda + Elide | cold | 7671.1 → 7159.5 | 1.06× [1.06–1.08] | 535 → 325 | -210 | -1.9% | -24.4% |
| Banda + Elide | warm | 189.8 → 43.4 | 4.44× [4.25–4.62] | 569 → 259 | -309 | +7.9% | +0.9% |
| Banda + Elide | hot | 130.8 → 30.0 | 3.81× [3.79–4.36] | 573 → 284 | -288 | +25.8% | +1.7% |

### brotli · `//:brotlienc`

[google/brotli @ eb91887887](https://github.com/google/brotli/tree/eb91887887564007363be8e098a1809bae3967b0) · edit `encode.c`

Banda · 23 objects · matching object bytes

| Candidate | Phase | Time (ms) | Speedup | Peak RSS | Δ RSS | Δ time vs prior | Δ RSS vs prior |
|---|---|---:|---:|---:|---:|---:|---:|
| Banda | cold | 4912.4 → 3143.6 | 1.56× [1.53–1.56] | 359 → 216 | -142 | -0.7% | -38.6% |
| Banda | warm | 387.8 → 313.4 | 1.24× [1.23–1.26] | 378 → 189 | -191 | +0.9% | +3.1% |
| Banda | hot | 74.2 → 17.1 | 4.35× [3.83–5.97] | 383 → 167 | -210 | +9.1% | -0.3% |

### snappy · `//:snappy`

[google/snappy @ 9466064593](https://github.com/google/snappy/tree/946606459314e55d029c85f9a8c46f8809467f0f) · edit `snappy.cc`

Banda · 2 objects · matching object bytes

| Candidate | Phase | Time (ms) | Speedup | Peak RSS | Δ RSS | Δ time vs prior | Δ RSS vs prior |
|---|---|---:|---:|---:|---:|---:|---:|
| Banda | cold | 4369.8 → 2622.5 | 1.67× [1.62–1.68] | 372 → 214 | -158 | +2.4% | -37.7% |
| Banda | warm | 393.8 → 320.6 | 1.23× [1.17–2.35] | 395 → 177 | -218 | +2.9% | +3.7% |
| Banda | hot | 67.3 → 15.9 | 4.63× [4.07–5.08] | 393 → 167 | -227 | -2.7% | -5.2% |

### re2 · `//:re2`

[google/re2 @ f8d59480c6](https://github.com/google/re2/tree/f8d59480c652c6ced3de7de5a54f43769c6feb1a) · edit `re2.cc`

Banda · 22 objects · matching object bytes

| Candidate | Phase | Time (ms) | Speedup | Peak RSS | Δ RSS | Δ time vs prior | Δ RSS vs prior |
|---|---|---:|---:|---:|---:|---:|---:|
| Banda | cold | 14654.9 → 12697.2 | 1.14× [1.13–1.17] | 402 → 222 | -180 | +1.8% | -37.7% |
| Banda | warm | 715.8 → 622.6 | 1.14× [1.10–1.15] | 422 → 223 | -195 | +0.8% | -20.6% |
| Banda | hot | 93.0 → 15.4 | 6.08× [4.19–6.31] | 434 → 223 | -206 | +3.6% | -22.9% |

### abseil-cpp · `//absl/strings:strings`

[abseil/abseil-cpp @ c8713eceb8](https://github.com/abseil/abseil-cpp/tree/c8713eceb8a95713b52c067c735ef4dd8cdba460) · edit `str_cat.cc`

Banda · 14 objects · matching object bytes

| Candidate | Phase | Time (ms) | Speedup | Peak RSS | Δ RSS | Δ time vs prior | Δ RSS vs prior |
|---|---|---:|---:|---:|---:|---:|---:|
| Banda | cold | 7583.9 → 5522.3 | 1.38× [1.35–1.40] | 453 → 271 | -182 | -1.0% | -29.9% |
| Banda | warm | 446.2 → 359.3 | 1.25× [1.24–1.26] | 474 → 201 | -271 | +0.6% | -0.6% |
| Banda | hot | 74.7 → 14.9 | 5.01× [4.73–5.95] | 482 → 205 | -276 | -11.6% | -2.9% |
