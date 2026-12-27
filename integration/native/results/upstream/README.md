# Upstream builds on Apple silicon

The [phase-by-phase report](summary.md) and [raw observations](results.json) cover six targets on an Apple M5 Max. The first pass used one round per target with four jobs and CodSpeed profiling. It identifies where to investigate. Individual ratios are too sensitive to background activity and worker startup to use as release thresholds.

**Banda with the stock compiler completed every cold build and unchanged rebuild faster in this pass.** Edits were mixed. Guice took 1,972 ms after an edit, up from 1,403 ms. Closure Compiler took 5,063 ms, close to stock at 5,007 ms. Adding Elide increased cold process-tree RSS on all six targets.

| Target | Stock cold | Banda cold | Banda + Elide cold | Cold tree MiB, stock / Banda / with Elide | Requested compiler in Elide run |
| --- | ---: | ---: | ---: | ---: | --- |
| Flogger Checks | 7.24 s | 5.43 s | 8.64 s | 2,103 / 1,993 / 2,909 | Elide |
| Flogger | 9.26 s | 6.84 s | 9.92 s | 2,198 / 2,250 / 3,318 | Elide |
| Dagger Hilt IR | 9.35 s | 7.95 s | 14.48 s | 1,597 / 1,381 / 2,174 | Elide Kotlin |
| TruffleCEL | 13.00 s | 9.62 s | 17.92 s | 2,124 / 2,128 / 2,843 | Stock fallback |
| Guice | 10.34 s | 10.13 s | 11.56 s | 2,089 / 1,960 / 3,362 | Stock fallback |
| Closure Compiler | 20.54 s | 17.14 s | 16.22 s | 2,126 / 2,038 / 4,274 | Stock fallback |

## What to investigate

* **Retained workers.** On the unchanged Closure build, the server alone peaked at 510 MiB for Banda and 670 MiB with Elide. The trees peaked at 1,924 and 3,261 MiB respectively. Bazel's build events reported one live Javac worker with Banda, and two Javac workers plus an ElideKotlinc worker with Elide. Worker snapshots are diagnostic and need not coincide with the sampled peak.
* **Compiler routing.** Closure, Guice and TruffleCEL routed their main actions to stock JavaBuilder for native header handling. Closure's Elide run compiled four generated protobuf actions via Elide. Check the router before attributing changes in whole-build time to compiler speed.
* **Setup cost.** The one-class Flogger control executed 18 cold actions with stock tools and 67 with the combined stack. That stack reduced the edit from 182 to 88 ms but kept the hot tree at 2,119 MiB, compared with 1,022 MiB for stock. On a separate clean rerun, the combined cold build took 13.56 s. Repeat the cold comparison before estimating a break-even point.

## Dagger with the order rotated

The 372 ms unchanged stock build in the pilot looked unusual. We repeated Dagger for [three independent rounds](dagger.md), giving each configuration the first slot once. Stock took 92–101 ms on unchanged builds. The paired median speedup for Banda was **1.71×**, well below the pilot's 7.38×. Use the [repeated observations](dagger.json) for this target.

| Configuration | Cold | Edit | Unchanged | Peak tree MiB on edit |
| --- | ---: | ---: | ---: | ---: |
| Stock | 9.57 s | 782 ms | 94 ms | 1,673 |
| Banda | 8.08 s | 802 ms | 55 ms | 1,501 |
| Banda + Elide | 13.44 s | 364 ms | 82 ms | 2,987 |

These are separate medians. Elide's edit speedup over stock was 1.66–2.84× across the three pairs. Its cold build was slower in every round. With the stock compiler, Banda used less tree RSS in all nine phase comparisons. Cold and edit times went in both directions.

## Scope

This development pilot used the [Preview 7 executable built with Elide 25.7.0-elide.17](../memory/idle.json) and the source revision recorded in the JSON. Java trials reused the verified extracted Elide release during dependency setup. Dagger ran through the CLI with automatic fetching. The pilot records the order of completed trials and excludes failed setup attempts. The two Flogger targets share a repository. Their results should not be weighted as two independent projects.

The Java outputs had identical class bytes across all configurations. Dagger produced 26 stock classes and 25 Elide classes with matching public JVM signatures after excluding the single verified synthetic adapter. The checks cover the selected JARs, without running upstream test suites.

See the [reproduction guide](../../../../tools/upstream) for the rotating three-round protocol, definitions of cold, warm and hot, URI and checksum pins, and the Linux AMD64 and macOS ARM64 CI jobs. This directory contains local macOS measurements only.
