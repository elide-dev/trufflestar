# TLS on loopback

This optional Apple Silicon experiment compares Netty’s JDK provider with Bemo’s Rustls client in a single Native Image executable. Both use Netty’s NIO channel and `SslHandler`. Bemo calls the pinned static library through its generated Myna bindings. Banda continues to use its JDK TLS provider.

## Check both clients

Use the [optimized build prerequisites](../README.md#optimized-build), the OpenSSL CLI and Python 3.10 or newer with TLS 1.3 and ALPN. From the repository root, point `ELIDE_TOOLCHAIN` at the extracted Elide LLVM distribution.

```sh
integration/native/tls/benchmark --toolchain "$ELIDE_TOOLCHAIN" --output dist/tls-probe
```

The builder uses the pinned Elide EE JDK, [Bemo and Netty dependencies](../rpc.lock.json), Shenandoah, the M1 target, `-O2` and ThinLTO. Add `--jdk "$JDK"` to reuse the same JDK’s `Contents/Home`. By default the script runs only correctness checks.

The listener binds to `127.0.0.1` on an ephemeral port. The fixture generates a private test CA and a server certificate with that IP address. Each client must negotiate TLS 1.3 and `h2` with the explicit trust root, exchange the HTTP/2 connection preface and SETTINGS, and reject both a wrong authority and a certificate signed by an unrelated CA. The server also checks each outcome. Temporary certificates and keys are removed on exit.

To test the actual packaged gRPC client, run [check-tls](../check-tls) against a Banda executable. It also covers mutual TLS and a peer without HTTP/2 ALPN.

## Compare both orders

```sh
integration/native/tls/benchmark --binary dist/tls-probe/tls-probe \
  --output dist/tls-comparison --profile both
```

The script repeats both clients’ checks before starting CodSpeed in walltime mode with `--skip-upload`. The forward order runs the JDK first. The reverse order runs Bemo first. Each profile goes into its own subdirectory of the new output directory. To run one order, use `--profile forward` or `--profile reverse`.

Each measured process starts one event loop, loads one explicit CA and creates one client context. It opens 96 fresh TCP connections to the same Python SSL peer. Both clients use TLS 1.3 with `TLS_AES_128_GCM_SHA256`. The peer disables session tickets and fails the check if any session resumes. Each connection negotiates `h2` and exchanges the same short preface and SETTINGS. Bemo’s context must reach zero references and its workload must have zero charged bytes before release.

The result includes startup, setup, loopback I/O, handshake and cleanup. The peer runs outside the measured process, but its response time contributes to walltime. This experiment does not measure a full gRPC request, steady-state throughput, or a remote build. It uses explicit CA certificates and cannot establish equivalence with custom JDK trust policies.
