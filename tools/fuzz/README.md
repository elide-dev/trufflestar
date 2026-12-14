# Differential checks

Run from the repository root with Bazel and Go 1.25+.

```sh
tools/fuzz/check
tools/fuzz/check --seed 123 --cases 4096
tools/fuzz/check --seed 123 --start 17 --cases 1
```

The default seed is 20261213 with 512 cases. Each case has an independent random stream, so the replay command printed on a mismatch works without earlier cases. Use disjoint `--start` offsets for parallel workers. Each invocation accepts 1 through 10,000 cases.

The [generator](../oracle/fuzz/main.go) runs small programs with the pinned Go interpreter. [The JVM harness](Differential.java) executes each in an isolated TruffleStar context and compares Starlark representations. Generated cases cover integer expressions, short-circuiting, functions, ranges, lists, dictionaries and ASCII strings. They also exercise nested unpacking in assignments and loops, slices with omitted bounds and signed strides, and filtered comprehensions with multiple generators or repeated dictionary keys. Deliberate division by zero and invalid indexing must produce the expected guest runtime error in both interpreters. Syntax errors, other exceptions, missing output and partial runs fail the check.

Extend the generator as shared semantics expand. Keep sizes and iteration counts bounded, and add a minimized regression test for each discovered discrepancy. This checks standalone evaluation. The Bazel adapter needs separate tests for host calls and identity.
