package net.starlark.java.eval;

import com.google.common.collect.ImmutableList;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import net.starlark.java.syntax.FileOptions;
import net.starlark.java.syntax.Location;
import net.starlark.java.syntax.ParserInput;
import net.starlark.java.syntax.Program;
import net.starlark.java.syntax.StarlarkFile;

/** Compare the resolved evaluator with Bazel on one cached function and fresh caller frames. */
public final class ResolvedProgramTest {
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

  private static final class Box implements Structure {
    private Object value = StarlarkInt.ZERO;

    @Override
    public Object getValue(String name) {
      return name.equals("n") ? value : null;
    }

    @Override
    public ImmutableList<String> getFieldNames() {
      return ImmutableList.of("n");
    }

    @Override
    public String getErrorMessageForUnknownField(String field) {
      return null;
    }

    @Override
    public void setField(String name, Object next) {
      if (!name.equals("n")) throw new AssertionError(name);
      value = next;
    }
  }

  private static Module environment() {
    return Module.withPredeclared(StarlarkSemantics.DEFAULT, Map.of("box", new Box()));
  }

  private record Trace(long steps, List<String> events, String error) {}

  private static Trace evaluate(Program program, boolean workspace, long budget) throws Exception {
    System.setProperty("trufflestar.workspace", Boolean.toString(workspace));
    var events = new ArrayList<String>();
    Debug.setDebugger(
        new Debug.Debugger() {
          @Override
          public void before(StarlarkThread thread, Location loc) {
            events.add("step " + thread.getExecutedSteps() + " " + loc);
          }

          @Override
          public void close() {}
        });
    try (var mu = Mutability.create("program")) {
      var module = environment();
      var library = Module.create();
      library.setGlobal("answer", StarlarkInt.of(42));
      var thread = StarlarkThread.createTransient(mu, StarlarkSemantics.DEFAULT);
      thread.setMaxExecutionSteps(budget);
      thread.setLoader(name -> {
        events.add("load " + name);
        return name.equals("lib") ? library : null;
      });
      thread.setPostAssignHook(
          (name, at, value) -> events.add(name + "@" + at + "=" + Starlark.repr(value)));
      try {
        Starlark.execFileProgram(program, module, thread);
        return new Trace(thread.getExecutedSteps(), events, null);
      } catch (EvalException error) {
        return new Trace(thread.getExecutedSteps(), events, error.getMessageWithStack());
      }
    } finally {
      Debug.setDebugger(null);
    }
  }

  private static void compare(String source, String expectedFailure) throws Exception {
    var file = StarlarkFile.parse(ParserInput.fromString(source, "probe.bzl"), FileOptions.DEFAULT);
    if (!file.ok()) throw new AssertionError(file.errors());
    var program = Program.compileFile(file, environment());
    var expected = evaluate(program, false, Long.MAX_VALUE);
    if (expectedFailure == null
        ? expected.error() != null
        : expected.error() == null || !expected.error().contains(expectedFailure))
      throw new AssertionError("Invalid stock fixture: " + expected);
    for (long budget = 1; budget <= expected.steps() + 1; budget++) {
      var stock = evaluate(program, false, budget);
      var actual = evaluate(program, true, budget);
      if (!stock.equals(actual))
        throw new AssertionError("limit " + budget + ": " + stock + " vs " + actual);
    }
  }

  private static void programs() throws Exception {
    compare(
        """
        def outer(a):
            def inner(b = a):
                return a + b
            a += 1
            return inner()
        result = outer(2)
        """,
        null);
    compare(
        """
        load("lib", local = "answer")
        log = []
        def record(n, value):
            log.append(n)
            return value
        def apply(x, y = record(1, 2), *args, required, **kwargs):
            return x + y + required, args, kwargs
        def skip():
            pass
            return
        def work(x):
            get = lambda: lambda y = 1: x + y
            saved = get()
            x += 1
            a = [0, 1]
            record(2, a)[record(3, 0)] += record(4, saved())
            a[1], (b, c) = (4, (5, 6))
            box.n = b
            record(5, box).n += record(6, c)
            s = set([2, 3])
            alias = s
            s |= set([4])
            s &= set([3, 4])
            s ^= set([5])
            s -= set([4])
            for i, j in [(0, 1), (1, 2), (2, 3)]:
                if not i:
                    continue
                if i == 2:
                    break
                a[i] = j
            pairs = {k: v for k, v in enumerate(a) if v}
            return pairs, box.n, list(alias), skip()
        first, second = work(local), work(0)
        result = apply(record(7, 10), required = record(8, 20), *record(9, [3, 4]), **record(10, {"k": 5}))
        events = list(log)
        """,
        null);
    compare(
        """
        events = []
        def record(x):
            events.append(x)
            return x
        def choose(x):
            if record(x):
                return record(1) if record(x > 0) else record(2)
            else:
                return record(3)
        results = [choose(x) for x in (0, 1, -1)]
        observed = list(events)
        """,
        null);
    compare("load(\"missing\", \"item\")", "not found");
    compare("load(\"lib\", \"answe\")", "does not contain symbol");
    compare("x, y = [1]", "too few values");
    compare("x, y = \"hi\"", "sequence assignment");
    compare("x = len(*1)", "must be an iterable");
    compare("x = dict(**1)", "must be a dict");
    compare("x = dict(**{1: 2})", "keywords must be strings");
    compare("def f(x): return x\nx = f(x = 1, **{\"x\": 2})", "multiple values");
    compare("def f():\n    get = lambda: x\n    return get()\n    x = 1\nf()", "before assignment");
    compare("box.n += \"s\"", "unsupported binary operation");
    compare("x = []\nx[0] += 1", "out of range");
    System.out.println("Resolved programs matched Bazel values, errors, hooks and step limits");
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
    programs();
  }
}
