# SHA-256 on contiguous byte arrays

This optional Apple Silicon probe compares two ways to hash a complete Java `byte[]` in a single Native Image executable. The JDK path reuses a `SUN` `MessageDigest` and calls `digest(byte[])`. The AWS-LC path calls the public `SHA256()` function in Elide LLVM's static `libcrypto.a`. Each call pins the input and output for the duration of a normal Native Image C call. Both paths return a fresh 32-byte array.

Each process creates one input by repeating bytes 0 through 255. The loop changes the first byte on each call and prints the sum of one byte from each digest. Measurements include startup, input generation, calls and allocations. Compare the JDK and AWS-LC results within each row.

| Input | Calls per launch |
| --- | ---: |
| 64 B | 250,000 |
| 4 KiB | 16,384 |
| 1 MiB | 64 |
| 16 MiB | 4 |

The probe does not change Bazel's digest selection. It excludes file reads, streaming and action caching. Use [check-digests](../check-digests) for a separate offline check of actual Bazel input and output digests.

## Prepare and verify

Follow the [optimized build prerequisites](../README.md#optimized-build) on macOS ARM64. Set `ELIDE_TOOLCHAIN` to the extracted Elide LLVM prefix and `JDK` to the pinned Elide EE JDK's `Contents/Home`. The script checks for AWS-LC 5.19.0, builds with Shenandoah, `-O3`, the M1 target and ThinLTO, and keeps symbols for profiling.

```sh
integration/native/hashing/benchmark --toolchain "$ELIDE_TOOLCHAIN" \
  --jdk "$JDK" --output dist/hashing-cases
```

Preparation checks both implementations against Python's `hashlib.sha256` at 13 lengths from zero to 16 MiB. It also checks a three-call loop before writing `codspeed.yml`. To repeat those checks on an existing probe, replace `--toolchain` and `--jdk` with `--binary dist/hashing-cases/digest-probe` and choose a fresh output directory.

## Profile locally

```sh
codspeed run --mode walltime --enable-profiler --skip-upload \
  --config dist/hashing-cases/codspeed.yml
```
