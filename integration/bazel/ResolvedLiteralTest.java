package net.starlark.java.eval;

import java.util.List;
import java.util.Map;
import net.starlark.java.syntax.FileOptions;
import net.starlark.java.syntax.ParserInput;

/** Compare the resolved evaluator with Bazel on one cached function and fresh caller frames. */
public final class ResolvedLiteralTest {
  private static final String SOURCE =
      """
      def values(n):
          srcs = ["a", "b", "c"]
          return srcs, ("first", "last"), ["only"], [], ["dynamic", n]

      def probe():
          first = values(1)
          first[0][0] = 42
          first[2].append("extra")
          return first, values(2)
      """;

  private record Result(long steps, String value, String error) {}

  private static Result run(StarlarkFunction fn, boolean workspace, long limit) throws Exception {
    System.setProperty("trufflestar.workspace", Boolean.toString(workspace));
    if (TruffleEvaluator.selected(fn) != workspace) throw new AssertionError("wrong evaluator");
    try (var mu = Mutability.create("caller")) {
      var thread = StarlarkThread.createTransient(mu, StarlarkSemantics.DEFAULT);
      thread.setMaxExecutionSteps(limit);
      try {
        Object value = Starlark.call(thread, fn, List.of(), Map.of());
        return new Result(thread.getExecutedSteps(), Starlark.repr(value), null);
      } catch (EvalException error) {
        return new Result(thread.getExecutedSteps(), null, error.getMessageWithStack());
      }
    }
  }

  public static void main(String[] args) throws Exception {
    var module = Module.withPredeclared(StarlarkSemantics.DEFAULT, Map.of());
    try (var mu = Mutability.create("definitions")) {
      Starlark.execFile(
          ParserInput.fromString(SOURCE, "literals.bzl"),
          FileOptions.DEFAULT,
          module,
          StarlarkThread.createTransient(mu, StarlarkSemantics.DEFAULT));
    }
    var fn = (StarlarkFunction) module.getGlobal("probe");
    Result expected = run(fn, false, Long.MAX_VALUE);
    if (expected.error() != null) throw new AssertionError(expected);
    // Compare every cutoff, including inside a sequence and immediately after it.
    for (long limit = 1; limit <= expected.steps() + 1; limit++) {
      Result stock = run(fn, false, limit);
      Result actual = run(fn, true, limit);
      if (!stock.equals(actual))
        throw new AssertionError("limit " + limit + ": " + stock + " vs " + actual);
    }
    if (!expected.equals(run(fn, true, Long.MAX_VALUE)))
      throw new AssertionError("mutated data escaped its caller");
    System.out.println("Resolved string sequences matched Bazel at every step limit");
  }
}
