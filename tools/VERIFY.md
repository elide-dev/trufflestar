# Verifying a TruffleStar worktree

Use Git, Python 3.9+, Go 1.25+, Bash, patch and Bazelisk as `bazel` or Bazel 9.4.0. Bazel supplies the JDK. Start with a checkout that has fetched `origin/main`. Run the commands at the worktree root.

```sh
tools/ledger plan
tools/verify
```

The [ledger](../LEDGER.md) is the work queue. The planner prints commands and leaves creation to the coordinator. After creating a linked worktree, record its starting revision with `base=$(git rev-parse HEAD)`. The planner reserves the files listed for each local `gap/ID` worktree. Keep independent tests in separate files. Ask the integrator to handle shared registrations and ledger changes.

## BuildBuddy

The [remote configuration](../.bazelrc) targets Linux x86-64 on BuildBuddy's self-hosted `bb-native-standard` pool. Both the main and [consumer](../integration/consumer/.bazelrc) workspaces use the same settings. The cache namespace `elide-dev/trufflestar/v1` is shared across branches and worktrees. Every checkout has its own Bazel output base. Avoid adding per-branch stamps or a second disk cache. The remote profile allows up to 32 concurrent actions per client and never retries failed actions locally.

The [Bazelisk launcher](bazel) selects `--config=remote` when it finds a `common --remote_header=x-buildbuddy-api-key=…` line in `~/.bazelrc`. An ignored `user.bazelrc` in the checkout takes precedence. Unconfigured checkouts stay local. To select a profile explicitly, put `common --config=local` or `common --config=remote` in `user.bazelrc`. Direct Bazel invocations skip the Bazelisk launcher and need explicit selection for remote execution.

For a worktree-specific credential instead of a home header, create `user.bazelrc` once in a fresh worktree with the key already exported.

```sh
(
  set -C
  umask 077
  printf 'common --remote_header=x-buildbuddy-api-key=%s\ncommon --config=remote\n' \
    "${BUILDBUDDY_API_KEY:?}" > user.bazelrc
)
```

Configure the header in only one place. Keep credentials and gRPC logs out of version control. Pull request CI uses the local profile on hosted Linux. Trusted main pushes use the organization key when available. For a cluster smoke test, run `bazel test --nocache_test_results //...`. Expect four passing tests and remote processes in the summary. Inspect the printed invocation link for individual execution records.

Ordinary builds keep intermediate outputs remote. `--config=download` retrieves the top-level outputs. `--config=host` keeps compilation remote and materializes the host Java launcher and runfiles for scripts. `bazel run` uses this automatically. The Java profile uses Bazel's prebuilt Linux tools. For native linking and host-specific measurements, use `--config=local`. Local results stay out of the shared cache.

## During development

| Check | What a failure means |
| --- | --- |
| `tools/ledger check --base "$base"` | A dependency, proof, existing case or completion record is invalid. |
| Native and Cosmo Python unit tests | A build option, platform guard, archive layout, digest or host selection changed. The tests use local fixtures. |
| `bazel test --nocache_test_results //...` | The build or a test failed. The [language target](../BUILD.bazel) compiles with all 38 Trufflecheck 0.2.0 rules at error level. Only PackageHost gets filesystem access under the host-service rule. StarlarkEngine has local exceptions for embedding API calls. |
| [`tools/corpus/check --base "$base"`](corpus/README.md) | A pinned input, Go decision, parse or lowering result changed. Review each improvement before promotion. |
| [`tools/oracle/eval/check`](oracle/eval/README.md) | A complete Go fixture or the inventory of executed and excluded cases changed. |
| [`tools/fuzz/check`](fuzz/README.md) | One of 512 bounded generated programs disagreed with starlark-go, or the stream failed. Replay the printed case. |
| `integration/bazel/check` | Stock Bazel or the adapter changed its result, a known gap now matches, or an assertion or JNI check failed. This uses the installed server JAR. |
| `tools/compare` and `tools/check-consumer` | A sample package trace, Bazel query or the independent Bzlmod consumer failed. |

`tools/verify` runs all these checks plus negative tests for the ledger and corpus guards. It compares against the merge base with `origin/main` by default and falls back to HEAD when the remote or its ledger is absent. Supply `--base "$base"` to pin the comparison across commits. The reference must contain the ledger and corpus. [CI](../.github/workflows/verify.yml) uses the pull request base or the previous main commit. The first push introducing the ledger establishes the baseline.

The overall deadline is **270 seconds**. A failure or timeout stops the run and returns a nonzero status. Use `--seconds` to shorten it. Prime dependency downloads once before starting multiple worktrees. Each gets its own Bazel output base. A new BuildBuddy worktree on an M5 Max with shared downloads and a partly warm remote cache took 70.1 seconds. A warm rerun took 19.1 seconds. The local profile took 39.4 seconds in a separate new worktree. Bazel test-result caching was disabled. Fresh downloads can take longer.

## Trufflecheck and GitHub code scanning

`tools/verify` writes [SARIF 2.1.0](trufflecheck/sarif.py) to `dist/trufflecheck.sarif` from the Bazel test invocation. The report covers the Trufflecheck rules on `//:starlark`. It uses repository-relative source locations and fingerprints that survive line shifts. The raw build event file stays in a temporary directory. Running `bazel test` directly enforces the compiler checks without generating this report.

On pull requests and pushes to main, [Compatibility](../.github/workflows/verify.yml) saves the report as the `trufflecheck-sarif` artifact for seven days. A separate job publishes it to [GitHub code scanning](https://github.com/elide-dev/trufflestar/security/code-scanning). Compiler findings still fail verification. A successful Bazel test run that built the language target can publish zero findings to resolve old alerts. A truncated scan or unrelated build failure cannot publish a clean result.

## Promote a fix

1. Add a minimal regression and a negative case. For BUILD behavior, use `integration/bazel/cases/ID.name.star` with a first line like `# bazel value 1` and one `capture(value)`. For runtime errors, use the exact stock diagnostic, such as `# bazel error slice step cannot be zero`. The error must occur before any successful capture. Both evaluators run the same fragment. A known mismatch has an exact second line such as `# gap value 0` or `# gap error ...`. Only remove that line once the case matches. Keep earlier cases unchanged and add new examples separately.
2. For parser or lowering gains, run `tools/corpus/check --base "$base" --promote` and review the individual baseline rows. New successes cannot compensate for regressions elsewhere. Prove evaluation separately. For extra fuzz coverage, use disjoint ranges such as `tools/fuzz/check --seed 123 --start 4096 --cases 4096`.
3. Stage the tests. Run `tools/verify --task HOST-01 --base "$base"` for the mutation task. All of that task's cases must match stock. For a task without BUILD cases, use e.g. `tools/verify --task NATIVE-01 --base "$base" --proof integration/native/commands/results.md` with the actual test or report path. The gate checks a tracked file changed. The reviewer verifies that it proves the exit test.
4. Rebase on the latest integration commit and rerun against that commit. The integrator marks the row done in the same change as its evidence and reruns `tools/verify` on the combined tree. Preserve the original prerequisites and earlier proofs.

## Separate native checks

The fast path checks the JVM adapter with assertions and `-Xcheck:jni`. It does not rebuild the [native distribution](../integration/native/README.md). Run affected native, JIT, musl or toolchain checks before closing the corresponding task. CPP-01 tracks an isolated ASan/UBSan client or JNI test with failing controls. Keep [hardware benchmarks](../.github/workflows/benchmarks.yml) on `linux-amd64-hwbench`.
