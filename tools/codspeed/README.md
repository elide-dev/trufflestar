# Profiling TruffleStar and Banda

The [standalone workloads](../../codspeed.yml) time a fresh evaluator process.
The [Banda runner](banda) measures a native Bazel invocation, including its
client. They exercise different Starlark implementations. Use the
[release benchmarks](../../integration/native/results/release.md) to compare
packaged executables on real projects.

Use CodSpeed CLI 5.8.3, Bazel 9.4.0 or Bazelisk, a C/C++ toolchain, Python 3
and `nm`. Run from the root of a TruffleStar checkout. On macOS install Bash
with Homebrew. On Linux use a host with systemd and access to perf counters.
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

* **Batch** runs a fresh process against a primed installation. The manifest,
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

For an experimental G1 comparison, add `--experimental-g1` to the build command and choose `--output dist/banda-g1-profiling`. Repeat the runs with `--binary dist/banda-g1-profiling`. Keep both profiles. [Elide .16 requires platform-bound virtual threads with G1](../../integration/native/README.md#optimized-build), so this tests the combined runtime configuration.

For a change, run the same commands on both revisions on an otherwise idle
host. Compare the matching benchmark names in CodSpeed, inspect the named
frames in the flamegraphs and repeat noisy runs. Keep release measurements
separate because profiling retains symbols and disables EE obfuscation.
