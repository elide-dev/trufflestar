# TruffleStar standalone instruction counts

The [CodSpeed workloads](../../../../tools/codspeed#standalone-evaluator) start a fresh native TruffleStar development CLI per launch. These tests exercise the standalone PEG frontend and guest nodes. [Banda](README.md) runs resolved Bazel programs in a persistent server.

## Measurements

**The range cache retired 5.7% fewer instructions on comprehensions and cut median time by 11.4%.** It used fewer instructions in all 60 pairs and finished first in 58. Median instructions on the other workloads changed by less than 0.1%. The [raw observations](cli-range.json) include all 480 measured launches and both executable hashes.

| Workload | Instructions, M | Median, ms | p95, ms |
| --- | ---: | ---: | ---: |
| Catalog | 78.62 → 78.61 | 10.80 → 10.95 | 11.74 → 11.91 |
| Comprehensions | 505.88 → 476.97 | 28.65 → 25.40 | 32.20 → 28.30 |
| Artifact index | 105.27 → 105.19 | 11.77 → 11.69 | 12.81 → 13.35 |
| Function calls | 430.96 → 431.16 | 23.16 → 23.18 | 25.69 → 26.29 |

The [SDK comparison](cli-16.json) held the evaluator constant and upgraded Elide .16 to .17. Median instructions changed by at most 0.2% and median time by less than 1% on every workload. The [cache plus arithmetic experiment](cli-small.json) increased comprehension instructions 8.5% and function call instructions 6.4% against its own .17 control. Comprehensions finished 4.0% sooner, but the cache on its own had better results on both metrics.

Each comparison alternated order for 60 pairs per workload on a shared Apple M5 Max after compilation finished. We used CE Native Image with Shenandoah, optimization level 2, local symbols and frame pointers. Each launch counted the entire process using Darwin `proc_pid_rusage`. The [harness](../../../../tools/bench-cli) checked exact stdout on every launch.

## What changed

In a local CodSpeed 5.8.3 recording on [Elide .17](https://github.com/elide-dev/graal/releases/tag/gvm-elide-25.7.0-elide.17), integer construction showed up repeatedly in range comprehensions. We compared two changes against the same unmodified .17 profiling executable.

* The [range change](../../../../src/main/java/dev/trufflestar/Sequences.java) keeps 256 immutable nonnegative integers, initialized once. Index arithmetic still uses a long. Truffle can compile the bounds check and array access. Only uncached values cross the boundary to `BigInteger.valueOf`. The [range test](../../../../src/test/java/dev/trufflestar/ValuesTest.java) crosses both cache bounds and checks a step large enough to overflow 32-bit intermediate arithmetic.
* A second candidate combined the cache with a signed 32-bit operand check on every integer addition. It computed eligible sums as longs and converted them back to arbitrary-precision integers. The extra checks cost more instructions. We kept the original `BigInteger.add` implementation.

We recorded both profiles with `codspeed run --mode walltime --enable-profiler --skip-upload`. We counted samples on the main `trufflestar_profile` threads with a positive CPU delta and a stack. The four workloads ran in each recording. Other compilation was active during these profiles, and the recordings have different sample counts. Use the counters for comparisons of work per launch.

| Sample condition | Before | Range cache |
| --- | ---: | ---: |
| Main thread with positive CPU delta and a stack | 16,035 | 14,700 |
| Leaf was `BigInteger.valueOf` | 639 | 49 |
| Same leaf with a comprehension on the stack | 576 | 0 |

The remaining samples include the 50,000-call workload, which iterates over indices well beyond 255. Zero samples in a recording does not prove there were no calls.

## Reproduce

To repeat the discarded arithmetic experiment, start from the range cache version. In `Numbers.binary`, replace the `Add` arm with a check that both operands have `bitLength() <= 31`. On success add their `longValue()` results and box through the same range cache. Otherwise call `a.add(b)`. Keep the conversions behind the existing Truffle boundary.

Build `//:trufflestar_profile` at `2733d58` for .16, `6f002e3` for .17 before the cache and `15dc111` for .17 with the cache. After each build, copy the executable to a distinct path. From the newest checkout, run the [paired CLI harness](../../../../tools/codspeed#standalone-instruction-counts) on the saved images.

```sh
tools/bench-cli --compare-profiles dist/cli16 dist/cli17 --runs 60 --json dist/cli-16.json
tools/bench-cli --compare-profiles dist/cli17 dist/cli-range --runs 60 --json dist/cli-range.json
```
