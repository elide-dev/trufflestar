# Banda launches and TruffleStar evaluation

The results below come from an Apple M5 Max running macOS ARM64. We kept the benchmark code, project inputs and compiler settings fixed. We used [CodSpeed 5.8.3 with profiling](launcher.json) locally and measured instructions separately with Darwin process counters. The profiled wall times include profiler overhead.

## Latest TruffleCEL comparison

The [package at `322b847`](planter-stock.json) finished first in all 180 matched commands against stock Bazel 9.4.0. Median time fell 56%, median retired instructions fell 64% and median server RSS fell 54%. This held-out target exercises a small action and repeated BUILD and module edits. The [full upstream builds](../upstream) include much larger compilations and worker processes.

| Stock → Banda | Median, ms | p95, ms | Median instructions, millions | Median server RSS, MiB |
| --- | ---: | ---: | ---: | ---: |
| Unchanged | 38.00 → 17.41 | 49.14 → 20.92 | 547.53 → 214.08 | 477.51 → 218.56 |
| BUILD edit | 43.25 → 18.86 | 55.71 → 22.83 | 690.40 → 243.07 | 477.06 → 218.59 |
| Module edit | 42.50 → 18.92 | 56.75 → 21.98 | 753.93 → 242.38 | 478.82 → 218.56 |
| All | 42.00 → 18.32 | 55.71 → 22.23 | 673.70 → 241.73 | 477.96 → 218.56 |

We compared the same package with the previous Preview 7 build in [both](planter-a.json) [orders](planter-b.json). Median elapsed time fell from 18.96 to 18.39 ms and p95 fell from 23.42 to 22.85 ms. The new binary won 244 of 360 pairs. Client instructions fell from 73.88 to 67.44 million while server instructions stayed near 174.5 million. Median server RSS moved from 219.14 to 218.52 MiB. Unchanged and BUILD edit p95 rose by 0.77 and 0.71 ms.

One stock command in the first comparison took 1.07 s. One Banda command in the reversed comparison took 1.08 s. Both are included. See [timestamp diagnostics](#rebuilding-trufflecel) below. To repeat with the latest package, use `322b847` in the [reproduction steps](#reproduce).

## Starting and reconnecting to Banda

A client profile showed the Abseil logger resolving the local time zone on quiet commands. We kept its normal initialization for debug and gRPC diagnostics. New servers also often became ready between the client's 100 ms polls. We tried a shorter interval for the first 400 ms. Each experiment below changed one part of the launcher and kept all 329 embedded files byte-identical, including the server. We ran both orders.

| Command | Control → change, ms | Reversed order, control → change, ms |
| --- | ---: | ---: |
| Start, read server PID and shut down | 261.79 → 203.05 | 263.58 → 203.01 |
| Read PID on the running server | 13.52 → 12.44 | 13.07 → 12.32 |

The first test reused the installation and output base and required a new daemon for every round. The second verified one PID before and after the comparison. A third experiment capped the gRPC work-stealing pool's reserved threads at two. Its median jumped to 1,034 and 1,037 ms, so we kept gRPC's default.

The [profile summary](launcher.json) records the old client as `base`, the polling experiment as `start`, the logging change as `quiet` and the discarded cap as `pool`. The `release` client combines polling and logging with the original payload. The `banda` binary also includes the new server.

## Rebuilding TruffleCEL

The initial [Banda image at `22080f8`](../../README.md#optimized-build) includes the [launcher](../../launcher.patch), [clean journal flush](../../action_cache.patch) and [resolved string lists](../../../bazel/TruffleEvaluator.java). BUILD lists and tuples of string literals use one node with a private template. Each evaluation gets fresh storage and charges the same steps. [Parity tests](../../../bazel/ResolvedLiteralTest.java) compare execution with stock at every step limit, including mutation between calls.

Both images used Bazel 9.4.0, Elide GraalVM 25.7.0-elide.17 EE, Shenandoah, virtual threads, static JNI, Elide LLVM 2026.12.5 with ThinLTO, Bemo and TruffleData 0.30.0. We reused the existing C++ training profile for the level 3 server build. The compiler reported 15.61% profile applicability and 99.57% relevance. The held-out TruffleCEL target was outside training.

The [first comparison](launcher-a.json) and [reversed order](launcher-b.json) cover 360 matched commands against the earlier Preview 7 package. Each command also runs against a separate, persistent server with the same edit. The new package finished first in 220 pairs.

| Earlier → new | Median time, ms | p95, ms | Median instructions, millions | Median server RSS, MiB |
| --- | ---: | ---: | ---: | ---: |
| Unchanged | 17.88 → 17.40 | 24.01 → 21.99 | 219.69 → 212.53 | 217.48 → 218.84 |
| BUILD edit | 19.71 → 19.34 | 27.31 → 25.05 | 248.88 → 242.45 | 217.52 → 218.92 |
| Module edit | 19.79 → 19.54 | 24.22 → 25.35 | 248.73 → 242.18 | 217.54 → 218.98 |
| All | 19.39 → 18.89 | 25.07 → 24.36 | 247.77 → 241.33 | 217.51 → 218.90 |

The client accounted for almost all the instruction savings. Its median fell from 74.02 to 67.59 million instructions. The server stayed near 173.7 million. These results do not establish a separate speedup from the journal or string changes.

In a [separate comparison with stock](launcher-stock.json), Banda won 179 of 180 matched commands. Median time fell from 42.83 to 18.88 ms, p95 from 55.60 to 23.33 ms, median instructions from 640.91 to 241.13 million and median server RSS from 454.60 to 218.27 MiB. We sampled server RSS about every 10 ms. Short peaks can fall between samples.

**Occasional one-second waits remain.** The new package took 1.07–1.10 seconds on three of the 360 commands against the previous build and one of the 180 against stock. Neither control exceeded 68 ms. All observations are included. The isolated two-thread gRPC experiment was absent from these binaries.

A [diagnostic pass](launcher-waits.json) repeated the comparison with `--diagnose` during compilation. Four of 720 commands exceeded 100 ms, one per binary and evaluator combination. All four reported success within 36 ms. The server then logged an 891–1,053 ms gap ending in [Bazel's timestamp monitor](../rpc-diagnostics.md#timestamp-wait). The two sampled client stacks were waiting for the final gRPC response. The timestamps explain the diagnostic outliers. The original timing runs did not collect these traces.

The timestamp monitor protects against stale results after rapid edits on filesystems with coarse timestamps. The release keeps this protection. The diagnostic run is separate from all timing comparisons.

## Standalone TruffleStar

The [standalone harness](../../../../tools/codspeed#standalone-evaluator) starts a fresh process and checks exact output. These results measure the library through the native profiling driver. Banda uses the resolved evaluator for workspace builds.

| Workload, 60 alternating pairs each | Median time, ms | Median instructions, millions | Faster launches |
| --- | ---: | ---: | ---: |
| Catalog | 9.27 → 9.12 | 76.54 → 76.42 | 28 / 60 |
| Comprehensions | 19.02 → 11.87 | 380.33 → 149.09 | 60 / 60 |
| Artifact index | 9.76 → 9.71 | 102.80 → 102.72 | 31 / 60 |
| Function calls | 20.51 → 16.30 | 445.12 → 313.96 | 60 / 60 |

These are the [combined changes](cli-combined.json) between `f0201e9` and `322b847`. Median time fell by 37.6% for comprehensions and 20.5% for calls. The other two workloads showed no consistent improvement. Three successive comparisons isolate the contributions.

1. [Compact ranges and a bounded call stack](cli-progressions.json) saved 60.9% of the instructions on comprehensions and 9.1% on calls. Identity and fixed-integer translations over short ranges can share an immutable progression behind a fresh guest list. Each iteration still charges a step, checks for interruption and binds the index. Writes preserve aliases. The recursion check reuses a stack of call targets with the existing 100-call bound.
2. [Direct returns](cli-return.json) saved a further 19.7% of call instructions. A return directly in a function body can hand its value to the root. Nested control flow and instrumented statements retain their normal execution paths.
3. [Flat call arguments](cli-arguments.json) saved another 2.9% on calls. A single array holds the lexical parent and the bound parameters. The tests cover closures, default values, extra positional arguments and keyword arguments.

The [two CodSpeed profiles](launcher.json) compare the initial driver with the first change, before direct returns and flat arguments. We counted main-thread samples with a positive CPU delta and a stack across all four workloads. The first run had 2,740 of 14,772 samples inside a comprehension before the change and 942 of 13,370 afterward. Reversing order gave 2,745 of 14,330 and 919 of 13,426. The sample counts depend on how many launches fit in the time window. The separate instruction measurements above use fixed launch counts.

### Skipping intermediate index writes

After the flat-arguments change, a profile still showed slot writes in the compact range path. When the result is an identity or a fixed integer translation, the evaluator can compute the whole progression after the first binding. It now writes the private index at the first and last elements and keeps a step check and safepoint at every iteration. Filters, nested generators and expressions that can invoke user code take the original path.

On the same Apple M5 Max, [60 alternating pairs](cli-bindings.json) on the unchanged `loop` workload reduced median retired instructions from 150.18 million to 103.82 million (30.9%) and median end-to-end time from 14.48 ms to 13.02 ms (10.1%). The new binary won 55 of 60 pairs. The other three workload medians moved by less than 2% in elapsed time. These are fresh standalone process launches. The resolved evaluator embedded in Bazel uses a separate implementation.

To repeat, build `//:trufflestar_profile` at `5db4108` and with the binding change. Run `tools/bench-cli --compare-profiles dist/flat dist/bindings --runs 60 --json dist/bindings.json` with those two executables. Use the same machine for both. The harness checks all four workloads against their expected output.

## Reproduce

Build `//:trufflestar_profile` with `--config=local` at `f0201e9`, `730e5e0`, `d2a3fa0` and `322b847`. Save the executables as `initial`, `candidate`, `direct` and `flat`. Use [the optimized Banda build](../../README.md#optimized-build) at `22080f8`, the previous Preview 7 build and [the pinned TruffleCEL archive](../../../../tools/codspeed#trufflecel-edits-and-server-profiles).

```sh
tools/bench-cli --compare-profiles dist/initial dist/flat --runs 60 --json dist/cli.json
tools/bench-build --stock dist/bazel --native dist/banda --baseline-native dist/previous \
  --paired --require-metrics --held-out dist/heldout.tar.gz --runs 60 --json dist/a.json
tools/bench-build --stock dist/bazel --native dist/previous --baseline-native dist/banda \
  --paired --require-metrics --held-out dist/heldout.tar.gz --runs 60 --json dist/b.json
tools/report-bench --paired dist/a.json --reverse dist/b.json
```

For the stock comparison, omit `--baseline-native dist/previous` from the first paired command and choose another JSON path. To isolate the client, build each hunk of [the launcher patch](../../launcher.patch) separately with the same installed payload, verify the extracted member hashes and use a fresh output base per experiment. Use `--ignore_all_rc_files` and the same output base for `info server_pid` and `shutdown`. Run each CodSpeed walltime case with profiling, a one-second warmup and a four-to-eight-second measurement window.
