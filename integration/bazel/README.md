# Bazel package loading

This adapter targets [bazelbuild/bazel 9.4.0](https://github.com/bazelbuild/bazel/tree/ae695b6c4615882b8eb53c87ee9f324028f11776). TruffleStar executes every Starlark body in the workspace. You can select a separate PEG frontend for one BUILD file. Bazel supplies its existing package builder, globber, loaded modules, native rules and Starlark thread. The public TruffleStar library has no dependency on Bazel's Java implementation.

See [constrained BUILD evaluation](sandbox.md) for the opt-in GraalVM policy, its host boundaries and a test that also checks which Bazel sandbox ran the action.

## Which evaluator runs?

The [entry patch](resolved.patch) calls [TruffleStar](TruffleEvaluator.java) directly from `StarlarkFunction` after Bazel binds the arguments. It applies to the native server, the JVM overlay and the source build. TruffleStar handles all statements, expressions and nested calls. Guest failures propagate once, including when a host call has already mutated a package.

| Entry point | TruffleStar frontend |
| --- | --- |
| Banda or the JVM overlay | Resolved Bazel syntax for the entire workspace, including external repositories and analysis callbacks |
| `--host_jvm_args=-Dtrufflestar.package=//app` | PEG for the matching BUILD through the [Bazel host adapter](BazelBuildEvaluator.java). Resolved syntax for loaded modules and all other packages |
| Standalone CLI or VS Code **Debug Current File** | PEG with the local host |

The old `trufflestar.workspace` and `trufflestar.bzl` selectors have no effect. An unmatched package name leaves every file on the resolved path. For an independent reference use stock Bazel. The [Preview 8 guide](https://github.com/elide-dev/trufflestar/tree/v9.4.0-trufflestar.8/integration/bazel) documents that release’s older switch.

The integration retains Bazel’s runtime interfaces. The thread loader supplies a module for `load`, the argument processor binds evaluated arguments, and the value operations in `EvalUtils` handle host operators, indexing and iteration guards. Bazel owns native builtins, rules, Skyframe, and action execution. None of these interfaces receives a guest subtree to interpret.

### Compare features locally

Use a stock Bazel 9.4.0 executable and a separate native Banda binary. The [probe](check-features) builds a disposable workspace, checks the result of each query and requires a TruffleStar trace for both the BUILD body and loaded function. It also checks that `print` fires once. Only the typed case enables `--experimental_starlark_type_syntax`.

```sh
bazel build --config=local //:trufflestar
integration/bazel/check-features --stock /path/to/stock/bazel --banda dist/bin/bazel
```

The probe requires matching target names on all three paths. Each row runs through a BUILD file that loads a macro.

| Loaded `.bzl` feature | Expected target name |
| --- | --- |
| `str(len(set([s, s])))` | `1` |
| `struct(field = s).field` | `hello` |
| `str(len(depset([s]).to_list()))` | `1` |
| `print(s)` followed by `return s` | `hello`, with one print |
| `(lambda x: x)(s)` | `hello` |
| Nested `def` with a saved default and a reassigned capture | `hello_world` |
| Function annotations, a type alias, a generic identity function and `cast` | `hello` |

Standalone type syntax is opt-in and skips type checking. Put `--experimental_starlark_type_syntax` before `--package` or the BUILD filename. The exact-package adapter uses its own predeclared names and value conversions. Use [check-query](check-query) for that path.

## Workspace execution

Use the startup flags before the command. Changing a startup flag starts a new server. The optional trace prints the defining file and function on every resolved invocation, which can be very verbose.

```sh
dist/bazel-native test //...
dist/bazel-native --host_jvm_args=-Dtrufflestar.trace=true query //examples/...
integration/bazel/check-workspace --binary dist/bazel-native
integration/bazel/check-workspace --source /tmp/bazel-9.4.0 --project /path/to/rules_mx --project . --bazel-corpus /tmp/bazel-9.4.0
```

TruffleStar runs resolved functions regardless of filename. This includes BUILD files, extension initializers, macros, transitions, aspects, repositories, MODULE.bazel, REPO.bazel and both file and inline `cquery` formatters. A Skyframe cache hit can skip evaluation.

[ResolvedProgram](../../src/main/java/dev/trufflestar/ResolvedProgram.java) retains up to 512 targets by resolver function identity. Nodes retain resolved syntax, local slot numbers and immutable string and numeric literals. A changed Skyframe program gets a new identity. Every invocation reads the current frame, including after a reassignment. The backend executes control flow, comprehensions, calls, collection construction, operators and reads with Bazel values. It handles integer addition through Bazel’s arbitrary-precision arithmetic and evaluates both operands of `name += value` in order. Closure nodes evaluate defaults at definition time and capture live cells. Assignment nodes evaluate the receiver and key of a compound target once, before evaluating the right side. Top-level writes notify Bazel’s export hook, preserving function and rule identity. There is no retry after guest execution starts.

Top-level `MODULE.bazel` programs get a fresh Truffle target outside this cache. Skyframe owns module resolution. A registry walk therefore leaves room for reusable functions. The evaluator builds child arrays directly when it lowers a new program. For a loop or an unfiltered single-clause list comprehension over an immutable Bazel range, Truffle can compile indexed iteration and direct local-slot writes. For other iterables the same evaluator binds each item, recursively unpacks targets and releases iteration guards even on early return. Both paths evaluate the iterable expression once.

The [expression nodes](TruffleEvaluator.java) count logical steps before executing an operator or returning a literal. TruffleStar counts unbound reads and attaches the identifier location to the error. Integer addition checks the current operands on every call. Two 32-bit operands use a widened sum in the compiled graph. Wider inputs cross a small `@TruffleBoundary` because Native Image excludes `BigInteger` arithmetic from runtime compilation. A Myna cell is useful when calling a native library, as in [TruffleData JSON](../native/README.md#daemon-transport-and-serialization). Local variable reads and arithmetic have no native import to bind.

[ResolvedProgramTest](ResolvedProgramTest.java) runs in two isolated JVMs. One uses the original server JAR. The other uses a [filtered JAR](../native/server_jar.py) with Bazel’s `Eval` and original `StarlarkFunction` class families removed, plus the patched function and TruffleStar nodes. Each process rejects a classpath containing the other evaluator. The check compares values, debugger events, loader and export hooks, and error stacks at every execution-step cutoff, including interruptions inside calls, defaults, unpacking and indexed and field writes.

[check-workspace](check-workspace) compares stock Bazel against both the default and a run with the old opt-out, extension selector and an unmatched package. Both TruffleStar runs must emit traces for the whole workspace. The [fixture](module-fixtures) uses a local registry plus the central registry for Bazel's own dependencies. It checks a diamond load, remapped labels, generated repositories, lockfile equality, transition and aspect results, configured dependencies, action contents, module edits, frozen values, private symbols, late failure frames and the computation budget. It also checks file and inline formatter traces, results on either side of the 500,000-step formatter limit, integer overflow, aliasing and operator error locations. The optional project probes compare combined query output in disposable output bases. Use trusted checkouts because Bazel can fetch dependencies and run repository code.

## Build and test the JVM distribution

For a self-extracting Bazel with a Native Image server, follow the [native guide](../native/README.md). The commands here build the C++ client with a JVM server and a reduced Elide JDK.

Use the [pinned archive and checksum](../../docs/how-it-works.md#build-banda-from-source). The build script expects the trusted source tarball with a single root directory. It stages the adapter, applies the integration patches, runs the adapter smoke test, builds `//src:bazel` and verifies the resulting executable in an isolated workspace. The destination must be a new file.

```sh
tools/check-consumer --bazel-archive /tmp/bazel-9.4.0.tar.gz --output-bazel dist/bazel-trufflestar
integration/bazel/check-query --binary dist/bazel-trufflestar --build --shenandoah
tools/check-jit --bazel dist/bazel-trufflestar
```

The second command repeats the binary checks independently. With `--shenandoah`, each batch server gets `-XX:+UseShenandoahGC` and a fresh GC log. The check requires a positive `Using Shenandoah` message for every invocation. The test runs on the embedded JVM. The [standalone Native Image](../../README.md#native-image-and-shenandoah) is built separately.

## Faster checks

Run from the TruffleStar root with Bazel 9.4.0, Python 3 and a POSIX shell.

```sh
integration/bazel/check
integration/bazel/check-query /path/to/unmodified/bazel-9.4.0 --compare-stock --build
```

* [check](check) compiles the [adapter](BazelBuildEvaluator.java) and [smoke test](BazelSmoke.java) against the installed server's `A-server.jar`. It compares callback arguments and locations from both interpreters using a real, frozen Bazel module. It also checks interruption and exception identity, package mutability, thread identity and step accounting.
* [check-query](check-query) copies the relevant files from the supplied source tree to a temporary directory, applies [package loading](package-loading.patch) and [resolved evaluation](resolved.patch), and compiles the patched classes and adapters. A temporary `--server_javabase` launcher runs those classes with a [filtered server JAR](../native/server_jar.py) in a fresh batch process. The original evaluator and function classes are absent from its classpath. The installed Bazel and source checkout stay unchanged. This checks the loading path without rebuilding the entire Bazel distribution.
* The query check compares the full `bazel query --output=build` output from TruffleStar’s resolved frontend with the PEG frontend for each selected package. It checks that only the chosen package emitted the PEG activation message. `--compare-stock` also checks the same output against an independent stock Bazel process. Default fixtures cover the [filegroups](../../examples/package/BUILD.bazel) and [catalog](../../examples/catalog/BUILD.bazel), including the real Bazel `glob`, macro expansion and source locations. The optional `--build` also builds all targets in those packages and verifies a temporary `genrule` reports an input added through a nested list by a loaded macro. The input is a `Label` from a separate package, accessed through a struct and a tuple. The BUILD file sorts the parts of the output name using `len` as a key. Bazel rejects lambda definitions in BUILD files. Fixtures marked `# dialect script` run as Starlark scripts against the stock evaluator. The command uses `select()` and `$(SRCS)` to check that the correct file reaches the action. An oversized list allocation after a rule registration must fail at the expected source position. Bazel owns analysis and action execution.

To compare actual Bazel packages, pass a trusted, unpacked copy of the pinned source tree. The first command uses the JVM overlay. The second checks a rebuilt binary.

```sh
integration/bazel/check-query /tmp/bazel-9.4.0 --bazel-packages
integration/bazel/check-query /tmp/bazel-9.4.0 --bazel-packages --binary dist/bazel-native
```

This check compares full `query --output=build` text, including source locations. It selects each of 24 BUILD packages separately. These cover platform conditions, repository definitions, Xcode flags, late loads in gRPC and Proguard, Java and C++ rules, Skyframe tests, Starlark evaluation and label handling. To choose other packages, list them immediately after the source directory. The check does not compile these packages or run their actions. Use a separate checkout because querying a workspace can fetch dependencies and run repository rules.

To verify the Bazel source build of the adapter as well, use `tools/check-consumer --bazel-archive /path/to/bazel-9.4.0.tar.gz` with a trusted checkout archive. It runs in a disposable tree.

## Try it in a fork

Add TruffleStar to the fork's `MODULE.bazel` with `bazel_dep(name = "trufflestar")` and `local_path_override(module_name = "trufflestar", path = "/absolute/path/to/trufflestar")`. Then, from the root of the fork, install the adapter and its two targets.

```sh
bridge=/absolute/path/to/trufflestar/integration/bazel
package=src/main/java/dev/trufflestar/bazel
mkdir -p "$package"
cp "$bridge/BazelBuildEvaluator.java" "$bridge/BazelSmoke.java" "$package/"
cp "$bridge/fork.BUILD.bazel" "$package/BUILD.bazel"
git apply "$bridge/package-loading.patch"
git apply "$bridge/resolved.patch"
cp "$bridge/TruffleEvaluator.java" src/main/java/net/starlark/java/eval/
git apply "$bridge/elide-jdk.patch"
bazel run --jvmopt=--enable-native-access=ALL-UNNAMED //src/main/java/dev/trufflestar/bazel:smoke
bazel build --stamp --embed_label=9.4.0-trufflestar //src:bazel
```

The [JDK patch](elide-jdk.patch) selects `@trufflestar//:elide_jdk` on macOS arm64 and Linux x86-64 or arm64, runs Bazel's existing JDK reduction step and enables the JVMCI and Graal compiler modules. It preserves Bazel's certificate filtering. Omit this patch to keep Bazel's original JDK and verify collector availability separately.

After building the fork, pass a canonical package name as a **startup** JVM property to that binary. This command selects the catalog from the TruffleStar root.

```sh
/path/to/fork/bazel-bin/src/bazel --batch --host_jvm_args=-XX:+UseShenandoahGC \
  --host_jvm_args=-Dtrufflestar.package=//examples/catalog \
  query --output=build //examples/catalog:all
```

The package property takes one exact package name. Look for `TruffleStar evaluating` followed by the selected BUILD path. With no selector both distributions run the resolved frontend. A failed evaluation must never trigger a retry on the same package builder because host calls can already have changed it.

## Boundary and remaining work

1. [PackageFunction](https://github.com/bazelbuild/bazel/blob/ae695b6c4615882b8eb53c87ee9f324028f11776/src/main/java/com/google/devtools/build/lib/skyframe/PackageFunction.java#L1274-L1420) still parses, validates and compiles the BUILD file, resolves labels and requests dependencies through Skyframe. The patch retains the selected file's original bytes in Bazel's Latin-1 string representation after its UTF-8 checks. TruffleStar parses that text again.
2. [PackageFactory](https://github.com/bazelbuild/bazel/blob/ae695b6c4615882b8eb53c87ee9f324028f11776/src/main/java/com/google/devtools/build/lib/packages/PackageFactory.java#L518-L562) selects the PEG frontend inside its existing thread and error-handling scope. A synthetic top-level callable supplies the opening-parenthesis location to `StarlarkThread.getCallerLocation()`. The bridge invokes Bazel functions through `Starlark.call`. Its synthetic frame lacks the enclosing `StarlarkFunction` that some Bazel APIs inspect.
3. [BzlLoadFunction](https://github.com/bazelbuild/bazel/blob/ae695b6c4615882b8eb53c87ee9f324028f11776/src/main/java/com/google/devtools/build/lib/skyframe/BzlLoadFunction.java#L1380-L1441) loads and exports each extension. TruffleStar executes its initializer and functions in the original module, preserving Bazel’s export hooks, repository mappings and dependency tracking.

Use the hook with trusted example packages. The bridge converts strings, booleans, integers, floats, ranges and None. The pinned Bazel range type is private, so inbound conversion reads its canonical repr to retain exact bounds without enumerating its elements. It preserves list and dictionary identity during an evaluation. Changes to arguments from successful macro calls reach guest aliases, including nested values. Bazel still enforces the original mutability of frozen module exports. A macro cannot mutate a container while a guest loop is iterating over it. The bridge retains identity mappings until the evaluation finishes, so a long evaluation can retain many temporary containers.

The adapter wraps unresolved selectors in `StarlarkEngine.HostValue` and delegates `+` and `|` to Bazel through `HasBinary`. This keeps selection in Bazel analysis and avoids a dependency cycle on the package containing `SelectorList`. The bridge keeps resolved `Label` objects intact, so a label passed back to Bazel retains its defining repository mapping and can serve as a dictionary key. The bridge uses Bazel attribute lookup on structs, provider instances, labels and depsets. Provider constructors and bound methods remain callable. Tuple values cross the bridge in both directions, preserving their distinction from lists and retaining aliases to nested mutable elements. TruffleStar assignments stay local to the guest, and its step count is added on exit. The two interpreters have different accounting units. The startup switch, source locations, value conversions and syntax coverage need broader testing before enabling this by default.
