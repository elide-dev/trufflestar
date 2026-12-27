# Upstream builds on Apple silicon

## Current source build

On December 27, the M5 Max source candidate used **183.9 MiB of post-GC RSS** versus 472.7 MiB for Bazel 9.4.0 across target medians. [The second run](post-gc-m5.md) added a verified collection after the last timed build. Peak RSS was 502.6 versus 749.3 MiB. The candidate was faster in 29 of 30 comparisons and used less memory on every target. The [raw samples](post-gc-m5.json) include the two GC counters, RSS before the request, immediately on return and 12 seconds later.

The [first run](candidate-m5.md) used the same ten Java, Kotlin, C and C++ targets and binaries. All 30 time and phase peak RSS medians favored Banda. In the [raw observations](candidate-m5.json), Banda won both measures in 85 of 90 pairs. See the [Mac and Linux CI results](https://github.com/elide-dev/banda/tree/main/benchmarks/preview-7/ci) for the published Preview 7 binaries.

## Profiling the Bazel client and server

These comparisons use the same upstream Java and Kotlin compilers on both sides. The [suite](../../../../tools/upstream) creates a fresh output base and server per trial. The cold phase follows a dependency fetch. The warm phase recompiles one edited source. The hot phase repeats the build with no further changes. CodSpeed profiling is on throughout. The harness records the versions of the optional Elide compiler overlay even when only the `stock` and `banda` lanes run.

### Earlier six-target comparison

The [Banda build at `322b847`](symlink-workers.md) ([raw observations](symlink-workers.json)) completed 17 of 18 phases faster than stock Bazel 9.4.0. The median of the six stock-to-Banda time ratios was **1.22× cold, 1.18× after an edit and 2.35× unchanged**. The class bytes in all six requested JARs matched. These are single observations per phase on one Apple M5 Max.

| Stock → Banda | Cold, s | Edit, ms | Unchanged, ms | Change in hot tree RSS, MiB |
| --- | ---: | ---: | ---: | ---: |
| Dagger | 9.73 → 7.38 | 674 → 599 | 93 → 39 | −100 |
| Flogger | 8.23 → 6.61 | 225 → 142 | 96 → 53 | −44 |
| Guice | 8.88 → 7.49 | 1,133 → 916 | 94 → 40 | −82 |
| TruffleCEL | 11.02 → 9.68 | 952 → 864 | 129 → 39 | +156 |
| Closure Compiler | 15.00 → 14.42 | 4,546 → 5,325 | 133 → 47 | −178 |
| Flogger Checks | 6.94 → 5.08 | 153 → 90 | 92 → 40 | −164 |

Peak process-tree RSS was lower in 14 of 18 phases. TruffleCEL used more in all three phases. Its unchanged build recorded 26 MiB more server RSS and 128 MiB more Javac worker memory. The Closure Compiler edit was slower. Its reported critical path grew from 4.420 to 5.241 seconds while analysis fell from 6 to 1 ms.

### Repeating Closure Compiler

We ran [two more pairs](closure-repeat.md) ([raw observations](closure-repeat.json)) with the same executable and rotated which lane ran first. Each pair matched all 2,172 classes. Combining these with the six-target run gives the following results.

| Phase | Stock median | Banda median | Banda finished first |
| --- | ---: | ---: | ---: |
| Cold | 15.37 s | 15.54 s | 1 / 3 |
| Edit | 4.64 s | 4.58 s | 2 / 3 |
| Unchanged | 107 ms | 47 ms | 3 / 3 |

The [Javac action](closure-javac.json) for `//:compiler_lib_no_runtime_libs` took longer on every cold Banda build. Stock recorded 5.04, 5.23 and 5.36 seconds. Banda recorded 6.01, 7.31 and 7.62 seconds. The edit difference changed sign across trials. The events locate the largest cold cost in the target compilation, but do not explain why the same compiler took longer. Treat the cold and edited results as mixed.

To reproduce the additional pairs, use the command below with only `--project closure-compiler`, set `--rounds 2` and choose a fresh output directory. To inspect target compilation time in each trial, subtract the `startTime` from the `endTime` of the matching `Javac` action in `local/<case>/cold.bep` or `warm.bep`.

### Why limit symlink workers?

The profiles showed Bazel creating a fixed pool of up to 200 threads on each build to populate the execution root. For all six unchanged builds together, CodSpeed observed 1,182 of these workers among 1,415 server threads starting during the commands. [The new pool](../../symlink_threads.patch) uses the smaller of eight and the running server's processor count. The [worker test](../../SymlinkThreadsTest.java) checks actual thread reuse and shutdown.

The [second set of profiles](symlink-threads.json) recorded 48 symlink workers among 288 new server threads across the same six unchanged builds. We counted `bazel-server` threads with names ending in ` planter <number>` registered during each client interval. Sampling can miss short-lived threads. The two runs used the same client, PGO training profile, project order, compiler routing and build parameters. The second image also included the standalone call changes. In the second run all six unchanged builds improved over the first Banda run, by a median of 5.1 ms. Cold and edited results varied. These two rounds cannot isolate an RSS effect from the pool alone.

### Before limiting symlink workers

In the [first round](launcher.md) ([raw observations](launcher.json)), Banda was faster than stock Bazel 9.4.0 on all six targets in all three phases. The median of the six speedups was 1.23× cold, 1.10× after an edit and 2.05× unchanged. Every requested JAR had identical class bytes. Each time represents a single build, so small gaps such as Closure Compiler's 1.04× edit need repetition.

Peak process-tree RSS was lower in 11 of 18 comparisons. On Flogger's unchanged build, the server used 86 MiB more and Javac reported 51 MiB more. On Closure Compiler the server used 13 MiB less but Javac reported 403 MiB more. The tree's measured peak increased by 390 MiB. Worker reports and sampled peaks refer to different instants and need not add up.

The harness recorded checkout `d2a3fa0`. We built the Banda binary at `22080f8`, before the standalone evaluator's direct return change. The executable hash in the JSON identifies the measured artifact.

### Reproduce

Use the [pinned JDK and CodSpeed runner](../../../../tools/upstream#run-locally). Keep the project order fixed so the same lane runs first for a given project.

```sh
tools/upstream/bench --stock dist/bazel --banda dist/bazel-native \
  --jdk "$JAVA_HOME" --jobs 4 --rounds 1 --candidate banda \
  --project dagger --project flogger --project guice \
  --project trufflecel --project closure-compiler --project flogger-checks \
  --output dist/upstream-launcher
```

To compare builds, use a new output directory and add `--previous dist/upstream-launcher/results.json`. For a longer comparison, use the same number of rounds in both runs.

## Native worker tuning

The worker comparisons hold Banda Preview 7, Elide 1.7.0-rc.3, rules_elide `b597d600`, OpenJDK 25.0.2+10 and four Bazel jobs fixed. Both sides use resident compilers. The [tuned settings](../../../../tools/upstream#compare-native-workers) cap the resident pool and heaps, adjust JIT compilation, enable javac's classpath cache and use a verified protobuf runtime to build the compiler tools. These results measure that combination. Each pair must match the dispatch counts in each phase and every class byte in the requested JAR.

### One installed release

In [three paired rounds](workers.md) ([JSON](workers.json)) on Apple M5 Max, the tuned settings reduced cold time in all six pairs and reduced the process tree's hot RSS. Each trial built from a new output base with a fresh server. The [reproduction command](../../../../tools/upstream#compare-native-workers) uses one verified installation across all trials.

| Target | Cold | Edit | Unchanged | Median paired cold speedup | Median paired hot tree change |
| --- | ---: | ---: | ---: | ---: | ---: |
| Dagger Hilt IR | 9.64 → 7.00 s | 333 → 377 ms | 46 → 60 ms | 1.39× | −605 MiB |
| Flogger | 9.04 → 7.36 s | 203 → 200 ms | 69 → 55 ms | 1.21× | −375 MiB |

The time columns are separate medians. The biggest tradeoffs were Dagger's slower unchanged builds in all three trials and Flogger's higher cold peak tree RSS (+162 MiB paired median). Dagger's KotlinCompile action took 220, 241 and 263 ms with default workers and 212, 245 and 398 ms with tuning, from the warm build events. The median action cost rose by 4 ms while the end-to-end median rose by 44 ms. Flogger's warm javac dispatch took 99, 107 and 99 ms by default and 89, 97 and 104 ms with tuning. Both targets' edit speedups crossed 1×. These samples support a cold-start and retained-memory improvement. They do not establish a consistent edit speedup.

### Fresh installation per trial

The [six-target run](workers-fresh.md) ([JSON](workers-fresh.json)) used a separate extraction during each batch fetch. This was one exploratory round on the working tree based on `aed0875`. The JSON records the measurement file hashes. The final harness also records JavaBuilder timings, checks routing per phase and blocks a Kotlin one-shot retry. We rechecked the saved build events against the route and class requirements.

| Target | Cold actions | Cold time | Edit time | Hot tree RSS, MiB |
| --- | ---: | ---: | ---: | ---: |
| Dagger Hilt IR | 72 → 44 | 14.46 → 12.98 s | 333 → 427 ms | 2,541 → 2,227 |
| Flogger | 95 → 66 | 13.71 → 13.01 s | 161 → 183 ms | 2,447 → 2,129 |
| Flogger Checks | 67 → 38 | 13.21 → 10.74 s | 63 → 59 ms | 2,109 → 1,748 |
| TruffleCEL | 108 → 78 | 21.14 → 17.79 s | 942 → 967 ms | 3,155 → 2,633 |
| Guice | 99 → 70 | 16.52 → 14.28 s | 1,026 → 1,006 ms | 3,814 → 2,605 |
| Closure Compiler | 172 → 143 | 21.91 → 20.19 s | 6,140 → 4,755 ms | 4,679 → 3,496 |

Elide compiled the requested Dagger and Flogger targets. TruffleCEL, Guice and Closure used stock JavaBuilder for the requested target and Elide for other actions. Closure still built its application protobuf libraries from source. Only the compiler protocol actions used the published runtime. The hot tree was smaller across all six cases. The cold peak rose by 105 MiB on Flogger and 75 MiB on TruffleCEL.

The installation policy matters on this Mac. For example, the first Dagger build's `ElideKotlinc` action for `@rules_elide//elide/private/worker:lib` took 5.24 s with a newly extracted release and 0.20 s with an installed one, both with default workers. Those durations come from the action start and end events. The installed run probes Elide, the JVM tools and the Java launcher before starting CodSpeed. Neither run reuses a build server or class outputs between trials.

### Comparing with stock

In a [separate single round](installed-vs-stock.md) ([JSON](installed-vs-stock.json)), Banda with tuned Elide completed the Dagger cold build in 7.04 s versus stock Bazel's 11.45 s. Flogger took 7.11 s versus 8.13 s. Both edits were also faster. The tuned tree still used 623 MiB more than stock on the unchanged Dagger build and 722 MiB more on Flogger. Repeat the comparison before treating these differences as durable. Use the worker command with `--stock dist/bazel --candidate elide` in place of `--compare-workers` and `--rounds 1` to repeat this check.

The two Kotlin rules versions previously used different defaults for converting a lambda to a Java interface. Explicit class-based conversions now give both compilers 26 Dagger classes with identical names and public JVM signatures. The class bytes still differ between compilers. Flogger's eight classes match byte for byte.

## Original pilot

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

### What to investigate

* **Retained workers.** On the unchanged Closure build, the server alone peaked at 510 MiB for Banda and 670 MiB with Elide. The trees peaked at 1,924 and 3,261 MiB respectively. Bazel's build events reported one live Javac worker with Banda, and two Javac workers plus an ElideKotlinc worker with Elide. Worker snapshots are diagnostic and need not coincide with the sampled peak.
* **Compiler routing.** Closure, Guice and TruffleCEL routed their main actions to stock JavaBuilder for native header handling. Closure's Elide run compiled four generated protobuf actions via Elide. Check the router before attributing changes in whole-build time to compiler speed.
* **Setup cost.** The one-class Flogger control executed 18 cold actions with stock tools and 67 with the combined stack. That stack reduced the edit from 182 to 88 ms but kept the hot tree at 2,119 MiB, compared with 1,022 MiB for stock. On a separate clean rerun, the combined cold build took 13.56 s. Repeat the cold comparison before estimating a break-even point.

### Dagger with the order rotated

The 372 ms unchanged stock build in the pilot looked unusual. We repeated Dagger for [three independent rounds](dagger.md), giving each configuration the first slot once. Stock took 92–101 ms on unchanged builds. The paired median speedup for Banda was **1.71×**, well below the pilot's 7.38×. Use the [repeated observations](dagger.json) for this target.

| Configuration | Cold | Edit | Unchanged | Peak tree MiB on edit |
| --- | ---: | ---: | ---: | ---: |
| Stock | 9.57 s | 782 ms | 94 ms | 1,673 |
| Banda | 8.08 s | 802 ms | 55 ms | 1,501 |
| Banda + Elide | 13.44 s | 364 ms | 82 ms | 2,987 |

These are separate medians. Elide's edit speedup over stock was 1.66–2.84× across the three pairs. Its cold build was slower in every round. With the stock compiler, Banda used less tree RSS in all nine phase comparisons. Cold and edit times went in both directions.

### Pilot scope

This development pilot used the [Preview 7 executable built with Elide 25.7.0-elide.17](../memory/idle.json) and the source revision recorded in the JSON. Java trials reused the verified extracted Elide release during dependency setup. Dagger ran through the CLI with automatic fetching. The pilot records the order of completed trials and excludes failed setup attempts. The two Flogger targets share a repository. Their results should not be weighted as two independent projects.

The Java outputs had identical class bytes across all configurations. Dagger produced 26 stock classes and 25 Elide classes with matching public JVM signatures after excluding the single verified synthetic adapter. The checks cover the selected JARs, without running upstream test suites.

See the [reproduction guide](../../../../tools/upstream) for the rotating three-round protocol, definitions of cold, warm and hot, URI and checksum pins, and the Linux AMD64 and macOS ARM64 CI jobs. This directory contains local macOS measurements only.
