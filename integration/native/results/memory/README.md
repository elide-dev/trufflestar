# Banda daemon memory

## Linux after Preview 7

On the Linux benchmark runner, the [source build at `8ae6747`](https://github.com/elide-dev/trufflestar/actions/runs/52146453273/job/161253958202) used less server memory than stock Bazel on the small C++ fixture. The [nine trials per configuration](candidate-linux.json) ran on an AMD Ryzen Threadripper PRO 9965WX. This fixture was used for PGO training. The [ten-target study on a development Mac](../upstream/candidate-m5.md) uses separate upstream projects.

| Build | Bazel 9.4.0 | Candidate | Stock RSS | Candidate RSS | Stock instructions | Candidate instructions |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| First | 1,927.03 ms | 456.98 ms | 346.26 MiB | 328.02 MiB | 41,691 M | 4,127 M |
| Unchanged | 83.81 ms | 13.24 ms | 366.51 MiB | 328.38 MiB | 2,040 M | 93 M |

Times are client-to-exit medians. RSS and user instructions are medians for the Bazel server alone. Linux counts instructions from counter attachment. The candidate's nine unchanged builds took 11.94–17.60 ms. The control with the built-in evaluator had a 1,066 ms outlier. The candidate keeps Preview 7's version label but has a different digest and a [later first tier](../../README.md#daemon-memory).

## Preview 7 development on macOS

**Median server RSS fell from 597 to 268 MiB** on a held-out TruffleCEL target. The tuned daemon stayed below 276 MiB across two runs of 60 edit cycles each. Median client-to-exit time fell from 39.4 to 38.0 ms. These are local macOS ARM64 development builds. For the published binaries, see [Preview 7 on the Mac and Linux CI runners](https://github.com/elide-dev/banda/tree/main/benchmarks/preview-7/ci).

![The previous server grew from about 300 to 700 MiB in both runs. The tuned server settled near 270 MiB.](rss.svg)

Each point is the largest sampled server RSS in a cycle of three commands. The table below uses the individual commands. [Run A](paired.json) started with the tuned build and [run B](reverse.json) with the previous build. Both alternated which daemon went first on each cycle. The comparison includes all 360 commands per binary.

## Memory after an idle period

**Keep Bazel’s idle tasks enabled.** In [eight local pairs](idle.json), leaving the server idle for 12 seconds saved a median **70.57 MiB of RSS** at a cost of **375.24 million extra daemon instructions** during the pause. The next module edit took a median **0.82 ms longer** and retired **25.67 million more daemon instructions**. The two slowest pairs had first-edit differences of 31.84 and 19.67 ms. Eight pairs cannot establish a tail latency estimate.

| Median | Idle tasks on | Idle tasks off | Paired difference, on minus off |
| --- | ---: | ---: | ---: |
| RSS before pause, MiB | 205.95 | 206.55 | −1.95 |
| RSS after pause, MiB | 135.98 | 205.93 | −70.57 |
| Idle instructions, millions | 407.57 | 31.32 | +375.24 |
| Next edit, ms | 38.26 | 37.34 | +0.82 |
| Next edit instructions, millions | 196.03 | 170.22 | +25.67 |
| Physical footprint before pause, MiB¹ | 128.56 | 129.21 | −0.66 |
| Physical footprint after pause, MiB¹ | 59.06 | 129.20 | −70.86 |
| Physical footprint after both edits, MiB¹ | 69.33 | 129.23 | −60.54 |

¹ The first four pairs recorded RSS and instructions. In the first two, even the disabled daemon’s RSS fell below 81 MiB. We kept those pairs and repeated four with [Darwin’s physical footprint](https://github.com/apple-oss-distributions/xnu/blob/main/osfmk/kern/task.c), which accounts for compressed private memory. The enabled server had a smaller physical footprint after every pause in the repeat. Each paired difference is the median of the individual differences.

The [idle harness](../../../../tools/codspeed/README.md#idle-memory-and-the-next-edit) used a single macOS ARM64 Preview 7 binary with Shenandoah, static JNI, the pinned Bemo preview and mimalloc. Each pair starts separate daemons with the same TruffleCEL inputs. Each set of four alternates order and reuses its two output bases. The profiler times one validated module edit per daemon after the pause. The driver samples each daemon’s instruction counter around that command. It checks that the same PID serves the edits and that only the enabled side logs an idle collection within the window. Bazel can flush the record during the next command, so the driver uses the logged UTC event time. An earlier attempt that checked for the record before the next command stopped before sampling.

Bazel’s [idle task](https://github.com/bazelbuild/bazel/blob/ae695b6c4615882b8eb53c87ee9f324028f11776/src/main/java/com/google/devtools/build/lib/server/GcAndInternerShrinkingIdleTask.java) waits ten seconds when retaining build state. Switching off `--idle_server_tasks` disables other idle work too. The comparison measures that whole policy. A continuous build loop and a developer pausing between edits can have different priorities. This result supports retaining the current delay on this host.

## Incremental builds

| Command | Median RSS, MiB | Median wall, ms | p95 wall, ms | Median instructions, millions | Tuned faster |
| --- | ---: | ---: | ---: | ---: | ---: |
| Unchanged | 593 → 267 | 37.81 → 35.15 | 47.02 → 44.81 | 728 → 331 | 89 / 120 |
| BUILD edit | 598 → 268 | 39.94 → 39.24 | 51.02 → 49.94 | 600 → 365 | 69 / 120 |
| Module edit | 598 → 268 | 39.99 → 38.19 | 51.35 → 49.82 | 603 → 362 | 89 / 120 |

Arrows go from the [previous evaluator build](../evaluator.md) to the tuned build. The median within-pair saving was 1.50 ms overall. The BUILD edit difference was small at 0.73 ms. The two longest previous module edits took 1,091 and 1,050 ms. The longest tuned command took 71 ms. Separate diagnostic runs below show that timestamp waits can still happen with both builds.

The [harness](../../../../tools/bench_project.py) extracted the same pinned archive into two independent workspaces. Stock Bazel 9.4.0 supplied the reference output. Each cycle ran an unchanged build, changed the BUILD argument and then edited the loaded module. Each command had to produce the exact current result including all 28 input paths and retain the daemon PID. Preflight checked module reuse and rule execution. Timed paired runs blocked downloads. Timing excludes file edits and verification.

Server RSS is the per-command peak sampled about every 10 ms. Short spikes can be missed. Instructions cover both client and daemon, including concurrent GC work. Neither counter includes worker processes or compilers. The workstation was shared with other programs. Native Image compilation had finished before the comparisons. These results do not predict performance on other operating systems or larger projects.

The [instruction report](../instructions) separates client and daemon medians, shows tails and measures the effect of smaller initial allocation buffers.

## Where the memory went

Bazel creates many short-lived threads. Starting Shenandoah with a **32 KiB thread-local allocation buffer** reduced the growth in committed heap. Adaptive resizing stayed enabled, and the maximum heap remained 12 GiB. The Bemo command server now sizes its pooled Netty allocator for its two event loops. Each arena allocates in 256 KiB chunks. Remote cache, remote execution and build event clients retain their original channel settings.

The [separate diagnostic runs](snapshots.json) sampled the live daemon after 60 cycles, before requesting a collection. They included extra `info` commands at startup and after cycles 5, 15, 30 and 60. Bazel reports decimal MB rounded down. The macOS RSS and allocation columns use MiB. The middle row uses the tuned binary with `--host_jvm_args=-Dio.grpc.netty.useCustomAllocator=true` to restore gRPC's allocator.

| Configuration | RSS, MiB | Committed heap, MB | GC count | Dirty VM_ALLOCATE, MiB | Default malloc zone allocated, MiB | Heap after GC, MB |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| Previous | 738.9 | 1,013 | 441 | 563.0 | 84.6 | 42 |
| 32 KiB with gRPC allocator | 348.1 | 173 | 188 | 173.4 | 84.7 | 43 |
| 32 KiB with local pool | 276.8 | 171 | 188 | 173.7 | 13.3 | 43 |

The two allocator runs had nearly identical heap usage. About 71 MiB of the difference was visible in the default malloc zone. The VM mapping category also includes memory other than the Java heap. The columns overlap and must not be added. For the OS snapshots use `ps -o rss= -p PID` and `vmmap -summary PID` on macOS. Identify the daemon from `server/server.pid.txt` in its output base.

A smaller initial heap percentage saved only about 3 MiB in a separate 60-cycle check. A 2 GiB maximum still reached 596 MiB after 30 cycles on the previous binary. We kept the standard heap limits. No collection is forced in production or in the timed edit cycles.

## Heap retention and slow commands

[The paired diagnostic run](diag-new.json) compares both images with and without TruffleStar. Each row covers a separate daemon after 180 measured commands. The first two columns are snapshots before and after `info used-heap-size-after-gc`. That command explicitly requests a GC. Heap sizes are from Bazel, which rounds down to whole decimal MB here.

| Binary and evaluator | RSS, MiB | RSS after GC, MiB | Committed before GC, MB | Live after GC, MB | GC count | GC time, ms |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| Previous, TruffleStar | 614 | 225 | 791 | 39 | 611 | 1,873 |
| Tuned, TruffleStar | 269 | 152 | 163 | 40 | 184 | 707 |
| Previous, Bazel | 653 | 215 | 848 | 35 | 642 | 1,667 |
| Tuned, Bazel | 258 | 142 | 157 | 35 | 184 | 581 |

To check the cost of retaining resolved targets, the harness primes a `cquery` formatter and then executes 512 distinct lambda sites. The preflight counts all 512 Truffle executions. This replaces the contents of the [512-entry cache](../../../bazel/TruffleEvaluator.java). The harness repeats the same workload with the built-in evaluator. It keeps three post-GC heap readings on each side because the first can overlap cleanup.

Median live heap on the tuned build moved from **40 to 36 MB** with TruffleStar and stayed at 35 MB with Bazel. The previous build went from 39 to 38 MB with TruffleStar and stayed at 35 MB with Bazel. This experiment includes replacement programs and other live state. It estimates the change from replacing the entries, without attributing exact bytes to each target. The observed difference is small compared with the RSS saved by changing allocation defaults. The cache capacity is unchanged.

[Repeating the earlier evaluator comparison](diag-old.json) with both evaluators showed 39 and 41 MB of live heap with TruffleStar, 34 and 36 MB with Bazel. The earlier 45–85 MiB RSS increase did not reproduce consistently. Memory pressure and collection timing varied between runs. The data do not identify an equivalent increase in live Starlark state.

**Timestamp waits still occur.** All four commands longer than 100 ms in the tuned versus previous diagnostic run logged a wait in Bazel's [timestamp monitor](../rpc-diagnostics.md#timestamp-wait). For the tuned BUILD edit at cycle 49, the client saw success at 36.6 ms, the server logged a 1,019 ms wait and the client exited at 1,057 ms. The other three waits were 808, 1,015 and 1,065 ms on the previous binary with the built-in evaluator. The earlier evaluator comparison also had a 473 ms command with a 268 ms gap during filesystem checking and no timestamp wait. The harness records all observations, including stalls. It reads the command log after shutdown and exports only phase names and timings. The timestamp guard stays enabled to prevent stale builds.

## Longer sessions and stock Bazel

A [300-cycle run](sustained.json) used one uninterrupted daemon per binary. Over 900 commands, median RSS was 878 MiB on the previous build and 272 MiB on the tuned build. The largest samples were 961 and 277 MiB. The tuned daemon ended at 275 MiB. Overall medians were 31.65 and 30.50 ms. The tuned build won 516 pairs. The longer run showed a 0.59 ms median paired **slowdown** on BUILD edits, so the small latency difference for that phase is inconclusive.

In a separate idle check, RSS stayed at 276.5 MiB for ten seconds after the last module edit. At 11 and 13 seconds it was 155.3 MiB. Bazel's built-in idle task logged a drop in committed heap from 175 to 46 MB. Shenandoah logged 124 regions uncommitted. No client requested collection in this check.

[Stock Bazel versus the tuned build](stock-pair.json) used 60 alternating cycles. Banda used 37% less median RSS overall and finished sooner in 177 of 180 pairs.

| Command | Stock RSS, MiB | Banda RSS, MiB | Stock p50, ms | Banda p50, ms | Stock p95, ms | Banda p95, ms |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| Unchanged | 428 | 271 | 42.27 | 28.04 | 53.90 | 34.43 |
| BUILD edit | 427 | 271 | 48.38 | 31.11 | 65.70 | 44.64 |
| Module edit | 429 | 271 | 48.31 | 30.36 | 70.24 | 36.21 |

The [fixed-order controls](matrix.json) include the interpreter, immediate Tier 2 compilation and built-in evaluator. Wall times varied across that run. For example, the previous build ran last and had a 32.7 ms overall median versus 43.7 ms for the tuned build tested earlier. The paired results give each binary equal turns going first and are the basis for the latency comparisons.

## C++ build and command streams

[Ten rotating trials](cpp.json) per configuration checked a real compile, link and executable, then a second build without actions on the same PID. This small project overlaps PGO training. The counters exclude the compiler and linker. Wall time includes their work. The raw samples include a 12.36 s cold build with Banda's built-in evaluator and a 625 ms warm build with stock Bazel.

| Daemon | Cold median, s | Warm median, ms | Cold median RSS, MiB | Warm median RSS, MiB |
| --- | ---: | ---: | ---: | ---: |
| Stock Bazel 9.4.0 | 6.46 | 70.35 | 504 | 421 |
| Preview 6 | 5.53 | 33.59 | 454 | 472 |
| Previous Preview 7 | 5.32 | 42.68 | 346 | 361 |
| Tuned Preview 7 | 5.04 | 31.96 | 315 | 316 |
| Tuned with built-in evaluator | 5.43 | 29.70 | 295 | 296 |

For the command pool comparison, [the stream benchmark](../../../../tools/bench-rpc) verified all 2,097,408 bytes of each query response, including the partial final chunk. It used the same binary on both sides, four warmups per side and 20 measured rounds. The [first order](stream-default.json) gave 29.90 ms with gRPC's allocator and 31.28 ms with the local pool. [Reversing the order](stream-reverse.json) gave 31.08 and 30.27 ms. This measures end-to-end query time. Neither configuration consistently won.

## Reproduce

Use Python 3.12 or newer and the [held-out archive](../../../../tools/codspeed#trufflecel-edits-and-server-profiles). The host was an Apple M5 Max with 48 GiB running macOS 26.6.2. Follow the [optimized build instructions](../../README.md#optimized-build) on revisions `6ed74ab` and `4ec4b7f`. Both used Elide GraalVM EE 25.7.0-elide.16, Shenandoah, continuations, Bemo 0.7.0, TruffleData 0.29.0 and Elide LLVM 2026.12.5 with ThinLTO. The tuned server used the previous build's PGO profile to isolate the allocation changes. Production builds train afresh. The C++ launcher bytes matched. The optimized compiler reported level 3, 99.59% relevance and 15.66% applicability. These percentages describe the profile.

| Artifact | SHA-256 |
| --- | --- |
| Previous | `c1bbf57ad0aaacedf47d7daa515bc92d2297a1fd4fe43d16eebda7dbcb8f541d` |
| Tuned | `b5605eb5fd4a7da36a62c79bb347c2691bda34e1f2f642a4e5076b2d665d6171` |
| Shared PGO profile | `ba48128e39b631c79c1b799d5eae676b78d3abf3cd2ac09a4afd8dc37b8e739d` |

Run these commands in the updated checkout with the saved binaries. The stock binary is the preflight reference in each case. For the 300-cycle comparison change the first command's run count and destination. For the older diagnostic pair use the binaries in the [earlier report](../evaluator.md#reproducing-the-runs).

```sh
old=dist/banda-preview7-e2e
new=dist/banda-preview7-rss
project=dist/heldout.tar.gz
tools/bench-build --paired --held-out "$project" --runs 60 --native "$new" --baseline-native "$old" --json dist/a.json
tools/bench-build --paired --held-out "$project" --runs 60 --native "$old" --baseline-native "$new" --json dist/b.json
tools/report-bench --paired dist/a.json --reverse dist/b.json
tools/bench-build --paired --held-out "$project" --runs 60 --native "$new" --json dist/stock.json
tools/report-bench --paired dist/stock.json
tools/bench-build --paired --diagnose --held-out "$project" --runs 60 --native "$new" --baseline-native "$old" --json dist/heaps.json
tools/bench-build --held-out "$project" --runs 30 --native "$new" --baseline-native "$old" --json dist/matrix.json
tools/bench-build --release --native "$new" --baseline-native "$old" --baseline-native dist/preview6 --runs 10 --require-metrics --json dist/cpp.json
tools/report-bench dist/cpp.json
tools/bench-rpc "$new" "$new" --grpc-baseline --json dist/stream-a.json
tools/bench-rpc "$new" "$new" --grpc-baseline --reverse --json dist/stream-b.json
```
