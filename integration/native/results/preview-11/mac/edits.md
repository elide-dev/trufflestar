## Native Bazel benchmarks

Darwin · arm64 · Apple M5 Max

Bazel 9.4.0 · TruffleCEL

### Post-GC RSS (MiB)

One sample per configuration. Peak RSS spans all timed edit cycles.
Post-GC RSS measures the server after a confirmed collection and 12 seconds idle. Before GC and At return bracket the untimed `bazel info` request. RSS change after GC is Post-GC RSS minus Before GC for the same daemon.

| Configuration | Post-GC RSS | Peak RSS | Before GC | At return | RSS change after GC |
| --- | ---: | ---: | ---: | ---: | ---: |
| stock | 477.31 | 480.27 | 475.66 | 477.55 | +1.66 |
| default | 126.86 | 168.58 | 168.17 | 126.56 | -41.31 |
| interp | 124.00 | 167.98 | 167.25 | 127.80 | -43.25 |
| jit | 133.52 | 176.14 | 175.92 | 133.25 | -42.41 |
| baseline | 129.20 | 326.91 | 326.88 | 131.66 | -197.67 |
