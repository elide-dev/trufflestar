# Differential checks

Run from the repository root with Bazel and Go 1.25+.

```sh
tools/fuzz/check
tools/fuzz/check --seed 123 --cases 4096
tools/fuzz/check --seed 123 --start 17 --cases 1
```

The default seed is 20261213 with 512 cases. Each case has an independent random stream, so the replay command printed on a mismatch works without earlier cases. Use disjoint `--start` offsets for parallel workers. Each invocation accepts 1 through 10,000 cases.

The [generator](../oracle/fuzz/main.go) runs small programs with the pinned Go interpreter. [The JVM harness](Differential.java) executes each in an isolated TruffleStar context and compares Starlark representations. Cases exercise integer expression trees, nested assignment and loop unpacking, lists, ranges, nested and filtered list and dictionary comprehensions, dictionaries, short-circuiting, ASCII strings, slices with optional bounds and signed strides, and functions. Deliberate division by zero and invalid indexing must produce the expected guest runtime error in both interpreters. Syntax errors, other exceptions, missing output and partial runs fail the check.

Extend the generator as shared semantics expand. Keep sizes and iteration counts bounded, and add a minimized regression test for each discovered discrepancy. This checks standalone evaluation. The Bazel adapter needs separate tests for host calls and identity.
