# Standalone and embedding

[README](../README.md) · [How it works](how-it-works.md) · [Tools](tools.md)

TruffleStar runs without Bazel as a CLI, a native executable and a Java library. These modes use TruffleStar’s own parser and host, with [partial language support](#limits).

## Run the CLI

Use [Bazelisk](https://github.com/bazelbuild/bazelisk) as `bazel`. Bazel downloads the pinned JDK, so the examples run locally without a GraalVM installation or a remote build account.

```sh
bazel run //:trufflestar -- --package . examples/catalog                             # catalog through a loaded macro
bazel run //:trufflestar -- examples/package/BUILD.bazel examples/package/defs.bzl   # explicit files, in dependency order
bazel test //...
```

Add `--nohome_rc` and `--config=local` to build without your own Bazel settings or a remote account. The JVM targets use Java 21 sources and Bazel’s JDK 25 runtime.

In package mode, [PackageHost](../src/main/java/dev/trufflestar/PackageHost.java) finds `BUILD.bazel` or `BUILD`, resolves package-relative and workspace-relative `.bzl` loads and evaluates each module once. It supports load aliases, rejects private imports and cycles, and provides file-only `glob` with exclusions and subpackage boundaries. It records `filegroup` and `native.filegroup` calls. The explicit-file mode accepts modules supplied in dependency order.

Standalone packages support `print`, `struct`, `depset`, and ordered, mutable sets. A macro can capture a local variable in a lambda or a nested `def`. Use `--experimental_starlark_type_syntax` before the file or `--package` to accept annotations, type aliases, generic parameters and `cast` in loaded `.bzl` files. This parses annotations without evaluating or type-checking them. BUILD syntax stays unchanged. Like stock Bazel 9.4, the evaluator reports an error for experimental `isinstance()`.

```sh
bazel run //:trufflestar -- --experimental_starlark_type_syntax --package . examples/catalog
```

## Native Image

```sh
bazel build --config=local //:trufflestar_native
bazel-bin/trufflestar_native --package . examples/catalog
```

For a profile-guided executable, run `tools/compare --pgo` with the pinned EE builder. The build instruments a temporary CLI, evaluates a [training package](../tools/pgo/train.star) and checks the optimized output byte for byte. For an unprofiled EE control, build `//:trufflestar_native_ee`.

[MODULE.bazel](../MODULE.bazel) pins the Elide GraalVM SDK, matching Maven artifacts and the [GraalPython revision](https://github.com/elide-dev/graalpython/tree/23ef5824c8fed29d91145a3caf0f7aa77905685d). The optional `//:elide_jdk` (CE) and `//:elide_ee_jdk` (EE) targets select checksummed distributions for macOS arm64, Linux x86-64 or Linux arm64. The [Native Image rule](../native.bzl) builds with Shenandoah in the default SATB mode. Linking requires a local C toolchain. The standalone native CLI has been tested on macOS arm64.

For Maven Central artifacts, the [Bazel downloader](../bazel/maven-downloader.cfg) and the [native build](../integration/native/rpc.py) try [pkg.st](https://pkg.st/) first. The existing pins still determine which bytes the build accepts.

### Launch timings

Fresh process launches of the CLI on an Apple M5 Max. Each one starts the runtime, reads the files, parses, evaluates and prints.

| Workload | JVM launcher | Native Image | Native Image with PGO |
| --- | ---: | ---: | ---: |
| [Catalog](../examples/catalog/BUILD.bazel), two loads, a glob and four filegroups | 187.2 ms | 12.0 ms | 11.2 ms |
| Loop, 400,000 comprehension iterations | 202.4 ms | 28.6 ms | 39.9 ms |

[Twelve rotated launches per binary](../integration/native/results/release.md#standalone-cli) on an earlier build. PGO helped the catalog and hurt the loop, so keep the unprofiled build for loop-heavy packages.

Between `f0201e9` and `322b847`, median elapsed time in the [standalone profiling driver](../integration/native/results/instructions/launcher.md#standalone-trufflestar) fell **37.6% for comprehensions and 20.5% for function calls**. Catalog and artifact-index times were similar. Each comparison used 60 alternating pairs.

| Change | Effect on retired instructions |
| --- | --- |
| Compact ranges and a bounded call stack | 60.9% fewer on comprehensions, 9.1% fewer on calls |
| A `return` in a function body hands its value straight to the root | 19.7% fewer on calls |
| One flat array for the lexical parent and bound parameters | 2.9% fewer on calls |
| Skip private index writes inside compact range comprehensions | 30.9% fewer on the loop workload |

## Embed the engine

Add the following to a downstream `MODULE.bazel` and depend on `@trufflestar//:starlark` from a Java target.

```starlark
bazel_dep(name = "trufflestar")
local_path_override(module_name = "trufflestar", path = "/absolute/path/to/trufflestar")
```

The [example consumer](../integration/consumer/Consumer.java) calls `StarlarkEngine.execute(file, source, host)`. Each call enters a fresh Truffle context. The [host](../src/main/java/dev/trufflestar/StarlarkEngine.java) declares names, receives positional and keyword arguments with source locations and can supply either module source or previously loaded symbols.

- Host functions run synchronously on the caller’s thread.
- Calls receive read-only argument lists and keyword maps. Successful callbacks can mutate guest-created lists, dictionaries and sets inside them.
- Sets cross the Java boundary in iteration order. Ordinary Java results are read-only snapshots by default.
- A host that shares its containers must enforce their mutability. Implement `Host.setIterating` to prevent mutations during guest iteration, as the Bazel adapter does.
- The host owns all side effects and should discard incomplete results on failure. Evaluation errors carry locations and preserve host causes. Interruption propagates to the caller.

Pass `true` as the last argument to `StarlarkEngine.execute(file, source, host, true)` or `PackageHost.evaluate(workspace, packageName, true)` to enable experimental type syntax. Polyglot embedders can set the context option `starlark.TypeSyntax` to `true`. An explicit host binding takes precedence over the local package helpers.

## Examples

Each example is a fixture for a test, a benchmark or a walkthrough.

| Sample | What it contains | Where it is used |
| --- | --- | --- |
| [examples/catalog](../examples/catalog/BUILD.bazel) | A BUILD file with `glob` and exclusions, a list comprehension, an aliased `load` and an options dictionary | The quick start, the debugger walkthrough, MCP examples and parity checks against stock Bazel |
| [examples/macros](../examples/macros/catalog.bzl) | The `doc_group` macro and a [helper module](../examples/macros/filters.bzl) with sorting, filtering, `fail` and `native.filegroup` | Loaded by the catalog. Set a breakpoint here. |
| [examples/package](../examples/package/BUILD.bazel) | A legacy macro in the same package and list concatenation | Explicit-file mode of the CLI and query parity |
| [examples/buildbuddy](../examples/buildbuddy/BUILD.bazel) | One `genrule` that records the machine it ran on | A manual probe for remote execution |
| [integration/consumer](../integration/consumer/Consumer.java) | A separate Bzlmod module that depends on `@trufflestar//:starlark` | The embedding example and `tools/check-consumer` |
| [tools/codspeed/workspace](../tools/codspeed/workspace) | Loop, function-call, dictionary and JSON workloads with exact expected output | Standalone and Banda profiles |
| [tools/pgo/train.star](../tools/pgo/train.star) | A glob and a 128-library manifest across three platforms | Training the profile-guided standalone CLI |
| [tools/bench_sample.py](../tools/bench_sample.py) | A generated `rules_cc` workspace with a library and a two-source program | First build, unchanged build and memory. Also trains Banda’s profile. |
| [tools/heldout](../tools/heldout/ts_probe.bzl) | A rule staged in a pinned TruffleCEL checkout | BUILD and `.bzl` edit latency on a warm server, held out of training |
| [tools/upstream](../tools/upstream) | Brotli, Snappy, RE2, Abseil, Flogger, Dagger, TruffleCEL, Guice and Closure Compiler at pinned commits | First build, source edit and unchanged build on real libraries |

## Compatibility checks

```sh
tools/check-consumer
integration/bazel/check
tools/compare --native
tools/probe --verbose
```

The first two commands run an external Bzlmod consumer and compare the Bazel adapter against the installed Bazel server’s Starlark implementation. [The comparison](../tools/compare) uses Go 1.25+ to check both standalone packages against a [pinned starlark-go host](../tools/oracle/main.go) byte for byte. It checks the target and source labels separately against `bazel query --output=xml`. With `--native` it also checks the collector log and the result of 400,000 comprehension iterations under a small heap.

[The parser probe](../tools/ParserProbe.java) uses the [Go parser](../tools/oracle/corpus/main.go) to group 236 inputs. The final column counts files that pass TruffleStar’s static checks and produce a call target. **The probe never executes these inputs.** The separate [Go evaluation check](../tools/oracle/eval/README.md) executes 36 complete fixtures and reports the reason for each of the other 58 exclusions.

| Corpus and Go parse result | Inputs | Stock GraalPy PEG | Specialized PEG | Lowered |
| --- | ---: | ---: | ---: | ---: |
| Go evaluation fixtures, accepted | 94 | 38 | 92 | 70 |
| rules_mx BUILD.bazel and .bzl files, accepted | 90 | 90 | 90 | 24 |
| Go syntax fixtures, accepted | 13 | 10 | 10 | 7 |
| Go syntax fixtures, rejected | 39 | 17 | 17 | 0 |

[The build](../BUILD.bazel) specializes GraalPython’s generated parser by removing `assert` from its keyword table. This allows 54 additional evaluation fixtures to parse. Both PEG parsers also accept 17 inputs rejected by Go. [Frontend](../src/main/java/dev/trufflestar/Frontend.java) checks raw tokens before Python normalization and maps source positions.

To iterate against local [rules_mx](https://github.com/elide-dev/rules_mx/tree/18f8a1708d2e01929c97ede27e3453ba6883eafa) and GraalPython checkouts, adjust the paths as needed.

```sh
bazel test //:starlark_test \
  --override_repository=rules_mx="$(cd ../../rules_mx && pwd)" \
  --repo_env=RULES_MX_SUITE_GRAALPYTHON="$(cd ../graalpython && pwd)"
```

## Limits

The [side-by-side checks](../integration/bazel/check-features) require stock Bazel 9.4.0, native Banda and the standalone package host to agree on seven probes. These cover sets, printing, structs, depsets, lambdas, nested definitions and an annotated function with experimental type syntax enabled.

The standalone evaluator supports arbitrary-precision integers, floats, booleans, None, strings, lists, immutable tuples, dictionaries and sets. It handles arithmetic, comparisons, short-circuit logic, conditionals, loops, lambdas with lexical capture and functions with defaults, keyword-only parameters and argument expansion. Assignments and loops can unpack nested targets. Builtins include `enumerate`, `zip`, `int`, `reversed`, `min`, `max` and stable `sorted` with callable keys. List and dictionary comprehensions accept multiple generators and filters.

Indexing and slicing strings use Bazel’s UTF-16 code units. The [Go language specification](https://github.com/google/starlark-go/blob/master/doc/spec.md) uses byte offsets for strings, so generated comparisons of indexing and slicing use ASCII. Other dialect differences remain.

- Guest containers preserve aliases and cycles. Some cyclic comparisons differ from Bazel. Conversion of ranges preserves their bounds without allocating a list. Materializing a large result can still hit the guest size limit.
- The standalone host records local filegroups. Standalone depsets support all four traversal orders, require homogeneous, hashable elements, and enforce a 3,500-level depth limit and the guest traversal budget. Use Banda for Bazel providers, repository rules, toolchains and analysis.
- Workspace mode uses Bazel’s own parser, resolver and module loader. The [workspace tests](../integration/bazel/check-workspace) cover selected repositories, transitions, aspects and rules. They do not establish compatibility with every workspace or toolchain.
- Use trusted inputs. The standalone engine bounds call and load depth at 100 and counts host transfers across an evaluation. Hosts can override the default one-million-element budget with `maxHostElements()`. The [local package check](../tools/check-packages) covers aliases, exclusions, cycles, subpackages and links inside the workspace. It has no general memory quota.
