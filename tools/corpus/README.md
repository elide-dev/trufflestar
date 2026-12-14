# Parser and lowering checks

Run `tools/corpus/check` from any worktree. It runs the pinned [probe](../probe) and checks each row of [baseline.tsv](baseline.tsv). The ID combines a corpus name, path and one-based fixture index. A SHA-256 digest guards the exact bytes. Both the case set and the Go parser's decision must stay fixed.

* For Go-valid inputs, preserve each success in the specialized GraalPy PEG parser and each success in TruffleStar lowering. Lowering includes token and scope checks and must produce a call target.
* For Go-invalid inputs, prevent new PEG acceptances. The raw PEG still accepts 17 invalid fixtures. The full frontend must reject **every** invalid fixture, even if the baseline is edited.
* The probe never executes these inputs. A newly lowered file still needs runtime or differential tests. Some Go evaluation fixtures intentionally fail when executed.

## Promote an improvement

1. Review the case IDs reported by `tools/corpus/check` and add focused behavior tests.
2. Run `tools/corpus/check --promote`. This refuses regressions, changed fixtures and missing inputs. Inspect `git diff -- tools/corpus/baseline.tsv` and include the approved rows with the implementation.
3. After rebasing a worktree, retain upstream improvements and rerun the check. For a Git revision containing this baseline, `tools/corpus/check --base origin/main` also checks that edits to the baseline preserve that revision's results.

For a deliberate dependency upgrade, inspect `tools/probe --cases` separately. Treat fixture or reference changes as a corpus migration and review them independently of language changes.

Run `python3 tools/corpus/test_check.py` to exercise the gate using synthetic rows and a disposable baseline.
