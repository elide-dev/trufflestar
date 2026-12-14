# Incremental TruffleCEL workspace benchmark

[Hardware run](https://github.com/elide-dev/trufflestar/actions/runs/49230755610) on linux-amd64-hwbench with [all 360 observations](trufflecel-incremental.json). The host used an AMD Ryzen Threadripper PRO 9965WX and Linux 6.8.0-147-generic. [Build 973f6d9](https://github.com/elide-dev/trufflestar/actions/runs/49217583709) supplied the stock and native Bazel 9.3.3 binaries. The native glibc image used EE and PGO. The training project was a separate C++ example.

## Results

The native interpreter had the lowest median for BUILD edits. Native built-in led on unchanged and module edits. Forcing compilation of this small rule increased median module edit latency from 26.47 to 35.27 ms and instruction count from 129 to 223 million versus the interpreter. JIT median server RSS was nearly twice stock. Leave eager workspace compilation opt-in. The next experiment should measure repeated calls per module before choosing a compilation threshold.

| Change | Evaluator | Median ms | p95 ms | Max ms | Median user instructions M | Median peak server MiB |
| --- | --- | ---: | ---: | ---: | ---: | ---: |
| Unchanged | Stock | 40.66 | 51.11 | 72.83 | 298.8 | 384.72 |
| Unchanged | Native built-in | 23.09 | 34.80 | 35.99 | 114.6 | 676.84 |
| Unchanged | TruffleStar interpreter | 23.84 | 30.43 | 30.63 | 114.7 | 691.48 |
| Unchanged | TruffleStar JIT | 24.34 | 35.59 | 40.72 | 114.8 | 744.06 |
| BUILD edit | Stock | 48.64 | 66.32 | 84.62 | 540.0 | 384.87 |
| BUILD edit | Native built-in | 26.58 | 34.33 | 38.08 | 128.5 | 682.64 |
| BUILD edit | TruffleStar interpreter | 25.27 | 31.53 | 35.86 | 128.7 | 699.16 |
| BUILD edit | TruffleStar JIT | 27.22 | 37.06 | 38.91 | 128.8 | 750.00 |
| Module edit | Stock | 50.70 | 69.77 | 70.31 | 604.5 | 385.31 |
| Module edit | Native built-in | 25.98 | 35.37 | 35.75 | 128.4 | 690.15 |
| Module edit | TruffleStar interpreter | 26.47 | 36.51 | 37.08 | 128.8 | 705.95 |
| Module edit | TruffleStar JIT | 35.27 | 43.42 | 50.72 | 222.7 | 758.64 |

## Workload and limits

The [harness](../../../tools/bench_project.py) verifies a pinned [TruffleCEL archive](https://github.com/elide-dev/trufflecel/tree/b2d861b04420fa6640a98fe9a3390358fb4d76a7). In the temporary checkout, an [additional target](../../../tools/heldout/overlay.txt) consumes the real `ci_sources` filegroup and release version provider. A [small rule](../../../tools/heldout/ts_probe.bzl) writes the version, module marker and sorted input names. This measures incremental loading, analysis and a file-write action. A full Java compile, remote actions and tests are outside this workload.

Each evaluator runs 30 consecutive cycles in one primed daemon. Every cycle repeats the unchanged build, changes the version in BUILD while reusing the loaded module, then changes the module marker. The harness checks the same PID and exact output on every invocation. An untimed preflight checks module evaluation and reuse via function traces. The JIT configuration forces synchronous compilation only for `ts_probe.bzl` and requires Tier 2 compilation of the rule implementation. The interpreter control disables Truffle compilation. Both use workspace selection.

Times include client launch through exit with downloads disabled. p95 uses nearest rank. No tails were removed. User instructions sum client and server counts since attachment. RSS is the server peak sampled every 10 ms. The four modes ran sequentially in the order shown, so small differences require replication with rotated order. The sample excludes cold startup and cannot establish savings for a whole repository build.

## Replay

Select a successful main push with an unexpired verified binary artifact. The job downloads the pinned archive and requires complete counters. Its separate artifact is named `held-out-project`.

```sh
gh workflow run benchmarks.yml --ref main -f held_out=true -f verified_run_id="$BUILD_RUN_ID"
```
