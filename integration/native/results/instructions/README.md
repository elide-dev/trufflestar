# Banda Preview 7 instruction counts

The [launcher and evaluator comparison](launcher.md) covers client startup, TruffleCEL edits, range comprehensions and function calls. The [upstream builds](../upstream) include Java and Kotlin compilers in the measured process tree.

The [startup and provider profiles](profile-guided.md) cover static JNI, TruffleStar range storage, trace compression, SHA-256 and loopback TLS.

The [incremental build experiments](daemon.md) cover the subsequent worker default, allocation buffers, module cache and new CodSpeed cases. The comparisons below used the earlier worker limit of 200.

For the standalone TruffleStar evaluator, see the [integer and range profiles](standalone.md). The measurements here are end-to-end Banda commands on macOS ARM64. Each paired run alternates independent servers on matching unchanged builds, BUILD edits and module edits in a pinned TruffleCEL workspace. TruffleCEL was held out of PGO training.

## Elide .17 with TruffleData 0.30.0

**Banda retired 53% fewer instructions, used 48% less server RSS and took 42% less time** than stock Bazel 9.4.0 on this held-out target. It finished first in all [180 matched commands](stock17.json). The p95 elapsed time fell from 67.23 to 34.36 ms. These numbers describe a small action and repeated edits on one Apple M5 Max. They do not predict performance on other systems or full clean builds.

| Median, stock → Banda | Client instructions, M | Daemon instructions, M | Total instructions, M | Server RSS, MiB | Time, ms |
| --- | ---: | ---: | ---: | ---: | ---: |
| Unchanged | 163.52 → 80.46 | 398.16 → 194.06 | 561.34 → 274.33 | 445.53 → 232.98 | 41.92 → 24.91 |
| BUILD edit | 163.59 → 80.38 | 515.17 → 224.06 | 678.61 → 304.34 | 445.56 → 233.17 | 47.83 → 27.09 |
| Module edit | 163.54 → 80.45 | 538.78 → 223.28 | 702.64 → 303.70 | 446.84 → 233.68 | 46.69 → 27.32 |
| All | 163.53 → 80.42 | 484.60 → 221.69 | 647.95 → 302.28 | 446.16 → 233.16 | 46.17 → 26.76 |

Client and daemon counts are added for each command before computing percentiles. Total p95 was 1,565.32 → 708.27 million instructions. Mean daemon instructions per command, including work between calls, fell from 620.68 to 316.24 million. RSS is the peak observed for the daemon within each command, sampled at about 10 ms intervals. Short peaks can be missed.

### What did link reuse save?

We used identical binaries and changed only the setting that forces Bazel to replant symlinks. The [first run](links-a.json) and [reversed run](links-b.json) contained 360 pairs in total. The raw target check saved **45.84 million median daemon instructions** per command, a 17.2% reduction. The client stayed near 80.6 million. Median time fell 8.6%, p95 fell 11.1%, and reuse won 315 pairs. Median sampled RSS was 232.73 → 232.09 MiB.

| Forced recreation → reuse | Median daemon instructions, M | Median time, ms | p95 time, ms | Faster with reuse |
| --- | ---: | ---: | ---: | ---: |
| Unchanged | 239.81 → 194.07 | 27.50 → 25.45 | 34.33 → 30.09 | 106 / 120 |
| BUILD edit | 270.80 → 223.85 | 31.24 → 28.22 | 40.50 → 34.49 | 110 / 120 |
| Module edit | 267.80 → 222.40 | 29.87 → 27.58 | 38.30 → 33.91 | 99 / 120 |
| All | 267.20 → 221.36 | 29.81 → 27.25 | 37.89 → 33.68 | 315 / 360 |

The [filesystem check](../../check-symlinks) holds the original links open across an unchanged build, then checks a case change, dangling links, wrong targets, a misleading path containing `..`, non-link replacements, external repository cleanup, source edits and removed entries. See [how to disable reuse](../../README.md#workspace-symlinks).

### What changed with the dependencies?

The [previous image comparison](previous17.json) kept link reuse on for both images. The previous binary used the .16 server from `2733d58` with the [link patch](../../symlinks.patch) and TruffleData 0.29.0. The new one used .17, TruffleData 0.30.0 and fresh training. Across 180 pairs, median sampled RSS dropped **269.46 → 231.05 MiB**. Total instructions were 303.80 → 302.40 million. Median time rose 27.44 → 27.60 ms and p95 rose 33.53 → 34.31 ms. The new build won 82 pairs. This comparison supports a memory improvement. It cannot isolate a single dependency or establish a speedup.

### Smaller initial allocation buffers

We repeated the [32 vs 8 KiB comparison](tlab17-a.json) in [both orders](tlab17-b.json) on the same .17 image. Over 360 pairs the mean daemon count across the full window fell **12.2%**, from 314.91 to 276.42 million instructions per command. Median sampled RSS was 232.17 → 226.23 MiB. Median total instructions were 301.39 → 302.14 million, median elapsed time was 26.13 → 26.01 ms and p95 time was 32.59 → 32.64 ms. We kept the 32 KiB default pending broader throughput tests. To try 8 KiB use the startup flag in the [allocation buffer experiment](#how-much-work-occurs-between-commands).

### C++ on Elide .17

The [six-trial C++ run](cpp17.json) rotated three daemons through fresh output bases. We primed installation and dependency caches, disabled downloads for timed builds and checked the compiled program's output. Cold means a new daemon and a clean build. The unchanged build keeps the same daemon. This project overlaps PGO training.

| Median | Cold, ms | Cold daemon instructions, M | Cold RSS, MiB | Unchanged, ms | Unchanged daemon instructions, M | Unchanged RSS, MiB |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| Stock Bazel 9.4.0 | 5,803.56 | 62,833.79 | 513.79 | 65.55 | 1,782.04 | 425.73 |
| Banda, TruffleStar | 4,715.32 | 11,195.53 | 309.14 | 27.28 | 310.82 | 310.93 |
| Banda, built-in evaluator | 4,622.59 | 8,222.22 | 252.90 | 29.61 | 315.28 | 253.92 |

Banda with TruffleStar finished 19% sooner cold and 58% sooner unchanged than stock Bazel. Against the same native image with Bazel’s evaluator, TruffleStar used 2.97 billion more daemon instructions and 56 MiB more RSS cold. Its median cold time was 93 ms higher, with overlapping timing ranges. The [next investigation](../../../../LEDGER.md#perf-05-cold-builds) separates language initialization, module evaluation and compilation. Unchanged builds still used more RSS with TruffleStar, while median time was 2.33 ms lower. Build times include the compilers, which run outside the measured daemon.

```sh
tools/bench-build --release --native dist/banda-preview7-elide17 --runs 6 --require-metrics --json dist/cpp17.json
tools/report-bench dist/cpp17.json
```

## Option processing on Elide .16

**Banda retired 46% fewer instructions than stock Bazel 9.4.0** on the [held-out TruffleCEL comparison](stock-options.json). The 32 KiB initial buffer, two-arena Netty pool and [option processing changes](../../project-options.patch) were active. The Bemo experiment was off. Across 180 commands per side, median server RSS fell **39%** and median elapsed time fell **36%**. Banda finished first in 177 of 180 pairs. These are local macOS ARM64 results.

| Stock → Banda at `2733d58` | Client instructions, M | Daemon instructions, M | Total instructions, M | Server RSS, MiB | Wall, ms |
| --- | ---: | ---: | ---: | ---: | ---: |
| Unchanged | 163.66 → 80.63 | 391.43 → 241.15 | 554.89 → 322.01 | 444.23 → 269.84 | 42.88 → 28.30 |
| BUILD edit | 163.66 → 80.62 | 498.47 → 269.36 | 662.14 → 350.16 | 444.96 → 270.03 | 48.27 → 31.81 |
| Module edit | 163.71 → 80.64 | 563.00 → 267.56 | 726.27 → 348.92 | 446.18 → 270.35 | 49.18 → 30.86 |
| All | 163.68 → 80.63 | 478.74 → 266.75 | 642.12 → 347.57 | 445.52 → 269.98 | 47.52 → 30.39 |

The table reports medians. The combined p95 was 1,479 million instructions for stock and 755 million for Banda. The workload has one small action and repeated edits in a pinned workspace. It does not predict a full clean build of a large C++ project.

### Isolating option processing

The [CodSpeed foreground profile](https://app.codspeed.io/elide-dev/trufflestar/runs/6b3054341f0f16b60bc06013) led us to the project flag catalog. Bazel sorted all documented options and built their positive and negative names on every build, even with no active project. Banda now builds that catalog on demand. It also validates defaults without creating an intermediate list and a description per omitted option. [Eight offline cases](../../check-project-options) check active configs, bypasses and errors against stock.

[The first run](options-a.json) and [the reverse](options-b.json) compared the new build to the earlier memory-tuned image, with the same client, profile and GC settings. Over 240 pairs the median daemon retired **274.45 → 267.44 million** instructions. The client stayed near 80.6 million. The window mean including daemon work between calls fell from 370.90 to 364.62 million. Median wall time was essentially flat at 29.71 → 29.75 ms. The new build won 115 pairs. We kept the CPU reduction without claiming a latency improvement.

### C++ builds

The [six-trial C++ comparison](options-cpp.json) rotated four configurations with independent output bases. The project overlaps the PGO training workload. Each cold build starts a fresh daemon. The unchanged build reuses it. The table shows medians for the daemon. Time includes the client and any compiler work, while daemon instruction counts exclude both.

| Configuration | Cold, ms | Cold instructions, M | Cold RSS, MiB | Unchanged, ms | Unchanged instructions, M | Unchanged RSS, MiB |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| Stock Bazel 9.4.0 | 6,783.21 | 63,847.04 | 504.85 | 76.43 | 2,112.50 | 405.02 |
| Banda at `4ec4b7f` | 5,538.92 | 11,279.26 | 310.67 | 32.00 | 329.47 | 308.55 |
| Banda at `2733d58` | 5,460.20 | 11,214.41 | 312.16 | 32.53 | 322.80 | 312.99 |
| Same image with Bazel’s evaluator | 5,534.66 | 8,085.73 | 293.60 | 33.29 | 324.19 | 294.24 |

The option change saved 6.67 million daemon instructions on the unchanged build. Median wall time rose by 0.53 ms and RSS rose by 4.44 MiB. Unchanged builds ranged from 29.80 to 37.54 ms on the new image and 26.71 to 42.11 ms on the previous one. The built-in evaluator took fewer instructions on a cold start. The six timings overlap too much to choose an evaluator by latency.

```sh
tools/bench-build --release --native dist/banda-preview7-options --baseline-native dist/banda-preview7-rss --runs 6 --require-metrics --json dist/cpp.json
tools/report-bench dist/cpp.json
```

### What the profiles captured

We filtered the [first foreground recording](https://app.codspeed.io/elide-dev/trufflestar/runs/6b3054341f0f16b60bc06013) and [launcher follow-up](https://app.codspeed.io/elide-dev/trufflestar/runs/6b305576930494c4554f21df) to samples on `grpc-command` threads with a positive CPU delta. Both recordings include startup and edits. These are unweighted sample counts. A frame on the stack can overlap another row.

| Stack condition | First, 2,452 samples | Follow-up, 2,977 samples |
| --- | ---: | ---: |
| `getOptionsSortedByCategory` present | 33 | 46 |
| `asListOfEffectiveOptions` present | 34 | 39 |
| `symlink` leaf in `eagerlyPlantSymlinkForestSinglePackagePath` | 135 | 189 |
| `__unlink` leaf in the same method | 110 | 160 |

Deleting and recreating workspace links accounted for 10.0% and 11.7% of those samples. We used that observation to choose [what to change](../../symlinks.patch). Use the paired comparison on Elide .17 to isolate the effect on subsequent builds.

## Previous memory tuning

Banda spends most of its warm build instructions in the daemon. For the [memory change](../memory), the median daemon count dropped **46%** while the client count stayed near 81 million. The high end changed much less.

| Baseline → 32 KiB initial TLAB and small pool | Commands per side | Client median, M | Daemon median, M | Daemon p95, M | Total median, M |
| --- | ---: | ---: | ---: | ---: | ---: |
| [Previous Preview 7](../memory/paired.json) and [reversed order](../memory/reverse.json) | 360 | 81.42 → 81.26 | 520.80 → 279.37 | 686.38 → 673.65 | 603.1 → 361.1 |
| [Stock Bazel 9.4.0](../memory/stock-pair.json) | 180 | 163.5 → 80.5 | 510.5 → 273.5 | 1,364.5 → 675.7 | 674.08 → 353.97 |

These are retired instructions reported by Darwin `proc_pid_rusage` on one Apple M5 Max. The client and daemon have separate counters. Each total sums both processes **before** computing the median. Daemon counts include background work during that command. They exclude compilers and workers running in other processes. Avoid comparing these numbers directly to Linux perf counts.

The .16 buffer and Bemo experiments below ran on the same Mac during other builds. The option comparison above ran after the native builds finished. CPU and memory pressure varied considerably, including between the two orders. Use them to inspect work and correctness. For the earlier release timings see the [paired memory report](../memory). The .16 comparisons use Elide GraalVM EE 25.7.0-elide.16, Shenandoah with adaptive TLAB resizing, continuations, ThinLTO, Elide LLVM 2026.12.5 and the same C++ training profile. Each JSON file records the binary hashes. TruffleCEL was held out of training.

## How much work occurs between commands?

We compared the 32 KiB initial thread-local allocation buffer with 8 KiB on the **same binary**. Each trial alternated a pair of independent daemons through matching unchanged builds, BUILD edits and module edits. The second trial swapped the two settings. With a persistent process counter we can subtract the start of the first measured call from the end of the last. Dividing by the number of calls also counts work outside each individual RPC, including while the peer runs.

| Mean daemon instructions per command, M | Commands per setting | During commands | Between commands | Whole window |
| --- | ---: | ---: | ---: | ---: |
| [32 → 8 KiB](tlab8-a.json), [reverse](tlab8-b.json) | 240 | 374.63 → 336.22 | 6.33 → 7.01 | 380.96 → 343.23 |
| [32 → 8 KiB with GC logging](gc8-a.json), [reverse](gc8-b.json) | 180 | 380.13 → 350.19 | 12.88 → 8.24 | 393.01 → 358.43 |

**8 KiB saved 9.9% of mean daemon instructions** in the first comparison. Median daemon instructions changed by less than 1% and p95 rose slightly from 684.84 to 686.48 million. The smaller initial buffer is worth testing on larger projects. The default stays at 32 KiB pending throughput and platform checks.

A [repeat on the optimized image](options8-a.json) with the [order reversed](options8-b.json) used 60 cycles per order after compilation finished. Across 360 commands per setting, the window mean fell **10.6%**, from 365.19 to 326.38 million daemon instructions. Median latency was 33.82 → 33.23 ms, p95 was 43.16 → 43.18 ms and median RSS was 267.41 → 268.38 MiB. To try this setting without a rebuild, add `--host_jvm_args=-XX:TLABSize=8k` before the command name. Keep the same startup arguments when reusing or stopping that server.

### Collection events

![Every command above 450 million instructions overlapped a logged GC event. Smaller buffers reduced event frequency.](gc.svg)

The diagnostic pair added `-XX:+PrintGC`. Immediately before and after each command the harness marked the boundary in `server/jvm.out`. It counts a GC trigger, initial mark or final update written in that interval. A collection can span commands, and some events can occur outside the measured window.

| Initial TLAB | Commands with an event | Median daemon instructions with event, M | Without event, M | Commands above 450 M |
| --- | ---: | ---: | ---: | ---: |
| 32 KiB | 48 / 180 | 684.34 | 283.04 | 42 |
| 8 KiB | 32 / 180 | 686.35 | 285.00 | 29 |

All 71 commands above 450 million overlapped an event. The 450 million threshold was chosen after observing the distribution. The association does not assign every extra instruction to the collector. A separate brief sweep of worker counts lacked stable timings and gave no basis to override Shenandoah's thread selection.

## Bemo transport experiment

The [experimental image](../../README.md#experimental-bemo-transport) used [Bemo PR #124](https://github.com/elide-dev/bemo/pull/124) with its pinned Elide 2026.12.3 archive toolchain and the application's 2026.12.5 final link. The Myna descriptor exposed 98 functions. The archive contained 309 LLVM bitcode members and 450 native members. The signed revision has the same source tree as the one compiled for this test. PGO relevance was 99.58%.

Across [30 cycles](mi-a.json) and [30 with binary order reversed](mi-b.json), enabling both changes moved median total instructions from **363.41 to 363.50 million** over 180 commands per image. Median server RSS was 255.34 vs 254.05 MiB. Median wall time fell from 61.09 to 56.95 ms, but p95 went from 151.32 to 178.23 ms. These numbers do not establish a consistent advantage.

### Verified 2 MiB command responses

The stream tests used the same experimental binary for both sides. Each comparison had two orders, 20 timed calls per daemon in each order, plus four warmups. Every call returned exactly 2,097,408 expected bytes. The harness redirected stdout to a temporary file and checked the bytes after timing. Trace mode was on for both sides and includes the cost of allocation counters. The server receives a small query request, so the large response primarily exercises output buffers. The Rust header operation applies to **inbound** DATA.

| Enabled feature | Client median, M | Daemon median, M | Total median, M | Server RSS, MiB |
| --- | ---: | ---: | ---: | ---: |
| [mimalloc](rpc-mi-a.json), [reverse](rpc-mi-b.json) | 181.05 → 180.55 | 369.50 → 371.78 | 565.59 → 583.52 | 214.64 → 216.38 |
| [DATA header](rpc-data-a.json), [reverse](rpc-data-b.json) | 183.15 → 171.47 | 364.67 → 365.01 | 579.73 → 566.64 | 241.12 → 250.16 |
| [Both](rpc-combo-a.json), [reverse](rpc-combo-b.json) | 187.90 → 176.92 | 368.68 → 369.32 | 580.16 → 571.20 | 214.24 → 222.31 |

Each mimalloc 3.7.2 daemon requested about 53 MB over its lifetime, including setup and warmups. Peak live requests were about 33 KB and **all four returned to zero** after shutdown. Allocator retention and metadata are outside these counters. There is no clear reduction in daemon instructions. Keep both features optional.

### TLS scope

The [JVM pilot](tls-pilot.json) used Bemo 0.7.0, JDK and tcnative/BoringSSL with a common JSSE peer. A temporary copy of [Bemo's driver](https://github.com/elide-dev/bemo/blob/v0.7.0/benchmarks/java/TlsRecordBenchmark.java) allowed the JDK provider and used a 64 KiB output buffer for every provider. It measured two samples of 1,000 server-side response encryptions per size after 500 warmups. The peer decrypted and verified the data outside the timer. The two JDK samples at 1 KiB differed by almost 20×. The test excludes handshake, network and outbound gRPC client costs. See [TLS-01](../../../../LEDGER.md#tls-01-outbound-grpc) for the remaining work.

## Reproduce

### Current build

Build at `bc883d4` using [EE, PGO, ThinLTO and release files](../../README.md#optimized-build). Save the binary as `dist/banda-preview7-elide17`. The measurements used [Elide GraalVM .17](https://github.com/elide-dev/graal/releases/tag/gvm-elide-25.7.0-elide.17), TruffleData 0.30.0 and its Myna cells, Bemo 0.7.0 and Elide LLVM 2026.12.5. We rebuilt the server against a new 40,032,308-byte C++ profile, keeping the optimized client from the preceding build. The builder reported 15.67% applicability and 99.59% relevance. The initial TLAB was 32 KiB and the experimental allocator and DATA decoder were off.

Use the [pinned TruffleCEL archive](../../../../tools/codspeed#trufflecel-edits-and-server-profiles). Leave Bazelisk or stock Bazel 9.4.0 on the search path. The harness checks output and evaluator selection before the measurements, then checks the generated bytes after every sample.

```sh
b=dist/banda-preview7-elide17
measure_trufflecel() {
  tools/bench-build --native "$b" --held-out dist/heldout.tar.gz --paired --require-metrics --runs 60 "$@"
}
measure_trufflecel --json dist/stock17.json
measure_trufflecel --baseline-native "$b" --replant-symlinks baseline --json dist/links-a.json
measure_trufflecel --baseline-native "$b" --replant-symlinks native --json dist/links-b.json
tools/report-bench --paired dist/stock17.json
tools/report-bench --paired dist/links-a.json --reverse dist/links-b.json
```

For the TLAB repeat, replace the two `--replant-symlinks` arguments and their values with `--native-tlab-kib 8` and `--baseline-tlab-kib 8`, respectively. Use fresh filenames.

### Earlier builds

Use the [held-out archive](../../../../tools/codspeed#trufflecel-edits-and-server-profiles) and the [build instructions](../../README.md#optimized-build). Here `base` is the 32 KiB two-arena build at `4ec4b7f`. Use the same binary for the TLAB pair. Add `--trace-gc` to both build commands and choose new paths for the diagnostic pair.

```sh
p=dist/heldout.tar.gz
base=dist/banda-preview7-rss
tools/bench-build --held-out "$p" --paired --native "$base" --baseline-native "$base" --native-tlab-kib 8 --runs 40 --json dist/a.json
tools/bench-build --held-out "$p" --paired --native "$base" --baseline-native "$base" --baseline-tlab-kib 8 --runs 40 --json dist/b.json
tools/report-bench --paired dist/a.json --reverse dist/b.json
```

For the repeat on the optimized image, use `2733d58` on both sides and 60 cycles per order. For the stock comparison use `--native` with the image from `2733d58`, omit the native baseline and TLAB overrides, and run 60 cycles. For option processing compare that image with `4ec4b7f` over 40 cycles in each order. Omit the TLAB overrides.

For the GC and Bemo comparisons set `--runs 30`. For Bemo omit the TLAB override, compare the two binaries, then reverse `--native` and `--baseline-native`. For the stream experiments use [the documented commands](../../README.md#experimental-bemo-transport). To enable both features only on the candidate, use `--no-mimalloc baseline --no-native-data baseline`. Repeat with `--reverse` and a fresh output path.
