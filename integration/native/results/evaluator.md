# Preview 7 evaluator and launcher measurements

These are local macOS ARM64 results from an Apple M5 Max on December 26, 2026. They compare two development builds of Preview 7. [Preview 6 and the earlier release matrix](release.md) are separate comparisons.

## End-to-end CodSpeed measurements

The [CodSpeed harness](../../../tools/codspeed) used CLI 5.8.3 with walltime and profiling enabled. The table gives CodSpeed’s reported execution times. Each link opens the paired runs. Treat these as single-machine measurements. Native compilation had finished before timing, but the workstation was shared with other processes. Runs were sequential, without randomized ordering.

| Workload | Previous | Candidate | CodSpeed result |
| --- | ---: | ---: | --- |
| [Standalone, 50,000 function calls](https://app.codspeed.io/elide-dev/trufflestar/runs/compare/6b30592ddc71066d0baac145..6b30593c930494c4554f2208) | 28.2 ms | 24.2 ms | Improved |
| [Banda, unchanged C++ build](https://app.codspeed.io/elide-dev/trufflestar/runs/compare/6b3058ccdc71066d0baac13a..6b305950930494c4554f220c) | 32.9 ms | 28.4 ms | Improved |
| [Banda, TruffleCEL unchanged](https://app.codspeed.io/elide-dev/trufflestar/runs/compare/6b305901dc71066d0baac140..6b30591fdc71066d0baac143) | 49.5 ms | 43.3 ms | Improved |
| [Banda, TruffleCEL BUILD edit](https://app.codspeed.io/elide-dev/trufflestar/runs/compare/6b305901dc71066d0baac140..6b30591fdc71066d0baac143) | 54.3 ms | 46.1 ms | Improved |
| [Banda, TruffleCEL module edit](https://app.codspeed.io/elide-dev/trufflestar/runs/compare/6b305901dc71066d0baac140..6b30591fdc71066d0baac143) | 53.4 ms | 47.5 ms | Improved |

The standalone comparison launches CE profiling images from scratch. Both printed the expected sum of 1,250,025,000. The candidate binds fully supplied positional calls directly and uses a guarded cache of guest call targets. These numbers apply to the standalone interpreter. Banda’s workspace mode uses Bazel’s call binder.

The Banda cases used stripped EE binaries. The C++ workload overlaps PGO training. TruffleCEL was held out. Its timer includes the shell, any input edit, the client, the server response and the check of all 28 output paths. It verifies that the daemon PID stays constant.

The [launcher-only comparison](https://app.codspeed.io/elide-dev/trufflestar/runs/compare/6b3058ccdc71066d0baac13a..6b3058dfdc71066d0baac13e) kept every embedded file byte-identical. The unchanged C++ measurement moved from 32.9 to 30.9 ms. CodSpeed classified this as unchanged. The full candidate also changed the evaluator, protobuf lookup and training profile. The end-to-end results cannot isolate the effect of any one change.

## What the profiles showed

- The [foreground profile](https://app.codspeed.io/elide-dev/trufflestar/runs/6b3054341f0f16b60bc06013) showed the macOS launcher calling Core Foundation in `blaze::WarnFilesystemType`. That stack was absent from the [local-mount follow-up](https://app.codspeed.io/elide-dev/trufflestar/runs/6b305576930494c4554f21df). These two captures ran during compilation for diagnosis only. Their samples sum over threads.
- The [batch profile](https://app.codspeed.io/elide-dev/trufflestar/runs/6b304daf5ef89180edb7f528) showed `DetailedExitCode.getCategorySubmessage` calling protobuf’s `getAllFields` while preparing the default command result. The candidate reads the active category directly. Its [parity test](../DetailedExitCodeTest.java) checks all 64 categories against the pinned Bazel JAR.
- The same batch profile exposed repeated generic expression evaluation in arithmetic comprehensions. [Workspace mode](../../bazel/README.md) now uses live local slots and immutable literals. Common integer additions use the compiled path. Larger values still use Bazel’s arbitrary-precision arithmetic.

## Batch controls

These comparisons hold the updated client constant, use a fresh server process per query and repeat the same work with Bazel’s evaluator. CodSpeed classified all four changes as unchanged. The loop results in particular do not establish an end-to-end win from specializing arithmetic.

| Query | Backend | Previous server | Candidate server |
| --- | --- | ---: | ---: |
| [400,000 comprehension items](https://app.codspeed.io/elide-dev/trufflestar/runs/compare/6b305968dc71066d0baac14f..6b305981dc71066d0baac156) | TruffleStar | 188.2 ms | 195.3 ms |
| Same | Bazel | 188.4 ms | 198.0 ms |
| [50,000 calls](https://app.codspeed.io/elide-dev/trufflestar/runs/compare/6b3059b3930494c4554f2210..6b30599adc71066d0baac15f) | TruffleStar | 177.9 ms | 176.2 ms |
| Same | Bazel | 175.9 ms | 174.7 ms |

## Paired TruffleCEL measurements

**Use the paired runs to estimate edit latency.** The first [fixed-order run](preview-7/evaluator-edits.json) showed a small improvement for both edits. [Reversing the binary order](preview-7/evaluator-reversed.json) reversed the timing result. Both ran 30 cycles per configuration. To reduce drift, the [hardware benchmark](../../../tools/bench_project.py) now offers `--paired`. It keeps both daemons warm in separate workspaces, alternates which binary runs first each cycle and blocks downloads during measurements. Stock Bazel provides the reference output. The clock runs from client launch to exit. File edits and output checks occur outside the timed interval.

The candidate was faster on **97 of 120 module edits** and **83 of 120 BUILD edits**. The median within-pair savings were 1.96 and 2.00 ms respectively. For unchanged builds the split was 61 of 120, too close to call. Client instructions fell from about 90 million to 81 million per invocation. These are local results on one host.

[Run A](preview-7/evaluator-paired.json) started with the candidate and [run B](preview-7/evaluator-paired-reverse.json) with the previous build. Arrows show previous → candidate. The difference column is the median of individual paired time differences, candidate minus previous.

| Run | Phase | p50 ms | p95 ms | Server MiB | Difference ms | Candidate faster |
| --- | --- | ---: | ---: | ---: | ---: | ---: |
| A | Unchanged | 33.0 → 31.2 | 35.8 → 36.0 | 531.1 → 613.6 | -0.63 | 31 / 60 |
| A | BUILD edit | 31.3 → 29.6 | 35.5 → 35.4 | 532.7 → 617.3 | -1.73 | 41 / 60 |
| A | Module edit | 31.5 → 29.7 | 39.6 → 32.5 | 535.3 → 619.6 | -2.01 | 50 / 60 |
| B | Unchanged | 33.5 → 31.6 | 39.3 → 38.8 | 541.6 → 587.4 | -0.63 | 30 / 60 |
| B | BUILD edit | 32.2 → 30.6 | 39.2 → 44.9 | 542.9 → 588.1 | -2.28 | 42 / 60 |
| B | Module edit | 31.8 → 30.0 | 42.7 → 36.8 | 544.8 → 590.9 | -1.95 | 47 / 60 |

**Follow-up.** The [daemon memory comparison](memory) measures a subsequent build with smaller allocation buffers and records timestamp waits separately. Server memory is the median per-command peak resident set sampled every 10 ms. The candidate used about 45–85 MiB more in these runs. That measure includes native memory and does not identify retained guest objects. The candidate had a 1,087 ms unchanged build in A and a 1,053 ms BUILD edit in B. The previous binary had a 1,028 ms module edit in B. All samples are included. Both images had occasional long waits, and these measurements cannot attribute them to a specific cause.

## Reproducing the runs

Use the [build instructions](../README.md#optimized-build) with Elide GraalVM 25.7.0-elide.16, Elide LLVM 2026.12.5, Shenandoah, continuations, ThinLTO, Bemo 0.7.0 and TruffleData 0.29.0. Both candidates used fresh PGO training on the same fixture. The final compiler reported level 3, 99.60% profile relevance and 15.66% applicability. Neither percentage is a speed measurement.

The source revisions are `1df8148` and `6ed74ab`. The benchmarks used saved executables on the same checkout, so the source revision shown in CodSpeed can be the harness revision for both runs. Use the following SHA-256 values to identify the measured artifacts.

| Executable | SHA-256 |
| --- | --- |
| Previous Banda | `c6a77af3c66259a13dccfe628ca3245924c461e394fd184b017c10e38aa9f72c` |
| Previous server with updated client | `e6f5152486ed46878a08d0906155c0d849624a1a06a97c38f63ab6659c654279` |
| Candidate Banda | `c1bbf57ad0aaacedf47d7daa515bc92d2297a1fd4fe43d16eebda7dbcb8f541d` |
| Previous standalone | `109700267f76e7685114cc6954393852da3ba10b695913488d0fc9ba81566904` |
| Candidate standalone | `676972eb9c683d7c336c8c398e2d54ddbe6bf4bb8921a44e083b8659897b597e` |

Save each revision’s Banda executable separately and run the [CodSpeed commands](../../../tools/codspeed) from the updated checkout with `--binary` for each path. The local client retained frame pointers before symbol splitting. For the launcher control, replace only the client and verify every uncompressed ZIP member, including the server and installation key, against the previous package. For the standalone case, build `//:trufflestar_profile` on each revision and select the function-call workload from the updated [configuration](../../../codspeed.yml).

Download the [pinned TruffleCEL archive](../../../tools/codspeed#trufflecel-edits-and-server-profiles). Run the following from the updated checkout. In the raw files, `default` refers to the path supplied as `--native`, including when that path is the previous version in run B.

```sh
tools/bench-build --held-out dist/heldout.tar.gz --paired --runs 60 \
  --native dist/banda-preview7-e2e --baseline-native dist/banda-preview7-pgo \
  --json dist/paired-a.json
tools/bench-build --held-out dist/heldout.tar.gz --paired --runs 60 \
  --native dist/banda-preview7-pgo --baseline-native dist/banda-preview7-e2e \
  --json dist/paired-b.json
```
