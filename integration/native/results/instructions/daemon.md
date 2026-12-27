# Banda Preview 7 incremental builds

These experiments use Bazel 9.4.0 on an Apple M5 Max running macOS 26.6.2 ARM64. Banda uses Elide .17, Shenandoah, PGO and ThinLTO. Each CodSpeed walltime case includes profiling. Median and p95 cover the entire command, including the client. The TruffleCEL edit harness also includes the shell, the edit and an output check. The C++ sample overlaps with the PGO workload. TruffleCEL was held out.

## Release decisions

Banda uses Bazel’s client, one server per output base and the existing Skyframe graph. Keep the same startup options between builds to reuse that state.

| Area | Preview 7 behavior |
| --- | --- |
| [Filesystem workers](#selecting-the-filesystem-worker-limit) | Default to one per host CPU up to eight for the build filesystem value checker. Keep numeric and `HOST_CPUS` overrides. |
| [File watching](#watching-on-macos) | Keep Linux watching opt-in and use full scans on macOS after a stale-result failure. |
| [Daemon allocation](#allocation-buffers) | Keep Shenandoah’s adaptive buffers starting at 32 KiB. |
| [Module resolution](#cold-module-resolution) | Exclude one-shot module roots from the Truffle target cache. Keep Skyframe in charge of reuse. |
| [Loops](#comprehensions) | Specialize eligible range loops and list comprehensions. Standalone loops also consume ranges lazily. |
| [Disk-cache hits](#disk-cache-restores) | Keep per-reference checks. Make timestamp reuse an explicit experiment. |
| [Installation](#launcher) | Keep the original client checks. Verify reuse and repair. |

## Final package

In the [final run](daemon-candidate.json) (`finalbase`), the same macOS ARM64 binary and warmed TruffleCEL server ran 739 commands. Each case used `--experimental_fsvc_threads=200` first, then the new default of eight on this host. No startup option changed. Times include the client, edit and output validation. Counts and RSS cover the daemon.

| TruffleCEL, 200 → default | Median, ms | p95, ms | Mean daemon instructions, M | Median daemon RSS, MiB |
| --- | ---: | ---: | ---: | ---: |
| Unchanged | 44.38 → 39.62 | 56.93 → 50.55 | 283.14 → 196.53 | 224.16 → 226.27 |
| BUILD edit | 57.67 → 44.08 | 76.33 → 60.39 | 344.25 → 247.50 | 220.84 → 221.41 |
| Module edit | 51.38 → 41.85 | 59.80 → 49.88 | 341.33 → 249.07 | 224.36 → 227.80 |

Median time fell 10.7–23.6% and mean daemon instructions per command fell 27.0–30.6%. Sampled median RSS increased 0.6–3.4 MiB. We retained all outliers. The slowest BUILD and module edits at the new default took 1.08 and 1.10 seconds. Mean time improved 5.3% and 3.0% on those cases. The two-order comparisons below used the prototype.

## Comparing the prototypes

The experiments used three .17 builds. The earlier `banda-preview7-elide17` used 200 workers. The prototype `banda-preview7-skyframe` included the new worker limit, Truffle changes, relative installation lookups and disk-cache timestamp reuse. The final `banda-preview7-incremental` keeps the new worker limit and Truffle changes, restores the original launcher checks and makes timestamp reuse opt-in. The initial worker and allocation sweeps used the earlier executable.

[The candidate measurements](daemon-candidate.json) include binary hashes, round counts, means, maxima and daemon memory statistics. We ran the earlier Elide .17 executable (`oldbase`) then the prototype (`newbase`), each with default options and a fresh server warmed on the same TruffleCEL target. The table shows the earlier build → prototype. This compares all changes together. The earlier BUILD case was unusually noisy and had just 40 rounds.

| TruffleCEL | Median, ms | p95, ms | Mean daemon instructions, M | Median daemon RSS, MiB |
| --- | ---: | ---: | ---: | ---: |
| Unchanged | 43.22 → 42.08 | 56.53 → 51.06 | 290.98 → 192.36 | 233.53 → 219.77 |
| BUILD edit | 53.44 → 44.44 | 117.82 → 52.42 | 348.78 → 242.27 | 235.66 → 222.28 |
| Module edit | 63.24 → 47.99 | 87.63 → 70.77 | 336.32 → 252.87 | 236.56 → 226.58 |

The [daemon sampler](../../../../tools/codspeed/daemon_metrics.py) reads cumulative instructions and RSS around every 3 ms. Counts include background work between commands in each CodSpeed measurement window. They exclude warmup, symbolication and client instructions. RSS is a median of time samples. A busy host can delay a sample and miss a short peak. The longest gap for each case is in the data.

### Isolating the worker setting

The [worker runs](daemon-candidate.json) compare `--experimental_fsvc_threads=200` with the new default in one warmed daemon per workload. Each case ran in two orders, first 200 then default and then the reverse in another daemon. Each cell gives the percentage reduction for the first / second run. A negative value means the default was slower.

| Case | Median | p95 | Mean instructions per command |
| --- | ---: | ---: | ---: |
| TruffleCEL unchanged | 10.1% / 39.2% | 9.8% / 70.3% | 31.0% / 31.5% |
| BUILD edit | 5.4% / 27.3% | −4.6% / 25.8% | 26.5% / 23.6% |
| Module edit | 24.4% / 14.0% | 29.2% / 19.1% | 27.7% / 27.3% |
| C++ unchanged | 25.1% / 21.8% | 7.4% / 61.3% | 17.9% / 22.6% |
| 12,800-file glob | 15.1% / 25.7% | 20.5% / 45.6% | 17.0% / 17.6% |

The TruffleCEL instruction reductions repeated across both orders. Latency varied substantially on this shared machine. For example, unchanged builds with 200 workers had p95 times of 54.73 and 158.42 ms. The first C++ case in each run had only 18 and 12 measured rounds respectively, so treat the p95 figures with caution. The worker change alone did not consistently reduce RSS. The smaller footprint in the whole-image comparison needs further testing.

## Selecting the filesystem worker limit

The Bazel client connects to the same server on each warm build. Skyframe can reuse the analysis but it still checks the filesystem. The [earlier command trace](../memory/diag-new.json) put the longest gap inside the scan for 177 of 180 commands. Foreground profiles showed repeated platform thread creation in that path. The pool belongs to a single scan.

We changed only `--experimental_fsvc_threads` in the [initial worker sweep](daemon-selection.json). The control used the earlier image's default of 200. The table shows reductions with eight workers. Each run grouped the measurements by setting. The repeat reversed the order of the main comparisons. Positive values mean shorter times.

| Case | Median, first / repeat | p95, first / repeat | Mean, first / repeat |
| --- | ---: | ---: | ---: |
| TruffleCEL unchanged | 22.3% / 11.3% | 29.1% / 16.4% | 23.5% / 12.4% |
| BUILD edit | 13.2% / 8.5% | 11.1% / 1.3% | 12.5% / 9.8% |
| Module edit | 13.4% / 12.9% | 11.5% / 12.3% | −2.1% / −17.6% |
| C++ unchanged | 21.4% / 7.6% | 21.9% / 7.2% | 20.3% / 8.8% |

Three module edits took over 30 times the eight-worker median. A follow-up recorded outliers with 200 and 32 workers too. Its daemon logged two timestamp-granularity waits naming the edited module. We could not match each wait to a specific round. All observations remain in the aggregates and Bazel's timestamp guard stays enabled.

The [new default](../../filesystem.patch) uses Bazel's host CPU estimate capped at eight. Numeric overrides remain uncapped. Use `--experimental_fsvc_threads=200` for a control on the new image. The [option tests](../../FilesystemThreadsTest.java) cover hosts with 1, 2, 8 and 64 CPUs. The [invalidation test](../../check-filesystem) checks file additions, removals, renames, symlinks, loaded modules and switching off `--watchfs` on one daemon.

### Watching on macOS

On a local macOS volume the native server sometimes returned the old glob result for a completed rename. The directory contained only `b.txt`, but the next build succeeded with `a.txt`. A second test image waited for FSEvents startup and flushed the stream synchronously. It reproduced the same error. The server logged a sequential view with an empty change list. A short run could miss the bug.

The [packaged fallback](../../darwin-scan.patch) lets Bazel check the filesystem when it requests a diff on macOS. The [stress test](../../check-filesystem) then passed 300 cycles in a single daemon. Each cycle renamed a file, recreated the old name and deleted the new name. All 900 immediately following builds saw the expected files, without sleeps or retries. The daemon log confirmed scans and no sequential watcher views. This result covers macOS ARM64. Linux keeps its inotify path.

## Allocation buffers

With the eight-worker limit in place, we repeated the [allocation experiment](daemon-selection.json) in 32, 8, 8, 32 KiB order on the earlier .17 image. Each run used a fresh server. The table gives the range across the two runs per setting. Counts are differences in cumulative daemon instructions over the measured rounds divided by the number of rounds. RSS is the median observed during the same window.

| Case | 32 KiB, M instructions | 8 KiB, M instructions | 32 KiB, MiB RSS | 8 KiB, MiB RSS |
| --- | ---: | ---: | ---: | ---: |
| Unchanged | 192.1–192.6 | 189.6–190.3 | 223.7–224.7 | 225.1–225.4 |
| BUILD edit | 242.0–245.6 | 233.3–235.6 | 226.7–227.1 | 227.0–227.9 |
| Module edit | 241.2–242.2 | 233.9–237.0 | 231.0–232.6 | 231.5–241.0 |

Smaller buffers saved some instructions. The [earlier 12.2% reduction](README.md#smaller-initial-allocation-buffers) used the upstream 200-worker limit. Here RSS did not improve consistently. One run overlapped JVM fixture preparation. We retained the 32 KiB initial size and adaptive resizing.

## Cold module resolution

A [JVM trace](module-roots.json) counted top-level resolver function identities across three commands in the [module fixture](../../../bazel/check-workspace). The first query ran 159 `MODULE.bazel` programs. A subsequent build ran 157 more, each with a new identity. An unchanged build ran none. Those 316 programs would each enter a cache with room for 512 entries. The trace did not measure how much heap they retained.

Banda now runs each such top level through a fresh Truffle target. Skyframe still owns the module graph. The target cache can retain reusable rule and macro bodies. The resolved evaluator also builds child arrays directly on a cache miss and specializes local range loops and single-clause list comprehensions. The JVM comparison matched stock Bazel's graph, artifacts, failure locations and 619 evaluation steps with workspace mode, extension-only mode and the evaluator disabled.

### Fresh server measurements

[The cold cases](../../../../tools/codspeed#daemon-experiments) start the server in the foreground, issue one build, validate the result and shut down. They reuse the installation, repositories and disk outputs. Each sample starts with an empty in-memory graph.

| Evaluator | Previous → prototype median, ms | Rounds, previous / prototype |
| --- | ---: | ---: |
| TruffleStar workspace | 1,066.58 → 1,207.95 | 7 / 6 |
| TruffleStar without compilation | 552.52 → 1,195.38 | 6 / 4 |
| Built-in | 569.18 → 905.19 | 9 / 6 |

The prototype ran first. Every median regressed in this run, including the built-in control. The host reported memory pressure during the comparison. With so few rounds on a busy machine we cannot separate changes in the image from changes in load. Keep this as an open release check. Repeat on an idle host with alternating executables before adjusting compilation thresholds.

We repeated the comparison at lower host load, running the earlier executable first (`oldrepeat`) and the final package second (`finalcold`). Neither log reported memory pressure. Workspace mode is the default. Its median was essentially flat and its p95 was higher. The interpreter had a 3.61 second outlier. The built-in control also moved substantially between runs. These results do not justify a compiler policy change.

| Evaluator | Earlier → final median, ms | Earlier → final p95, ms | Rounds, earlier / final |
| --- | ---: | ---: | ---: |
| TruffleStar workspace | 437.39 → 440.44 | 503.67 → 557.24 | 15 / 12 |
| TruffleStar without compilation | 538.30 → 428.84 | 772.86 → 3,610.02 | 12 / 11 |
| Built-in | 535.35 → 432.04 | 604.13 → 559.59 | 11 / 15 |

## Comprehensions

The [loop workload](../../../../tools/codspeed/workspace/loop/loop.bzl) builds 4,000 lists of 100 integers and checks `loop_8394000`. For Banda we ran the workspace case of `--package loop` in a fresh batch process. For standalone TruffleStar we compared the two native profiling executables on the same input. Each pair used both orders. Values are median milliseconds, earlier → prototype.

| Process | First | Reverse |
| --- | ---: | ---: |
| Banda batch | 255.06 → 242.59 | 233.14 → 250.07 |
| Standalone TruffleStar | 73.84 → 38.61 | 38.19 → 34.28 |

Memory pressure continued during these runs. The batch difference changed sign. The standalone median improved both times but the size of the difference varied substantially. Separately, the [standalone tests](../../../../src/test/java/dev/trufflestar/StarlarkEngineTest.java) verify that a range with over two billion entries can exit after its first iteration without allocating the remaining elements.

## Disk-cache restores

[The tree benchmark](../../../../tools/codspeed/disk_tree.py) verifies actual disk-cache hits in separate daemons. Each sample deletes one output and restores a 512-file tree. The [experimental lookup](../../disk_cache) skips repeated timestamp updates within a tree. These are median milliseconds, per-reference checks → reuse.

| Contents | First | Reverse cases | Reverse server startup |
| --- | ---: | ---: | ---: |
| Identical | 251.93 → 306.10 | 301.75 → 384.07 | 198.40 → 210.07 |
| Unique | 257.48 → 309.36 | 266.92 → 389.53 | 209.28 → 223.50 |

Reusing timestamps reduced 4,097 updates to one in a [separate in-memory test](../../disk_cache/DiskCacheTreeTest.java). In the third run the daemon also retired 3.7% fewer instructions for identical contents and 0.4% fewer for unique contents. All six restore medians were slower with reuse, including when no digest repeated. The time difference varied substantially and the shortest case had only six rounds. We cannot attribute the whole difference to the lookup. We kept Bazel’s original per-reference behavior by default.

The recorded `default` cases used the experimental prototype with reuse enabled. The checked-in harness now sets the property explicitly for both daemons. macOS prevented the profiler from attaching to some protected helper commands such as `chmod`, `rm` and `sleep`. Their elapsed time remains in the disk and cold measurements.

## Launcher

In the prototype the Unix launcher opened the installation directory once and tried `fstatat` with relative paths. It still checked the installation key and member timestamps. The [installation test](../../check-installation) exercises reuse, corruption and repair. The TruffleCEL client profiles confirm use of the new path. We found 354 samples ending in `fstatat` on the prototype and none on the earlier package. This counts stack samples with a positive CPU delta across all launcher threads, including warmup. It does not count system calls.

For the isolated comparison we used two stripped clients with the same earlier server payload and checked the hashes of all 329 archive entries. Both used the same installation and ignored rc files. We measured `shutdown` on an idle output base and `info server_pid` on a different output base served by one running daemon. We verified the daemon PID before and after profiling. The repeat reversed launcher order.

| Command | First median, ms | Reverse median, ms |
| --- | ---: | ---: |
| Idle shutdown | 15.29 → 14.45 | 18.79 → 19.85 |
| Warm info | 19.60 → 21.90 | 23.40 → 22.95 |

Neither difference repeated in both orders. We removed the directory-relative check from the final client and kept the installation tests.

## Reproduction

The prototype and final build both used an Apple M1 instruction baseline, Elide LLVM 2026.12.5, ThinLTO, Shenandoah with a 32 KiB initial TLAB, `-O3` and the same locally trained PGO profile. Training did not exercise the optional file watcher. Native Image reported 15.64% applicability and 99.59% relevance.

The final native build still warned about deprecated URL protocol options in dependencies and could not automatically transform an array index scale in Netty’s shaded JCTools `UnsafeLongArrayAccess`. The packaged RPC checks passed with Bemo and TruffleData toggled independently. This run used the normal allocator and did not enable the optional native parser.

Use the [CodSpeed commands](../../../../tools/codspeed#daemon-experiments) with one output directory per run. For the initial sweep use the image hash in [the selection data](daemon-selection.json) and compare `--filesystem 200` with `--filesystem 8`. The TLAB runs used the same binary with `--filesystem 8` and `--tlab-kib 32` or `--tlab-kib 8`. Each collection kept all rounds. The p95 uses nearest rank. A time sample can miss a short RSS peak. Measurements on this local filesystem do not establish performance on remote mounts or other hosts.
