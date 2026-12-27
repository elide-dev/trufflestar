package dev.trufflestar.bazel;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import net.starlark.java.eval.Dict;
import net.starlark.java.eval.EvalException;
import net.starlark.java.eval.Module;
import net.starlark.java.eval.Mutability;
import net.starlark.java.eval.Starlark;
import net.starlark.java.eval.StarlarkCallable;
import net.starlark.java.eval.StarlarkInt;
import net.starlark.java.eval.StarlarkList;
import net.starlark.java.eval.StarlarkSemantics;
import net.starlark.java.eval.StarlarkSet;
import net.starlark.java.eval.StarlarkThread;
import net.starlark.java.eval.StarlarkValue;
import net.starlark.java.eval.Tuple;
import net.starlark.java.syntax.FileOptions;
import net.starlark.java.syntax.Location;
import net.starlark.java.syntax.ParserInput;

/** Execute a shared BUILD file with both interpreters, reusing a real frozen Bazel module. */
public final class BazelSmoke {
  private static final String FILE = "pkg/BUILD.bazel";
  private static final String SOURCE =
      """
      load("//lib:defs.bzl", "SUFFIX", generate = "emit")
      data = generate(PREFIX, ["one" + SUFFIX, "two" + SUFFIX])
      capture(123456789012345678901234567890, name = data["name"], srcs = data["srcs"], meta = {"flags": [True, None]})
      """;
  private static final StarlarkSemantics SEMANTICS =
      StarlarkSemantics.builder().setBool("-test_trufflestar", true).build();

  private static void check(boolean ok, String message) {
    if (!ok) throw new AssertionError(message);
  }

  private static Module loadModule() throws Exception {
    try (var mu = Mutability.create("load")) {
      Module module = Module.withPredeclared(SEMANTICS, Map.of());
      var input =
          ParserInput.fromString(
              """
              SUFFIX = ".txt"
              FROZEN = {"xs": ["safe"]}
              FROZEN_SET = set(["fixed"])
              def add_item(items):
                  items.add("from macro")
                  return items
              def mutate(xs):
                  xs.append("extra")
              def set_key(box):
                  box["new"] = True
              def emit(prefix, names):
                  return {"name": prefix + "docs", "srcs": ["src/" + x for x in names]}
              """,
              "lib/defs.bzl");
      Starlark.execFile(
          input, FileOptions.DEFAULT, module, StarlarkThread.createTransient(mu, SEMANTICS));
      return module;
    }
  }

  private static List<String> trace(boolean truffle, Map<String, Module> loaded) throws Exception {
    try (var mu = Mutability.create("BUILD")) {
      var thread = StarlarkThread.createTransient(mu, SEMANTICS);
      thread.setLoader(loaded::get);
      var calls = new ArrayList<String>();
      var capture =
          new StarlarkCallable() {
            @Override
            public String getName() {
              return "capture";
            }

            @Override
            public Object call(StarlarkThread t, Tuple args, Dict<String, Object> kwargs) {
              check(t == thread && t.getSemantics() == SEMANTICS, "lost Bazel thread/semantics");
              check(
                  t.getCallerLocation().equals(Location.fromFileLineColumn(FILE, 3, 8)),
                  "call site: " + t.getCallerLocation());
              check(args.get(0) instanceof StarlarkInt, "expected Starlark integer");
              check(
                  kwargs.get("srcs") instanceof StarlarkList<?> srcs && srcs.mutability() == mu,
                  "expected package list");
              check(
                  kwargs.get("meta") instanceof Dict<?, ?> meta && meta.mutability() == mu,
                  "expected package dictionary");
              calls.add(Starlark.repr(args) + " " + Starlark.repr(kwargs));
              return Starlark.NONE;
            }
          };
      Module module =
          Module.withPredeclared(SEMANTICS, Map.of("capture", capture, "PREFIX", "generated_"));
      if (truffle) {
        BazelBuildEvaluator.execute(FILE, SOURCE, module, thread, loaded);
      } else {
        Starlark.execFile(
            ParserInput.fromString(SOURCE, FILE), FileOptions.DEFAULT, module, thread);
      }
      check(calls.size() == 1, "missing or duplicate callback");
      check(thread.getCallStack().isEmpty(), "leaked callback frame");
      return calls;
    }
  }

  private static String frozenFailure(boolean guest, Map<String, Module> loaded, String statement)
      throws Exception {
    String source =
        "load('//lib:defs.bzl', 'FROZEN', 'mutate', 'set_key', 'FROZEN_SET', 'add_item')\n"
            + "probe(FROZEN, FROZEN['xs'])\n"
            + statement;
    try (var mu = Mutability.create("frozen inputs")) {
      var thread = StarlarkThread.createTransient(mu, SEMANTICS);
      thread.setLoader(loaded::get);
      var calls = new ArrayList<Location>();
      var original = (Dict<?, ?>) loaded.get("//lib:defs.bzl").getGlobal("FROZEN");
      var probe =
          new StarlarkCallable() {
            @Override
            public String getName() {
              return "probe";
            }

            @Override
            public Object call(StarlarkThread t, Tuple args, Dict<String, Object> kwargs) {
              check(args.get(0) == original, "replaced frozen dictionary");
              check(args.get(1) == original.get("xs"), "replaced nested frozen list");
              calls.add(t.getCallerLocation());
              return Starlark.NONE;
            }
          };
      var module = Module.withPredeclared(SEMANTICS, Map.of("probe", probe));
      try {
        if (guest) {
          BazelBuildEvaluator.execute(FILE, source, module, thread, loaded);
        } else {
          Starlark.execFile(
              ParserInput.fromString(source, FILE), FileOptions.DEFAULT, module, thread);
        }
        throw new AssertionError("mutated a frozen input");
      } catch (EvalException e) {
        check(e.getMessage().contains("frozen"), "unexpected failure: " + e);
        check(
            e.getMessageWithStack().contains("line 3, column " + (statement.indexOf('(') + 1)),
            "missing failed call site " + e.getMessageWithStack());
        check(calls.equals(List.of(Location.fromFileLineColumn(FILE, 2, 6))), "replayed probe");
        check(original.size() == 1 && List.of("safe").equals(original.get("xs")), "mutated export");
        return e.getMessageWithStack();
      }
    }
  }

  private static void loopExits(boolean guest, Map<String, Module> loaded) throws Exception {
    try (var mu = Mutability.create("loops")) {
      var thread = StarlarkThread.createTransient(mu, SEMANTICS);
      thread.setLoader(loaded::get);
      var xs = StarlarkList.copyOf(mu, List.of("one"));
      var module = Module.withPredeclared(SEMANTICS, Map.of("XS", xs));
      String source =
          """
          load("//lib:defs.bzl", "mutate")
          def leave(xs):
              for x in xs:
                  break
              mutate(xs)
              for x in xs:
                  return
          def nested(xs):
              for x in xs:
                  for y in xs:
                      break
                  mutate(xs)
          leave(XS)
          mutate(XS)
          nested(XS)
          """;
      // A script exercises guest function bodies, which BUILD scope does not allow.
      String file = "loops.star";
      try {
        if (guest) {
          BazelBuildEvaluator.execute(file, source, module, thread, loaded);
        } else {
          Starlark.execFile(
              ParserInput.fromString(source, file), FileOptions.DEFAULT, module, thread);
        }
        throw new AssertionError("inner loop released the outer guard");
      } catch (EvalException e) {
        check(e.getMessage().contains("active for-loop iteration"), e.getMessageWithStack());
        check(e.getMessageWithStack().contains("line 12, column 15"), e.getMessageWithStack());
        check(List.of("one", "extra", "extra").equals(xs), "wrong writes before error");
        check(!xs.updateIteratorCount(0), "iteration guard leaked after failure");
      }
    }
  }

  private static void sets(boolean guest, Map<String, Module> loaded) throws Exception {
    try (var mu = Mutability.create("sets")) {
      var thread = StarlarkThread.createTransient(mu, SEMANTICS);
      thread.setLoader(loaded::get);
      var observed = new ArrayList<StarlarkSet<?>>();
      var probe =
          new StarlarkCallable() {
            @Override
            public String getName() {
              return "probe";
            }

            @Override
            public Object call(StarlarkThread t, Tuple args, Dict<String, Object> kwargs) {
              check(
                  args.get(0) == loaded.get("//lib:defs.bzl").getGlobal("FROZEN_SET"),
                  "lost frozen set identity");
              var set = (StarlarkSet<?>) args.get(1);
              check(set.mutability() == mu, "set lost package mutability");
              check(set == args.get(2) && set == args.get(3), "lost set alias");
              check(Boolean.TRUE.equals(args.get(4)), "unhashable membership probe");
              check(
                  List.copyOf(set).equals(List.of("b", "c", "from macro", "d")),
                  "wrong set order or missing mutation: " + set);
              observed.add(set);
              return Starlark.NONE;
            }
          };
      var module = Module.withPredeclared(SEMANTICS, Map.of("probe", probe));
      String source =
          """
          load("//lib:defs.bzl", "FROZEN_SET", "add_item")
          s = set(["a", "b", "a"]) | set(["c"])
          holder = [s]
          alias = add_item(s)
          holder[0] ^= set(["a", "d"])
          probe(FROZEN_SET, s, alias, holder[0], [] not in s and ([],) not in s and set() not in s)
          [add_item(s) for x in s]
          """;
      try {
        if (guest) BazelBuildEvaluator.execute(FILE, source, module, thread, loaded);
        else
          Starlark.execFile(
              ParserInput.fromString(source, FILE), FileOptions.DEFAULT, module, thread);
        throw new AssertionError("macro mutated set during iteration");
      } catch (EvalException e) {
        check(e.getMessage().contains("active for-loop iteration"), e.getMessageWithStack());
        check(observed.size() == 1, "missing or repeated set probe");
        check(!observed.get(0).updateIteratorCount(0), "set iteration guard leaked");
      }
    }
  }

  private static void disabledSets() throws Exception {
    var semantics =
        StarlarkSemantics.builder()
            .setBool(StarlarkSemantics.EXPERIMENTAL_ENABLE_STARLARK_SET, false)
            .build();
    try (var mu = Mutability.create("disabled sets")) {
      var thread = StarlarkThread.createTransient(mu, semantics);
      var module = Module.withPredeclared(semantics, Map.of());
      try {
        BazelBuildEvaluator.execute(FILE, "x = set([1])", module, thread, Map.of());
        throw new AssertionError("ignored disabled set constructor");
      } catch (EvalException e) {
        check(
            e.getMessage().contains("requires --experimental_enable_starlark_set"),
            e.getMessageWithStack());
      }
    }
  }

  private static final class UnsupportedValue implements StarlarkValue {}

  private static void failures() throws Exception {
    try (var mu = Mutability.create("failure")) {
      var thread = StarlarkThread.createTransient(mu, SEMANTICS);
      var child = StarlarkList.copyOf(mu, List.of("one"));
      var returned = Tuple.of(Tuple.empty(), child);
      var reject = new EvalException("invalid rule");
      var cancel = new InterruptedException("cancelled");
      var calls = new ArrayList<Object>();
      var callback =
          new StarlarkCallable() {
            @Override
            public String getName() {
              return "probe";
            }

            @Override
            public Object call(StarlarkThread t, Tuple args, Dict<String, Object> kwargs)
                throws EvalException, InterruptedException {
              calls.add(args.get(0));
              return switch ((String) args.get(0)) {
                case "reject" -> throw reject;
                case "cancel" -> throw cancel;
                case "tuple" -> returned;
                case "callback" -> Tuple.of(this);
                case "receiver" -> "value";
                case "check" -> {
                  check(args.get(1) == returned, "lost tuple identity");
                  check(args.get(2) == child, "lost nested list identity");
                  check(
                      args.get(3) instanceof Tuple pair
                          && pair.get(0) == returned
                          && pair.get(1) == child,
                      "lost aliases in guest tuple");
                  check(
                      args.get(4) instanceof Dict<?, ?> table
                          && table.get(Tuple.of("k", Tuple.empty())) == returned,
                      "lost tuple key or nested tuple value");
                  yield Starlark.NONE;
                }
                default -> Tuple.of(new UnsupportedValue());
              };
            }
          };
      Module module = Module.withPredeclared(SEMANTICS, Map.of("probe", callback));
      try {
        BazelBuildEvaluator.execute(FILE, "probe('reject')", module, thread, Map.of());
        throw new AssertionError("expected EvalException");
      } catch (EvalException e) {
        check(
            e == reject && e.getMessageWithStack().contains(FILE), "lost Bazel error or location");
      }
      try {
        BazelBuildEvaluator.execute(FILE, "probe('cancel')", module, thread, Map.of());
        throw new AssertionError("expected InterruptedException");
      } catch (InterruptedException e) {
        check(e == cancel, "lost interruption");
      }
      BazelBuildEvaluator.execute(
          FILE,
          """
          t = probe("tuple")
          callback = probe("callback")[0]
          callback("check", t, t[1], (t, t[1]), {("k", t[0]): t})
          """,
          module,
          thread,
          Map.of());
      String missing = "probe('receiver').missing(probe('argument'))";
      try {
        BazelBuildEvaluator.execute(FILE, missing, module, thread, Map.of());
        throw new AssertionError("accepted a missing method");
      } catch (EvalException e) {
        check(e.getMessage().contains("no field or method 'missing'"), e.getMessage());
        check(
            e.getMessageWithStack().contains("line 1, column " + (missing.indexOf('.') + 1)),
            e.getMessageWithStack());
      }
      for (String source :
          List.of("probe('unsupported')", "load(':missing.bzl', 'f')", "import os")) {
        try {
          BazelBuildEvaluator.execute(FILE, source, module, thread, Map.of());
          throw new AssertionError("accepted " + source);
        } catch (EvalException e) {
          check(e.getMessageWithStack().contains(FILE), "missing guest error location");
        }
      }
      check(
          calls.equals(
              List.of("reject", "cancel", "tuple", "callback", "check", "receiver", "unsupported")),
          "missing or repeated callback");
      check(thread.getExecutedSteps() > 0, "guest work did not reach Bazel step counter");
      check(thread.getCallStack().isEmpty(), "leaked frame after error");
    }
  }

  public static void main(String[] args) throws Exception {
    var loaded = Map.of("//lib:defs.bzl", loadModule());
    var expected = trace(false, loaded);
    var actual = trace(true, loaded);
    check(actual.equals(expected), "callback traces differ: " + expected + " vs " + actual);
    for (String statement :
        List.of(
            "mutate(FROZEN['xs'])",
            "add_item(FROZEN_SET)",
            "set_key(FROZEN)",
            "[mutate(FROZEN['xs']) for x in FROZEN['xs']]")) {
      check(
          frozenFailure(false, loaded, statement).equals(frozenFailure(true, loaded, statement)),
          "frozen input error differs");
    }
    loopExits(false, loaded);
    loopExits(true, loaded);
    sets(false, loaded);
    sets(true, loaded);
    disabledSets();
    failures();
    System.out.println("TruffleStar and Bazel matched " + actual.get(0));
  }
}
