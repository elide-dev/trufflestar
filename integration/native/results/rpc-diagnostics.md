# Warm daemon RPC diagnostics

[Reproduction](../README.md#diagnose-unchanged-builds) uses the glibc [verified executable](https://github.com/elide-dev/trufflestar/actions/runs/49217583709) from 973f6d9 on linux-amd64-hwbench. SHA-256 was `5e586336f56b86c72fce2a0615acf3ca60b3806d3af947b11e2479affaf98c99`. The sample builds the same C++ target twice per daemon and verifies that the second build performs no actions. The client debug and server profile options add overhead, so keep these samples out of performance baselines.

| Hardware run | Warm builds | Observations above 100 ms |
| --- | ---: | --- |
| [Client and server phases](https://github.com/elide-dev/trufflestar/actions/runs/49229102947) | 45 | Interpreter trial 7 took 733.620 ms. Build success arrived at 31.414 ms. |
| [gRPC API tracing](https://github.com/elide-dev/trufflestar/actions/runs/49229435739) | 45 | None |
| [gRPC tracing and counter control](https://github.com/elide-dev/trufflestar/actions/runs/49229625458) | 90 | JIT trial 24 took 631.981 ms. Build success arrived at 29.998 ms. |
| [Command thread correlation](https://github.com/elide-dev/trufflestar/actions/runs/49230106946) | 90 | Interpreter trials 12 and 18 took 785.854 and 731.229 ms. |

On JIT trial 24 the server profile recorded the complete-build phase at 25.328 ms relative to command initialization. Client measurements use a separate clock relative to process launch. The client connected at 4.031 ms. After the success message its main thread was in `ep_poll` at all six samples from 101 to 606 ms. The last `RECV_STATUS_ON_CLIENT` operation began at 631.329 ms, followed by completion queue destruction at 631.346 ms and process exit less than 1 ms later. This places the delay after the success message and before the client finished receiving the RPC stream. These measurements alone cannot distinguish server cleanup from message delivery. They also do not establish the cause of the older musl samples.

## Timestamp wait

The [two correlated traces](rpc-outliers.json) locate the delay inside Bazel. Trial 12 reported success at 33.537 ms and started the final status operation at 785.237 ms. The server logged a 752 ms gap ending in `TimestampGranularityMonitor.waitForTimestampGranularity`. Trial 18 reported success at 28.966 ms and reached the final status at 730.549 ms. The corresponding server gap was 701 ms. Both command threads finished before the client exited.

[Bazel's timestamp monitor](https://github.com/elide-dev/bazel/blob/b592da4fc035ac04d163aa8700b594793edadba5/src/main/java/com/google/devtools/build/lib/util/io/TimestampGranularityMonitor.java#L128-L198) waits when a dependency timestamp matches command start rounded down to a whole second. It checks every 50 ms until 50 ms beyond the next second boundary. This prevents a subsequent edit with the same coarse timestamp from silently reusing stale results. The log gaps include adjacent work and are consistent with 15 and 14 sleep intervals. Keep the guard enabled and retain these samples in tail statistics. The exact input triggering the guard was not recorded.

## Counter integrity

The [first musl attempt](https://github.com/elide-dev/trufflestar/actions/runs/49177208838/attempts/1) reported an unavailable or reset server instruction count. It did not retain the enabled and running times needed to identify the cause. On hwbench, a deliberate stopped-process control produced one event with zero instructions and 0 ns running. The sampler rejected it and all 90 real cold/warm pairs in that run had complete counters. The control reproduces one failure mode. It cannot retrospectively identify the earlier failure.

The sampler now distinguishes zero counts with and without scheduled time, multiplexing, attachment errors and read errors. Missing data fails the required-metrics job. The reporting tool rejects diagnostic and incomplete runs. The [fast checks](../../../tools/check-bench) exercise those rejection paths without requiring a hardware runner.
