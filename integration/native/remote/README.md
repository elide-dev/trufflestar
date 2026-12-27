# Loopback remote execution check

Run from the checkout root with stock Bazel 9.4.0 available as `bazel` or via an absolute path in `BANDA_STOCK_BAZEL`, a native build, Python 3.10+, JDK 21+, OpenSSL with `req -addext`, `/bin/sh` and `/usr/bin/tr`. The Bazel installation and repository dependencies must already be available locally.

```sh
integration/native/remote/check dist/bazel-native
```

The [runner](check) compiles a [small gRPC service](Loopback.java) against the installed stock Bazel server JAR. That service runs in its own test process. The native client runs in workspace mode and must report execution of the [rule implementation](probe.bzl) in its TruffleStar trace.

Each client gets a temporary workspace, a separate in-memory cache and a TLS-only listener on an ephemeral port at `127.0.0.1`. The runner generates a self-signed certificate for that address. Builds ignore rc files, disable repository downloads and the disk cache, and use a fresh output base for each invocation. The only execution strategy is remote and local fallback is disabled.

The service implements the subset of the Remote Execution API used by this one action. It checks uploaded SHA-256 digests and accepts only the fixture's fixed command, input and output layout. It runs the command in a new directory with an empty environment and stores the resulting bytes. The runner checks the downloaded file and its digest, the action key, the service's execution and read records, and Bazel's process summary. This fixture is for local testing of trusted clients.

For the Build Event Service (BES), the runner checks the four lifecycle events in order. The service acknowledges consecutive messages on a single stream, checks the invocation UUID and exit code in the Bazel events, and requires both the last-message flag and stream completion. The untrusted-certificate case omits BES to isolate the execution connection.

## Recorded comparison

On 2026-12-14 UTC, stock Bazel 9.3.3 and `9.3.3-trufflestar-native` from `973f6d9` passed all seven scenarios on macOS arm64 (Darwin 25.6.0). The native binary's SHA-256 was `75082ccba59c27bde4cf74de7401409fa64bc2b2d6deb445f717e8628fe167ff`. The host used JDK 21.0.2 and OpenSSL 3.6.3.

| Scenario | Stock exit | Native exit | Service and output checks for each client |
| --- | ---: | ---: | --- |
| Empty cache | 0 | 0 | Miss, one execution, one download, action `75781f04360c…` |
| Fresh output base | 0 | 0 | Same action, one cache hit, one download, no execution |
| Changed input | 0 | 0 | Miss, one execution, new bytes, action `add368a16637…` |
| Denied output download | 34 | 34 | Cache hit, read denied, no fallback or output |
| Denied execution | 34 | 34 | Cache bypassed, execution rejected, no output |
| Untrusted certificate | 34 | 34 | TLS failed during capability discovery, no RPC reached the service |
| Denied event stream | 45 | 45 | Cache hit and correct output, upload failure propagated to client |

Both clients uploaded complete events for the first five scenarios, including the failed builds. In this run the stock streams contained 26 messages and the native streams contained 27. The check compares lifecycle and completion semantics, allowing progress counts and provider-specific TLS error text to differ. The action digests in the table are abbreviated observations. The runner compares the full digests from the two clients at run time.
