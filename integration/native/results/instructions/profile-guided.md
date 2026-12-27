# Preview 7 startup and native providers

The [CodSpeed results](profile-guided.json) include executable SHA-256s, rounds, medians, means, nearest-rank p95s and maxima. Tests ran locally on an Apple M5 Max, macOS 26.6.2 ARM64, with CodSpeed 5.8.3 in walltime mode and the sampler enabled. We kept outliers. The Mac had other activity, including unrelated compilation. Treat small changes, tails and cross-run comparisons cautiously. We reversed order for the paired cold-start and provider trials.

## Where startup time went

A foreground server profile showed the main thread in `dlopen`, mapping a different temporary `libunix_jni.dylib` on every launch. In two comparisons the median interval attributed to `fcntl` below `mapSegments` and `dlopen` was 97.3 and 97.5 ms. The corresponding median thread CPU deltas were only 0.40 and 0.63 ms. Looking only at CPU instructions would miss this delay.

The [static server](../../README.md#static-jni) resolves the named JNI libraries from linked archives and omits their dynamic resource entries. Bazel retains its normal installation and daemon model. The measurements start with an installed binary and populated output base. Each timed round starts a fresh server, checks one offline TruffleCEL workspace build and shuts down. Installation and the initial dependency fetch happen before timing.

| Cold median, ms | Control | Candidate | Measured rounds, control / candidate |
| --- | ---: | ---: | ---: |
| Static Unix JNI only | 475.96 | 380.16 | 12 / 15 |
| Static Unix JNI only, reversed | 475.36 | 363.14 | 11 / 15 |
| Static Unix and Zstandard JNI | 465.64 | 373.70 | 12 / 17 |
| Static Unix and Zstandard JNI, reversed | 447.71 | 350.95 | 14 / 18 |

The combined image cut the median by 19.7% and 21.6%. These comparisons use the incremental and static binaries in the JSON. They predate the later sandbox and Netty experiments.

The two isolation profiles include 27 control and 36 candidate launches counting warmups. They contain 27 distinct temporary JNI paths. The matched server samples show no time in the loader stack on the candidate. The delayed control round of 1.33 seconds is included.

Banda builds used Bazel 9.4.0, Elide .17 EE, advanced obfuscation, code PGO, Shenandoah, virtual threads, Bemo 0.7.0 and TruffleData 0.30.0. We held the trained C++ profile, client, Apple M1 target and Elide LLVM 2026.12.5 ThinLTO configuration fixed. The regular build trains a new profile for each release. The TruffleCEL workload was held out of training.

## Darwin resume

The suspension monitor calls `SystemSuspensionModule.suspendCallback(int)` from a native thread after wake or `SIGCONT`. A broad Java reflection registration did not allow JNI to resolve the method. The previous incremental build, Unix-only experiment and initial combined build all terminated with a null method ID on a targeted resume signal. The [metadata](../../metadata.py) now registers the callback for JNI alongside the memory-pressure handler. [The regression check](../../check-daemon) targets a disposable daemon, waits for its monitor to see the signal, edits a loaded module and verifies that the server PID stays the same. This exercises the callback without putting the Mac to sleep.

## Launcher

A separate client avoided repeat normalization when joining ordinary relative paths. All 329 embedded members were identical. Two orders of `info server_pid` against one running daemon gave 15.90 → 17.18 and 25.25 → 26.28 ms. With no server, `shutdown` gave 12.64 → 12.12 and 16.93 → 19.08 ms. We dropped this change. The final image uses the original install checks and path logic.

## TruffleStar

Two profiles of the standalone loop put 268 and 274 positive CPU-delta samples in array growth. For one unfiltered generator over a range of at most 4,096 elements, the result length is known. Allocate exactly that many slots and keep the step check before each binding. Other shapes grow incrementally. The [tests](../../../../src/test/java/dev/trufflestar/StarlarkEngineTest.java) cover source evaluation, order, aliasing, mutation, errors and limits.

| Standalone CLI, median ms | Control | Candidate |
| --- | ---: | ---: |
| Loop | 34.50 | 29.12 |
| Loop, reversed | 32.79 | 28.67 |
| Catalog | 17.51 | 18.51 |
| Manifest | 20.20 | 18.83 |
| Calls | 30.20 | 30.02 |

These are separate profiling builds of the standalone library harness. Only the loop comparison was repeated in both orders. The catalog median worsened by 1 ms. There is no claim of faster general evaluation or a corresponding speedup on Banda's resolved Bazel nodes.

## Bemo gzip

Across five foreground TruffleCEL daemon cycles of 96 warm builds each, 146 of 60,793 sampled stacks with a positive CPU delta included `deflate_slow`. Of those, 139 came from the JSON trace writer and seven from file actions. Sample counts include waiting threads and are not CPU percentages. We left action output and key generation alone.

The [gzip probe](../../gzip) takes five local Bazel traces totaling 202,125 bytes uncompressed. Each timed launch reads the traces once, produces 500 independent gzip members and checks the first five round trips. Bemo uses zlib-rs through its Myna-generated static binding. Allocation, native buffer copies and release checks are included. The table gives compressed sizes per set of five.

| Level | JDK bytes | Bemo bytes | JDK → Bemo median, ms | Reversed order, ms |
| --- | ---: | ---: | ---: | ---: |
| Default / 6 | 20,907 | 20,458 | 188.63 → 87.92 | 198.41 → 112.87 |
| 1 | 25,248 | 29,257 | 68.56 → 44.40 | 70.99 → 41.32 |

The level 6 result motivated a bounded [trace writer experiment](../../gzip/TraceGzip.java). This is host-side output on Bazel's writer thread. A guest Truffle cell would require introducing a guest context there. The experiment calls the existing static binding directly. It uses JDK streaming for multi-write traces and full buffers.

## Hashing and TLS

The [digest check](../../check-digests) verifies real file digests against known answers for empty, three-byte, 65,537-byte and 64 MiB inputs. A fresh batch process copying 64 MiB and recording a compact action log took a median of 222.93 ms with SHA-256 and 242.69 ms with BLAKE3. Changing the digest changes cache identity. Keep Bazel’s default.

The [SHA-256 experiment](../../hashing) checks the JDK and AWS-LC 5.19.0 against Python at 13 lengths. The following medians include process startup, input preparation and repeated hashing. Both providers return a new array for every digest.

| Input per call × calls | JDK → AWS-LC, ms | Reversed order, ms |
| --- | ---: | ---: |
| 64 B × 250,000 | 20.48 → 24.40 | 19.14 → 23.82 |
| 4 KiB × 16,384 | 30.91 → 30.77 | 30.72 → 29.46 |
| 1 MiB × 64 | 30.57 → 29.88 | 30.79 → 30.62 |
| 16 MiB × 4 | 34.05 → 33.26 | 34.42 → 33.39 |

The native call cost hurt small inputs. The larger-input results do not justify replacing streaming digests or the JDK’s accelerated path.

The first [TLS probe](../../tls) timed an idle Netty executor at shutdown. Those results remain in the JSON as discarded. The corrected probe exits after closing channels, releasing native owners and stopping the event loop. A timed process includes startup, provider setup, 96 new TLS 1.3 connections and the HTTP/2 preface and SETTINGS exchange. The peer disables tickets. Across 20 launches per provider per order it confirmed 7,680 successful connections. Each order also checked a wrong hostname and an unrelated CA outside timing.

| Local TLS client | JDK → Bemo median, ms | JDK → Bemo p95, ms |
| --- | ---: | ---: |
| JDK first | 123.32 → 110.00 | 136.43 → 114.92 |
| Bemo first | 119.96 → 107.60 | 131.48 → 136.89 |

Bemo reduced the median by about 10% in both orders. The reversed p95 was higher. This does not predict the benefit on a reused gRPC channel. Keep the JDK path in Banda pending [trust-manager, mTLS and channel lifetime work](../../../../LEDGER.md#tls-01-outbound-grpc). The [BES tests](../../check-tls) cover those packaged client connections separately.

## Warm server

The table reports median and p95 elapsed time, mean daemon instructions per command and median resident memory from the same measured intervals. The control, static and static plus Bemo gzip runs contained 438, 431 and 215 commands respectively. The gzip run had only 21 rounds for each edit case.

| Workload | Build | Median ms | p95 ms | M instructions | RSS MiB |
| --- | --- | ---: | ---: | ---: | ---: |
| Unchanged | Control | 38.09 | 45.43 | 195.92 | 217.88 |
| Unchanged | Static | 35.25 | 51.09 | 196.08 | 217.73 |
| Unchanged | Static + gzip | 33.35 | 42.22 | 195.35 | 218.63 |
| BUILD edit | Control | 42.13 | 49.96 | 246.85 | 221.34 |
| BUILD edit | Static | 39.82 | 57.13 | 243.36 | 221.56 |
| BUILD edit | Static + gzip | 36.41 | 40.77 | 248.96 | 220.45 |
| Module edit | Control | 40.85 | 47.64 | 253.43 | 226.94 |
| Module edit | Static | 37.00 | 48.40 | 254.48 | 228.59 |
| Module edit | Static + gzip | 36.21 | 41.92 | 250.68 | 221.44 |

The static medians fell, but all three p95s rose and the means for unchanged and module builds rose. Neither instruction counts nor memory consistently improved. Keep gzip opt-in until paired warm trials show a repeatable advantage.

## Reproduce

Use the [optimized build](../../README.md#optimized-build), the same [TruffleCEL source archive](../../../../tools/codspeed/README.md#trufflecel-edits-and-server-profiles), and a fresh profile directory per run. Set `BANDA` to the candidate’s absolute path and `PROJECT` to the local archive. The following commands run locally on macOS. CodSpeed can profile the executable and foreground daemon even when macOS prevents access to system processes such as `/bin/sleep`.

```sh
integration/native/check "$BANDA" --static-jni
integration/native/check-tls "$BANDA"
integration/native/check-memory-pressure "$BANDA"
integration/native/check-filesystem "$BANDA" --require-scan --cycles 60
integration/native/check-digests "$BANDA" --config-dir dist/digest-cases
codspeed run --config dist/digest-cases/codspeed.yml --mode walltime --enable-profiler --skip-upload
tools/codspeed/banda --binary "$BANDA" --project "$PROJECT" --cold -- --skip-upload
tools/codspeed/banda --binary "$BANDA" --project "$PROJECT" --daemon-metrics dist/warm
tools/codspeed/banda --binary "$BANDA" --project "$PROJECT" --bemo-gzip --daemon-metrics dist/warm-gzip
```

For a paired cold comparison, generate each configuration with `--cold --config-dir DIR`, run the workspace case in its own configured working directory, then reverse the pair. The local sweep used one second of warmup and four to eight seconds per case. Use the [standalone profiling target](../../../../tools/codspeed/README.md) for the library workloads.

The package passed stock comparisons for module graphs, queries, action output and errors. The Darwin checks exercised memory pressure, a targeted resume signal and 60 filesystem edit cycles. These results apply to macOS ARM64. Linux glibc and musl have offline configuration tests in this change. They still need separate native qualification. No Windows or Intel Mac result is implied.
