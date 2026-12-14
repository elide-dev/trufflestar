# Native project checks at 973f6d9

The macOS arm64 executable at [973f6d9](https://github.com/elide-dev/trufflestar/commit/973f6d911161b304e6d0877d0842ceb2a21b33d7) ran the [ordered project check](../check-projects) on clean archives. Stock runs used each repository's pinned Bazel. Native Bazel 9.3.3 used the workspace selector, the original HotSpot settings and default BuildBuddy compute. For Komodo both runs omitted the two routing headers from the remote profile. The native client warned about G1 selection, periodic collection and compact headers. The stock launcher used Zulu 25.38.109.0.

| Repository | Revision | Stock Bazel | Matching query entries | Native tests with result cache disabled |
| --- | --- | --- | ---: | --- |
| trufflecel | b2d861b | 9.3.3 | 223 | [96 passed](https://app.buildbuddy.io/invocation/34e4a282-11fa-41b3-b7ec-4c5f2545b83c) across `//...` |
| truffledata | 1fb81a7 | 9.2.0 | 869 | [2 passed](https://app.buildbuddy.io/invocation/92c2bd90-e8be-4834-8854-f30188877b72) for `//tests:test` and `//tests:compiled` |
| komodo | a5c2f10 | 9.3.2 | 40,288 | [3 passed](https://app.buildbuddy.io/invocation/b5d5bfcd-9be8-4d3a-b5ef-210ca6d6d155) for `//komodo:test_smoke` |

The whole-tree queries compared label and rule kind byte for byte. Build action cache hits were allowed. These runs measure correctness. Timing would depend on cache state and the trace flag.

## Full truffledata run

The follow-up `test --jobs=12 //...` passed all 104 test labels on [stock Bazel](https://app.buildbuddy.io/invocation/cd088c99-743a-484e-8ccf-74da3667c28b) and [native workspace mode](https://app.buildbuddy.io/invocation/9086868f-0221-4565-9aa8-1fb76a767ae0). The sorted lists matched exactly. Each run executed 102 tests and reused the two focused results listed above. The native run had function tracing disabled. Both analyzed 663 targets in 527 packages and configured 39,911 targets. The native run recorded 2,148 remote action cache hits, versus 1,363 for stock. Elapsed times are not a fair performance comparison.

Counting each test once per repository gives 203 passes across the three projects. Only the smoke suite was executed in Komodo.

## Test analysis

The separate `--analyze-tests` run compared unique labels from JSON build events under `build --nobuild --build_tests_only`. Stock and native agreed on 95 configured labels in trufflecel, 104 in truffledata and 413 under `//komodo/...`. Configured target labels and individual test executions are different measures.

On Komodo, both frontends loaded 860 packages and configured 40,505 targets. A separate `cquery 'tests(//komodo/...)'` failed under both evaluators. Bazel reported that `//src/native-linker/desugar:desugar_imports_test` was invisible to `//komodo:test_parser_linker` at komodo/BUILD.bazel line 114. No project sources were edited to bypass this failure.

## Linux sandbox and workers

The [glibc build](https://github.com/elide-dev/trufflestar/actions/runs/49217583709) and [static Elide musl build](https://github.com/elide-dev/trufflestar/actions/runs/49217589174) both passed the [worker check](../worker/check). Each build reported one process-wrapper sandbox action and one worker action on each of two invocations. Changing the input changed the result, retained the PID and incremented the request count. The Mac used the Darwin sandbox. Linux namespace isolation was not exercised on these runners.

The static check verified the client, server and embedded executables. The worker fixture ran in the build container with Python 3 and /bin/cp available. Arbitrary builds still require their declared tools and repository inputs. [Deployment notes](../README.md#sandbox-and-persistent-workers) cover registry, scratch image and profiler requirements.

| Platform | SHA-256 of native executable |
| --- | --- |
| macOS arm64 | `75082ccba59c27bde4cf74de7401409fa64bc2b2d6deb445f717e8628fe167ff` |
| Linux x86-64 glibc | `5e586336f56b86c72fce2a0615acf3ca60b3806d3af947b11e2479affaf98c99` |
| Linux x86-64 musl | `c289683058ded35769120c85ac1ad951981a246d3762ffe374202edd5f1bcd8a` |

## Exact-package benchmarks

Five-trial medians on linux-amd64-hwbench. The sample exercises a single selected BUILD package. No project timing comparison is implied.

| Linux variant | Daemon | Cold ms | Unchanged ms | Cold server RSS MiB | Unchanged server RSS MiB |
| --- | --- | ---: | ---: | ---: | ---: |
| glibc run | Stock | 1837.42 | 84.48 | 345.50 | 368.21 |
| glibc run | TruffleStar JIT | 540.42 | 31.00 | 364.07 | 378.61 |
| musl run | Stock | 1803.38 | 83.82 | 342.71 | 362.64 |
| musl run | TruffleStar JIT | 526.63 | 35.29 | 453.10 | 516.74 |
