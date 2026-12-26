# Profiling TruffleStar and Banda

The [standalone workloads](../../codspeed.yml) time a fresh evaluator process.
The [Banda runner](banda) measures a native Bazel invocation, including its
client. They exercise different Starlark implementations. Use the
[release benchmarks](../../integration/native/results/release.md) to compare
packaged executables on real projects.

Use CodSpeed CLI 5.8.3, Bazel 9.4.0 or Bazelisk, a C/C++ toolchain, Python 3
and `nm`. Run from the root of a TruffleStar checkout. On macOS install Bash
with Homebrew and put it ahead of /bin/bash in PATH. macOS prevents the
profiler from attaching through the protected system shell. On Linux use a host with systemd and access to perf counters.
Run `codspeed auth login` for [uploaded runs](https://app.codspeed.io/elide-dev/trufflestar).
Omit `--skip-upload` in the examples to upload measurements and profiles.
Check the repository and branch before uploading. Profiles can include
function names and local paths.

## Standalone evaluator

```sh
bazel --nohome_rc build --config=local //:trufflestar_profile
tools/codspeed/check
codspeed run -m walltime --enable-profiler --skip-upload
```

The CE image keeps local symbols and frame pointers. The check requires
named index-assignment code, exact results and a Tier 2 compilation. Each
sample includes startup, reading files, parsing, evaluation and printing.

| Workload | What it exercises | Result checked before profiling |
| --- | --- | --- |
| catalog | Loads, globbing and filegroups | Four exact filegroups |
| comprehensions | 4,000 lists of 100 items each | Sum of last elements is 8,394,000 |
| artifact index | 3,000 dictionary writes, key sort and lookup | 3,000 paths and final value 999 |

On macOS ARM64 the [paired CodSpeed runs](https://app.codspeed.io/elide-dev/trufflestar/runs/compare/6b3043c6a31980a71c7188ea..6b3044124d874160c9dd156e)
measured **201.3 ms to 14.3 ms** for the artifact index. The profile led from
indexed assignment through dictionary construction to repeated full-map copies.
The evaluator now detaches shared storage once and updates the owned map.
CodSpeed reported no significant change for catalog or comprehensions.
This result applies to that standalone fixture only.

A separate [comparison for lazy ranges](https://app.codspeed.io/elide-dev/trufflestar/runs/compare/6b304d475ef89180edb7f51b..6b304d5e5ef89180edb7f51e)
measured **32.4 ms to 29.0 ms** for comprehensions on the same Mac.
CodSpeed reported an 11.48% improvement and no significant change for the
other two cases. The first comparison during a concurrent native build was
inconclusive. The linked repeat ran after compilation. The range test also
checks that a guest step limit can interrupt a comprehension over 2,147,483,647
elements without materializing the input first.

The [workflow](../../.github/workflows/codspeed.yml) runs the three cases
on trusted main pushes and manual dispatch. It uses OIDC and enables the
walltime profiler. Keep runner versions and fixture inputs fixed across a pair.

## Banda

Start with the [verified Bazel archive](../../README.md#build-banda-from-source)
and the native [optimized build prerequisites](../../integration/native/README.md#optimized-build).
Set `ELIDE_TOOLCHAIN` to the extracted Elide LLVM prefix. Use a separate image to preserve symbols in the C++ client and AOT server.

```sh
integration/native/build-bazel --bazel-archive /tmp/bazel-9.4.0.tar.gz \
  --pgo --optimize-client --profiling --output dist/banda-profiling
tools/codspeed/banda --check-only
tools/codspeed/banda -- --skip-upload
tools/codspeed/banda --warm -- --skip-upload
```

Use `--binary PATH` to select another local Banda. Put CodSpeed flags after
`--`. For example, `tools/codspeed/banda --package json -- --skip-upload`
isolates the JSON pair. The wrapper checks results before sampling and runs
the executable directly from a fixed working directory.

* **Batch** copies the fixture into a temporary workspace and primes the
  module lockfile and registry cache outside measurement. This setup can
  need network access. Measured queries use a strict lockfile and a blocking
  downloader policy. Disabling repository downloads alone still allowed
  module registry requests in the initial profile. The manifest,
  loop and hot-function queries each compare workspace mode with Bazel's
  built-in evaluator. The JSON pair decodes 2,000 dependency records with
  the default decoder and with `-Dtrufflestar.json=false`. Only compare the
  decoders on an image that passes `integration/native/check-rpc` with native
  JSON enabled. This measures a whole query, including input construction,
  Starlark value conversion and startup. Batch bypasses gRPC.
* **Warm** builds the C++ sample once, checks its output, repeats the
  unchanged build and verifies the same server PID and executable output.
  The timer includes the response wait. The process profile covers the
  client. It cannot attribute work inside the detached server. Use
  [daemon tracing](../../integration/native/README.md#diagnose-unchanged-builds)
  for that. The fixture overlaps with PGO training.

For Linux AMD64 CI, dispatch [Native Bazel benchmarks](../../.github/workflows/benchmarks.yml)
on trusted main with `profile_banda` selected alone. The build job creates
a dedicated PGO executable with symbols. A separate hosted job verifies its
checksum, validates the eight batch cases and uploads profiles via OIDC.
The profiling artifact expires after one day. This path skips both the
release bundle and the hardware benchmark report. Warm profiling remains
a local command.

Use Shenandoah for the current SDK. The [G1 preflight](../../integration/native/README.md#optimized-build)
detects missing collector notifications on the tested .16 release. Reporting
a G1 comparison requires an SDK that can start the complete server.

For a change, run the same commands on both revisions on an otherwise idle
host. Compare the matching benchmark names in CodSpeed, inspect the named
frames in the flamegraphs and repeat noisy runs. Keep release measurements
separate because profiling retains symbols and disables EE obfuscation.

### macOS ARM64 measurements

On an M5 Max with 48 GiB running macOS 26.6.2, the
[offline batch profile](https://app.codspeed.io/elide-dev/trufflestar/runs/6b304daf5ef89180edb7f528)
used the Elide .16 EE Shenandoah PGO image with symbols and ThinLTO.
The first three rows compare evaluators. The last changes only the JSON
decoder. Each value includes a fresh process and one query.

| Query | Workspace (ms) | Built-in (ms) |
| --- | ---: | ---: |
| Manifest | 178.9 | 181.0 |
| Hot function | 190.9 | 188.4 |
| Comprehensions | 197.7 | 196.3 |
| JSON with the original TruffleData adapter vs Bazel | 181.8 | 182.5 |

The JSON flamegraph showed both the native parser and our conversion code.
The query measured too much unrelated work to distinguish their costs.
The [warm client profile](https://app.codspeed.io/elide-dev/trufflestar/runs/6b304dc7930494c4554f2149)
measured 33.9 ms for the unchanged C++ build. Most client time was spent
waiting for the daemon.

For the same C++ target, a separate [stripped binary comparison](https://app.codspeed.io/elide-dev/trufflestar/runs/compare/6b304dee5ef89180edb7f531..6b304e025ef89180edb7f536)
measured 34.0 ms for published Preview 6 and 30.8 ms for the local Preview 7
candidate. The [reverse-order repeat](https://app.codspeed.io/elide-dev/trufflestar/runs/compare/6b304e545ef89180edb7f547..6b304e415ef89180edb7f541)
measured 33.5 and 31.9 ms. CodSpeed classified the repeat as unchanged.
Both pairs predate the single-pass JSON adapter. This candidate retained
client frame pointers and reused a server PGO profile collected before
switching the native library archives to ThinLTO.
