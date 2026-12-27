# One-shot gzip on Bazel traces

This optional Apple Silicon microbenchmark compares the JDK and Bemo on complete, in-memory traces. It includes startup, reading and inflating the five inputs once, and 100 passes over them. The first pass also inflates each result and checks its bytes. A launch produces 500 independent gzip members. Bazel's streaming trace writer and disk writes are outside this comparison.

| Case | Compression |
| --- | --- |
| `jdk6` | JDK `GZIPOutputStream` at its default level |
| `bemo6` | Bemo at level 6 |
| `jdk1` | JDK at level 1 |
| `bemo1` | Bemo at level 1 |

Each member gets a fresh stream or encoder. The Bemo cases include owner and buffer allocation, copies into and out of native memory, and checks for successful release. Compare the compressed byte counts alongside the profiles.

## Prepare and check

Use the [optimized build prerequisites](../README.md#optimized-build) on macOS ARM64. Set `ELIDE_TOOLCHAIN` to the extracted Elide LLVM prefix. The script uses the pinned Elide EE JDK and [Bemo dependencies](../rpc.lock.json), Shenandoah, `-O2`, the M1 CPU target and ThinLTO. To reuse an already extracted copy of the same JDK, add `--jdk "$JDK"` pointing at its `Contents/Home`.

Supply exactly five local Bazel `.json.gz` profiles, each at most 256 KiB uncompressed. For example, from the repository root, capture five unchanged builds after warming up the target.

```sh
mkdir -p dist/gzip-traces
bazel build //examples/package:book
for i in 1 2 3 4 5; do
  bazel build --profile="$PWD/dist/gzip-traces/$i.json.gz" //examples/package:book
done

integration/native/gzip/benchmark --toolchain "$ELIDE_TOOLCHAIN" \
  --output dist/gzip-cases dist/gzip-traces/[1-5].json.gz
```

Preparation copies the traces into a new private directory, verifies all four round trips for every trace and writes `codspeed.yml`. It prints the plain and compressed byte counts for one pass. No timing or upload runs during preparation. To check another corpus, use `--binary dist/gzip-cases/gzip-probe` in place of `--toolchain` and select a fresh output directory.

## Profile locally

```sh
codspeed run --mode walltime --enable-profiler --skip-upload \
  --config dist/gzip-cases/codspeed.yml
```

Use the same five files in the same order when comparing runs. Trace sizes and contents vary by workspace. Keep the inputs, output directory and profiles local because traces can include paths and command arguments. Remove the staged copies when finished.
