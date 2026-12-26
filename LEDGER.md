# TruffleStar compatibility ledger

Run `tools/ledger plan` from the integration checkout. It prints up to six independent tasks and the exact worktree commands. Table order is priority. `tools/ledger plan --limit 12` expands the batch. Each open row describes work that can be handed to one contributor. Green rows record the tested scope only.

**Keep package selection opt-in.** The [mutation regression](integration/bazel/cases/HOST-01.mutation.star) now returns 1 on both evaluators. A [genrule check](integration/bazel/check-query) verifies that the macro-added input reaches the action. Never retry on a builder after a guest callback has run.

## Next parallel batch

Start with PERF-03. Use the [CodSpeed fixtures](tools/codspeed) to locate a native data operation worth accelerating. Add a decode-heavy fixture before trying [TruffleData Buffa](https://github.com/elide-dev/truffledata/tree/v0.29.0/protobuf-buffa). Buffa decodes protobuf, while the current command output path encodes it. Keep the existing Java writer as a control.

Gate each new crate by explicit build selection and the payload's OS, CPU and libc. Pin the crate graph and native archive digests. Check for overlapping Rust runtimes, allocators, panic handlers and simdutf symbols with Bemo and TruffleData. The [Cosmo launcher](tools/banda/cosmo) should still build without Cargo or any new Rust libraries. It can carry independently verified native payloads unchanged.

## Worker contract

* One branch per task named `gap/ID`. Use sibling worktrees. The coordinator assigns each ID once. The planner reads local Git worktree claims, so separate clones need a shared assignment list. Remove the linked worktree after integration to release its files.
* Writes are exclusive units. Java basenames refer to the language or adapter class. Other entries are paths or a named component under the indicated directory. Each worker also owns its ID-prefixed fixtures in `integration/bazel/cases/` and focused tests. If another shared file is needed, coordinate the split before editing. Keep root BUILD, MODULE and shared registration changes with one integrator.
* Reproduce the gap on stock Bazel or the pinned Go dialect. Add positive and negative cases. Include source location, interruption and callback-count assertions where relevant. Run `tools/verify` during development. For handoff, use `tools/verify --task ID --base <fork-point>`. If the task has no linked Bazel cases, add `--proof path/to/changed-test-or-report` after staging the file. Include the commit, changed files, exact verification output, remaining risks and the proof path for the ledger.
* The coordinator integrates one green task at a time, checks compatibility on the merged tree, and changes only its row to `done` with a test or measured report in Proof. A green fast check alone cannot close a native, platform, or performance task. Do the stated exit test first. Avoid parallel edits to this table.
* A dependency is satisfied only by a done row. A proof path is relative to the repository root. Use new IDs for subsequent regressions and preserve earlier evidence. `tools/ledger check` rejects cycles, dangling prerequisites, missing proof files, and known mismatches under completed tasks.

## Work queue

<!-- tasks -->
| ID | State | Needs | Exclusive writes | Exit test | Proof |
| --- | --- | --- | --- | --- | --- |
| PERF-03 | open | CORE-04 | integration/native/rust integration/native/build-bazel tools/codspeed/workspace | Profile optional Rust acceleration for TruffleData and other measured bottlenecks. Verify parity and error handling with each crate on and off, build Cosmo without Cargo, and compare CodSpeed profiles, memory and binary size before enabling any default. | - |
| CORE-01 | done | - | BazelSmoke.java | Frozen module calls, fields, interruption and locations match the installed Bazel server on the smoke inputs. | integration/bazel/BazelSmoke.java |
| CORE-02 | done | - | tools/corpus | Every pinned Go and rules_mx input has a protected static decision. | tools/corpus/baseline.tsv |
| CORE-03 | done | - | tools/fuzz | Seeded, bounded programs agree with starlark-go or report an individual replay. | tools/fuzz/Differential.java |
| CORE-04 | done | - | integration/native/check | Native daemon, JIT, Shenandoah and static musl smoke checks pass for the documented builds. | integration/native/results/README.md |
| CORE-05 | done | CORE-04 | examples/buildbuddy | A macOS arm64 native client executes a TruffleStar genrule on BuildBuddy default compute, retrieves its result in a new output base and runs the four Java tests remotely. | integration/native/README.md |
| HOST-01 | done | CORE-01 | Execution.java StarlarkEngine.java BazelBuildEvaluator.java Values.java | Preserve aliases and nested mutations across calls. The mutation case returns 1, two references see the same write, frozen inputs stay frozen and each callback runs once. | integration/bazel/cases/HOST-01.aliases.star |
| VAL-00 | done | - | Values.java | Extract per-type helpers for sequences, numbers, string methods and builtins. Keep operator results, allocation checks and errors unchanged. | src/test/java/dev/trufflestar/ValuesTest.java |
| AST-00 | done | - | Lowering.java Expression.java Statement.java | Split target binding, subscript and comprehension lowering into independent helpers. Preserve source spans, slot layout and current rejections. | src/test/java/dev/trufflestar/StarLanguageTest.java |
| LEX-01 | done | CORE-02 | Frontend.java pegparser.patch | Cover raw strings, escapes, Unicode identifiers and byte offsets. Retain the rejected syntax set and separate dialect differences. | src/test/java/dev/trufflestar/StarLanguageTest.java |
| LEX-02 | done | CORE-02 | Frontend.java | Handle escaped physical newlines in ordinary and triple-quoted strings, preserve literal backslashes and reject unsupported escapes. | integration/bazel/cases/LEX-02.continuation.star |
| GO-01 | done | CORE-02 | tools/oracle/eval | Classify all 94 Go eval fixtures by host, dialect and expected error. Execute a bounded supported subset with precise mismatch IDs. | tools/oracle/eval/check |
| NATIVE-01 | done | CORE-04 | integration/native/commands | Reproduce custom rule build, run, test, query, cquery, aquery, mod graph and JSON and binary build events on stock and native, with the hook on and off. Compare outputs and exit codes. | integration/native/commands/check |
| PKG-01 | done | - | PackageHost.java | Standalone load aliases, module cycles, glob exclusions, package boundaries and symlink behavior agree on a local package corpus. | tools/check-packages |
| BZL-01 | done | CORE-01 | integration/bazel/module-fixtures | Capture stock traces for .bzl diamond loads, exports, private symbols, label remapping, extension edits and failures. Verify each module runs once. | integration/bazel/check-workspace |
| PERF-01 | done | CORE-04 | tools/bench_metrics.py tools/bench-build | Explain the 780 ms warm outliers using a client/server trace. Reproduce and classify missing counters without admitting partial reports. Confirm on hwbench. | integration/native/results/rpc-diagnostics.md |
| CPP-01 | done | CORE-04 | integration/native/sanitizers | Run ASan and UBSan on a focused extracted client or JNI fixture with positive and failing controls. Report toolchain, scope and runtime separately. | integration/native/sanitizers/check |
| HOST-02 | done | HOST-01 | BazelBuildEvaluator.java | Round-trip Label objects including external and remapped labels. Preserve owner context, equality and hashing. | integration/bazel/cases/HOST-02.owner.star |
| VAL-01 | done | VAL-00 HOST-01 | Sequences.java Execution.java | Implement list append, extend, indexed update and dictionary updates. Test aliases, iteration locks, freeze and cycles across module boundaries. | integration/bazel/cases/VAL-01.indexed.star |
| VAL-02 | done | VAL-00 | Numbers.java | Check float literals and true division including zero, precision, infinities, coercion and hash equality. | src/test/java/dev/trufflestar/ValuesTest.java |
| VAL-03 | done | VAL-00 | Builtins.java | Match max, min, int, zip, enumerate, reversed and sorted key behavior with arity and error cases. | integration/bazel/cases/VAL-03.loaded-key.star |
| VAL-04 | done | VAL-00 | StringMethods.java | Match format fields, percent formatting, split, strip, replace and bounds with invalid format cases. | integration/bazel/cases/VAL-04.tuple.star |
| VAL-05 | done | VAL-00 | Sequences.java | Add real immutable hashable tuples, tuple keys, varargs and dictionary item pairs. Distinguish tuple and list equality. | src/test/java/dev/trufflestar/StarlarkEngineTest.java |
| VAL-06 | done | VAL-01 | Execution.java Values.java StringMethods.java | Support cyclic values with bounded equality, repr, freeze and host transfer. Keep graph limits and iteration checks. | src/test/java/dev/trufflestar/StarlarkEngineTest.java |
| VAL-07 | done | VAL-01 | Sequences.java Targets.java Lowering.java integration/bazel/check-query | Match remaining list and dictionary methods and augmented indexed writes. Replace the list.index negative control with another unsupported case that fails after registering a rule. | integration/bazel/cases/VAL-07.augmented.star |
| AST-01 | done | AST-00 | Subscripts.java | Match slicing, defaults, clipping, negative steps and zero-step errors for strings and lists. | integration/bazel/cases/AST-01.bounds.star |
| AST-02 | done | AST-00 | Targets.java | Support assignment and loop unpacking with arity checks before mutation and correct local slots. | integration/bazel/cases/AST-02.nested.star |
| AST-03 | done | AST-00 | Comprehensions.java | Match nested generators, filters, dictionary comprehensions, shadowing, duplicate keys and step limits. | src/test/java/dev/trufflestar/StarLanguageTest.java |
| AST-04 | done | AST-00 | Lowering.java Statement.java | Add lambda and captured-scope support where the selected dialect permits it. Test defaults, lifetime and recursion diagnostics. | integration/bazel/cases/AST-04.closure.star |
| AST-05 | done | AST-00 | Expression.java Lowering.java | Implement general attribute reads and method binding with missing fields and source location parity. | src/test/java/dev/trufflestar/StarLanguageTest.java |
| AST-06 | done | AST-00 VAL-02 | Lowering.java Execution.java BazelBuildEvaluator.java | Wire float literals and division to numeric helpers. Match stock syntax, conversion and errors. | integration/bazel/cases/AST-06.transport.star |
| AST-07 | done | AST-00 VAL-05 | Lowering.java Expression.java | Wire tuple literals, slicing and tuple-producing expressions to the immutable tuple type. | integration/bazel/cases/AST-07.slices.star |
| HOST-03 | done | VAL-05 | BazelBuildEvaluator.java BazelSmoke.java | Preserve tuple types and nesting across both conversion directions. Replace the obsolete negative tuple probe. | integration/bazel/BazelSmoke.java |
| HOST-04 | done | AST-05 HOST-02 | BazelBuildEvaluator.java | Round-trip structs, depsets and providers using host identity, fields and callable semantics. | integration/bazel/cases/HOST-04.providers.star |
| HOST-08 | done | HOST-04 | Execution.java StarlarkEngine.java BazelBuildEvaluator.java | Round-trip range values with Bazel without materializing large ranges. Compare repr, equality, negative strides and nested values. | integration/bazel/cases/HOST-08.nested.star |
| HOST-05 | done | HOST-01 | BazelBuildEvaluator.java BazelSmoke.java | Match macro call frames, load stacks, locations and step accounting. Prove a late error never replays rule registration. | integration/bazel/check-workspace |
| HOST-06 | done | HOST-01 | StarlarkEngine.java Execution.java | Enforce per-evaluation bounds for deep, cyclic and large values and cancellation, including repeated failures on the same engine. | src/test/java/dev/trufflestar/StarlarkEngineTest.java |
| HOST-07 | done | HOST-01 AST-03 | Execution.java StarlarkEngine.java BazelBuildEvaluator.java Comprehensions.java Statement.java | Prevent loaded Bazel macros from mutating lists and dicts during guest iteration. Protect aliases, permit mutations of their elements, and release the guard on all exits. | integration/bazel/cases/HOST-07.active-list.star |
| BZL-02 | done | BZL-01 HOST-02 HOST-03 HOST-05 VAL-01 | integration/bazel/module-loader | Add opt-in Skyframe extension execution with module identity, freezing, exports and repository mappings. Pass the stock traces. | integration/bazel/check-workspace |
| BZL-03 | done | BZL-02 HOST-04 | integration/bazel/analysis | Exercise guest rule implementations, aspects, providers and transitions. Compare configured targets and actions using cquery and aquery. | integration/bazel/check-workspace |
| BZL-04 | done | BZL-02 | integration/bazel/extensions | Compare MODULE.bazel, module extensions and repository rules in a local registry fixture. Preserve lockfile and repository mappings. | integration/bazel/check-workspace |
| PKG-02 | done | HOST-01 HOST-05 | StarlarkEngine.java integration/bazel/package-loading.patch | Replace the single-source cache with bounded per-module caching. Prove isolation with concurrent loads, different namespaces and invalidations. | src/test/java/dev/trufflestar/StarlarkEngineTest.java |
| PKG-03 | done | PKG-02 BZL-03 BZL-04 GO-01 AST-01 AST-02 AST-03 AST-04 AST-06 AST-07 VAL-03 VAL-04 LEX-01 | integration/bazel/package-loading.patch | Compare whole-workspace opt-in on rules_mx, shared dependencies and a larger multi-package project. Check identical target graphs, actions and diagnostics. | integration/bazel/check-workspace |
| NATIVE-02 | done | NATIVE-01 | integration/native/remote | Use an isolated local service for cache hits, remote execution, TLS and build event uploads. Compare failure behavior with stock. | integration/native/remote/README.md |
| NATIVE-03 | done | NATIVE-01 | integration/native/toolchains | Exercise real Java, Rust, Go, Swift and Android fixtures independently. Record toolchain and image metadata failures separately. | integration/native/toolchains/README.md |
| NATIVE-04 | done | CORE-04 | integration/native/client.patch | Preserve VM-shaped application arguments after the run separator in batch mode. Reject unsupported server JVM flags explicitly. | integration/native/check-arguments |
| NATIVE-05 | done | CORE-04 | integration/native/platforms | Verify Linux arm64 and scope a Windows port. Exercise launch, extraction, sandbox, daemon reuse and shutdown per host. | integration/native/platforms/README.md |
| NATIVE-06 | done | CORE-04 | integration/native/check-scratch | Check real sandboxed actions and worker reuse on glibc and musl. Document optional profiler, tool and registry dependencies. | integration/native/results/projects-973f6d9.md |
| PERF-02 | done | BZL-02 PERF-01 | tools/bench-build | Measure hot module reuse, edits and unchanged builds on a held-out project with interpreter and JIT controls, instructions, RSS and tail latency. | integration/native/results/trufflecel-incremental.md |
<!-- /tasks -->

## Verification and promotion

Use [the verification guide](tools/VERIFY.md) for local commands, reference revisions and escalation to native checks. Keep the language probes separate from actual Bazel callbacks and action execution. A file that lowers successfully can still produce the wrong graph.

The standalone CLI has a small local package host. Keep both Bazel frontends opt-in. The exact-package hook uses the PEG frontend. The [workspace backend](integration/bazel/TruffleEvaluator.java) executes resolved Starlark in Bazel frames. Use [check-workspace](integration/bazel/check-workspace) for Skyframe, analysis and repository compatibility, including exact step counts in resolved mode. The PEG frontend counts its own steps.
