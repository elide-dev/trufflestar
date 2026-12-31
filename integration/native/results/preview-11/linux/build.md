## Native Bazel benchmarks

Linux · x86_64 · AMD Ryzen Threadripper PRO 9965WX 24-Cores

Bazel 9.4.0 · release

Wall time range and medians from 9 trials. A dash marks missing counters.
Batch mode reports its single process under Server. RSS peaks are sampled.
Linux counts user instructions from counter attachment.

### Post-GC RSS (MiB)

Medians across trials. Each trial uses the higher sampled peak of its two builds.
Post-GC RSS measures the server after a confirmed collection and 12 seconds idle. Before GC and At return bracket the untimed `bazel info` request. RSS change after GC is Post-GC RSS minus Before GC for the same daemon.

| Configuration | Post-GC RSS | Peak RSS | Before GC | At return | RSS change after GC |
| --- | ---: | ---: | ---: | ---: | ---: |
| Stock, daemon | 353.62 | 364.20 | 350.31 | 355.21 | +4.18 |
| Banda, daemon | 144.09 | 201.46 | 201.46 | 144.48 | -57.38 |
| Banda interpreter, daemon | 139.59 | 198.00 | 198.00 | 139.87 | -58.19 |

### Cold build

| Configuration | Median (ms) | Min (ms) | Max (ms) | Server instructions (M) | Server peak RSS (MiB) | Client instructions (M) | Client peak RSS (MiB) |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| Stock, daemon | 1,936.46 | 1,923.78 | 1,980.14 | 41,476.61 | 343.25 | 2.06 | 12.86 |
| Banda, daemon | 479.40 | 471.30 | 484.03 | 4,221.05 | 201.15 | 1.65 | 11.57 |
| Banda interpreter, daemon | 477.39 | 473.45 | 486.13 | 4,157.34 | 197.71 | 1.65 | 11.55 |

### Unchanged build

| Configuration | Median (ms) | Min (ms) | Max (ms) | Server instructions (M) | Server peak RSS (MiB) | Client instructions (M) | Client peak RSS (MiB) |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| Stock, daemon | 81.26 | 71.17 | 86.87 | 1,668.89 | 364.20 | 16.55 | 12.77 |
| Banda, daemon | 12.75 | 11.53 | 15.55 | 76.99 | 201.46 | 11.43 | 11.48 |
| Banda interpreter, daemon | 12.59 | 12.08 | 13.70 | 77.04 | 198.00 | 11.44 | 11.47 |
