# Native Bazel 9.3.3-trufflestar.3 daemon checks

On December 14, 2026, the macOS arm64 candidate passed the native suite, command comparison and all seven [loopback remote scenarios](../remote/README.md). The EE build used advanced obfuscation, constant blinding and release symbol stripping. This local build used the standard C++ client and no PGO. CI also enables ThinLTO and PGO. Candidate SHA-256 was `8ba2f82d28dea8defa33123c80649213e0bc0dfeddb78b5e093cfefa31325253`.

[The RPC check](../check-rpc) verified a 24,000-byte response and a failing query across all four combinations. The daemon logs confirmed Bemo channel creation and TruffleData encoding in their respective modes. The [codec test](../RunResponseCodecTest.java) passed on macOS arm64 and in a Linux x86-64 JDK 25 container.

## Warm commands

This run showed no clear end-to-end speedup. Each cell shows median wall time in milliseconds with the first and third quartiles in parentheses.

| Bemo | TruffleData | `info server_pid` | `query --output=proto //:all` |
| --- | --- | ---: | ---: |
| Off | Off | 131.8 (128.9–138.4) | 229.6 (216.5–235.4) |
| On | Off | 133.3 (128.9–134.9) | 234.4 (227.1–247.8) |
| Off | On | 134.8 (128.3–136.7) | 229.0 (223.4–242.3) |
| On | On | 132.8 (129.6–136.7) | 233.6 (228.6–242.8) |

The fixture used an empty MODULE.bazel and 5,000 filegroups named `node_00000` through `node_04999`. Each mode ran in its own output base with `--ignore_all_rc_files` and `--max_idle_secs=180`. Each command ran four warm-ups and 20 measured rounds, shuffling modes each round with Python's `random.Random(42)`. Timings include client startup, Bazel work and capturing stdout and stderr through process exit. All query outputs were byte-identical at 3,583,893 bytes. Both opt-outs use the same binary and Netty version. This comparison does not isolate transport throughput.

## HTTP/2 initialization

An obfuscated control image failed when Netty's leak detector looked for a literal `<clinit>` frame. A focused EE test requested the HTTP/2 connection preface and constructed a frame writer. It passed with reflection registration and separately with a thread-local substitution. The release uses [two registrations](../metadata.py) to preserve Netty behavior. The final rename map confirmed that both initializers retained their names.
