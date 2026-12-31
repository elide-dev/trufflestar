## Native Bazel benchmarks

Darwin · arm64 · Apple M5 Max

Bazel 9.4.0 · release

Wall time range and medians from 8 trials. A dash marks missing counters.
Batch mode reports its single process under Server. RSS peaks are sampled.

### Post-GC RSS (MiB)

Medians across trials. Each trial uses the higher sampled peak of its two builds.
Post-GC RSS measures the server after a confirmed collection and 12 seconds idle. Before GC and At return bracket the untimed `bazel info` request. RSS change after GC is Post-GC RSS minus Before GC for the same daemon.

| Configuration | Post-GC RSS | Peak RSS | Before GC | At return | RSS change after GC |
| --- | ---: | ---: | ---: | ---: | ---: |
| Stock, daemon | 382.65 | 496.40 | 409.08 | 411.69 | -29.70 |
| Banda, daemon | 144.39 | 201.91 | 201.91 | 145.09 | -57.15 |
| Banda interpreter, daemon | 141.53 | 194.40 | 194.40 | 142.30 | -53.74 |
| Baseline 1, daemon | 147.10 | 293.55 | 211.58 | 146.39 | -64.62 |

### Cold build

| Configuration | Median (ms) | Min (ms) | Max (ms) | Server instructions (M) | Server peak RSS (MiB) | Client instructions (M) | Client peak RSS (MiB) |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| Stock, daemon | 5,855.10 | 5,626.17 | 10,179.10 | 62,055.23 | 496.40 | 177.67 | 16.91 |
| Banda, daemon | 4,572.07 | 4,426.06 | 8,598.05 | 7,651.96 | 201.53 | 92.92 | 15.41 |
| Banda interpreter, daemon | 4,562.20 | 4,468.70 | 8,820.88 | 7,202.37 | 193.58 | 92.65 | 15.47 |
| Baseline 1, daemon | 4,551.82 | 4,463.62 | 8,714.45 | 6,107.33 | 293.55 | 92.08 | 15.41 |

### Unchanged build

| Configuration | Median (ms) | Min (ms) | Max (ms) | Server instructions (M) | Server peak RSS (MiB) | Client instructions (M) | Client peak RSS (MiB) |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| Stock, daemon | 65.88 | 62.98 | 68.90 | 2,234.29 | 424.59 | 163.11 | 16.54 |
| Banda, daemon | 20.06 | 19.27 | 22.74 | 179.64 | 201.91 | 73.42 | 13.64 |
| Banda interpreter, daemon | 19.87 | 19.35 | 21.10 | 180.37 | 194.40 | 73.55 | 13.66 |
| Baseline 1, daemon | 19.97 | 18.95 | 21.03 | 178.72 | 211.58 | 73.29 | 13.65 |
