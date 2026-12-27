package dev.trufflestar;

import static org.junit.Assert.*;

import dev.trufflestar.StarlarkEngine.EvaluationException;
import dev.trufflestar.StarlarkEngine.HostException;
import dev.trufflestar.StarlarkEngine.Location;
import dev.trufflestar.StarlarkEngine.ModuleSource;
import dev.trufflestar.StarlarkEngine.Tuple;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Executors;
import org.junit.Test;

public final class StarlarkEngineTest {
  private static class Host implements StarlarkEngine.Host {
    final List<List<Object>> calls = new ArrayList<>();
    long steps;
    int resolutions;
    final Map<String, String> sources = new java.util.HashMap<>();

    @Override
    public boolean isPredeclared(String name) {
      resolutions++;
      return name.equals("record");
    }

    @Override
    public void recordSteps(long count) {
      steps = count;
    }

    @Override
    public ModuleSource load(String file, String label) {
      return sources.containsKey(label) ? new ModuleSource(label, sources.get(label)) : null;
    }

    @Override
    public Object call(String name, List<Object> args, Map<String, Object> kwargs, Location at)
        throws HostException, InterruptedException {
      assertEquals("record", name);
      calls.add(args);
      return null;
    }

    void run(String source) throws Exception {
      StarlarkEngine.execute("test.star", source, this);
    }
  }

  @Test
  public void cachedBuildUsesFreshHostsAndModulesAndChecksTheNamespace() throws Exception {
    try (var cache = new StarlarkEngine.BuildCache()) {
      String code = "load(\":v.bzl\", \"V\")\nrecord(V)";
      var names = Set.of("record");
      var first = new Host();
      first.sources.put(":v.bzl", "V = 'old'");
      cache.execute("BUILD", code, names, first);
      var next = new Host();
      next.sources.put(":v.bzl", "V = 'new'");
      cache.execute("BUILD", code, names, next);
      assertEquals(List.of(List.of("old")), first.calls);
      assertEquals(List.of(List.of("new")), next.calls);
      assertTrue(first.resolutions > 0);
      assertEquals("the unchanged BUILD should reuse its call target", 0, next.resolutions);
      assertEquals(first.steps, next.steps);
      var restricted =
          new Host() {
            @Override
            public boolean isPredeclared(String name) {
              return false;
            }
          };
      var error =
          assertThrows(
              EvaluationException.class, () -> cache.execute("BUILD", code, Set.of(), restricted));
      assertTrue(error.getMessage(), error.getMessage().contains("undefined name: record"));
      assertTrue(restricted.calls.isEmpty());
      cache.execute("BUILD", "record('edit')", names, next);
      assertTrue(next.resolutions > 0);
      assertEquals(List.of(List.of("new"), List.of("edit")), next.calls);
    }
  }

  @Test
  public void constrainedBuildUsesCurrentHostAndBudgetOnVirtualThreads() throws Exception {
    try (var cache = StarlarkEngine.BuildCache.constrained(2);
        var workers = Executors.newVirtualThreadPerTaskExecutor()) {
      var code = "load(':v.bzl', 'V')\nrecord(V)";
      var names = Set.of("record");
      for (String value : List.of("one", "two")) {
        var host = new Host();
        host.sources.put(":v.bzl", "V = '" + value + "'");
        workers
            .submit(() -> {
              cache.execute("BUILD", code, names, host);
              return null;
            })
            .get();
        assertEquals(List.of(List.of(value)), host.calls);
      }
      var small =
          new Host() {
            @Override
            public long maxSteps() {
              return 1;
            }
          };
      small.sources.put(":v.bzl", "V = 'over budget'");
      var error =
          assertThrows(EvaluationException.class, () -> cache.execute("BUILD", code, names, small));
      assertTrue(error.getMessage(), error.getMessage().contains("step limit"));
      assertTrue(small.calls.isEmpty());
      var unknown = new Host();
      var missing =
          assertThrows(
              EvaluationException.class, () -> cache.execute("BUILD", code, names, unknown));
      assertTrue(missing.getMessage(), missing.getMessage().contains(":v.bzl"));
      assertTrue(unknown.calls.isEmpty());
    }
  }

  @Test
  public void cacheBoundsFilesAndIsolatesConcurrentInvocations() throws Exception {
    try (var cache = new StarlarkEngine.BuildCache(2);
        var executor = Executors.newFixedThreadPool(4)) {
      String code = "load(':v.bzl', 'read')\nrecord(read())";
      var names = Set.of("record");
      var pending = new ArrayList<java.util.concurrent.Future<?>>();
      for (int i = 0; i < 32; i++) {
        int id = i;
        pending.add(
            executor.submit(() -> {
              var host = new Host();
              host.sources.put(":v.bzl", "V='" + id + "'\ndef read(): return V");
              cache.execute("p" + (id % 2) + "/BUILD", code, names, host);
              assertEquals(List.of(List.of(Integer.toString(id))), host.calls);
              return null;
            }));
      }
      for (var work : pending) work.get();
      var host = new Host();
      host.sources.put(":v.bzl", "V='fresh'\ndef read(): return V");
      for (String file : List.of("p0/BUILD", "p1/BUILD")) cache.execute(file, code, names, host);
      assertEquals(0, host.resolutions);
      cache.execute("p2/BUILD", code, names, host);
      int before = host.resolutions;
      cache.execute("p0/BUILD", code, names, host);
      assertTrue("expected p0 to be evicted", host.resolutions > before);
    }
  }

  @Test
  public void oneCallSiteUsesCurrentClosureAndHandlesManyTargets() throws Exception {
    var host = new Host();
    host.run(
        """
        def make(value):
            return lambda suffix=value: value + suffix
        def invoke(fn):
            return fn()
        def append(fn):
            return fn("!")
        a = make("a")
        b = make("b")
        record(invoke(a), invoke(b), append(a), append(b))
        record([invoke(f) for f in [lambda: "x", lambda: "y", lambda: "z", lambda: "w", b, a]])
        """);
    assertEquals(List.of("aa", "bb", "a!", "b!"), host.calls.get(0));
    assertEquals(List.of(List.of("x", "y", "z", "w", "bb", "aa")), host.calls.get(1));
  }

  @Test
  public void closuresKeepTheCorrectParametersAcrossMixedCalls() throws Exception {
    var host = new Host();
    host.run(
        """
        def capture(a, b = "default", *tail, flag = "off", **options):
            return lambda: [a, b, len(tail), flag, options["key"]]
        first = capture("one", key = "x")
        second = capture("two", "override", "extra", flag = "on", key = "y")
        record(second(), first())
        """);
    assertEquals(
        List.of(
            List.of("two", "override", BigInteger.ONE, "on", "y"),
            List.of("one", "default", BigInteger.ZERO, "off", "x")),
        host.calls.getFirst());
  }

  @Test
  public void positionalCallsEvaluateInOrderAndRespectTheWholeSignature() throws Exception {
    var host = new Host();
    host.run(
        """
        def trace(x):
            record(x)
            return x
        def pair(a, b = "default"):
            return a + b
        def variadic(a, *rest, **opts):
            return [a, len(rest), len(opts)]
        def keyword(a, *, b = "keyword"):
            return a + b
        record(pair(trace("x"), trace("y")), pair("z"), keyword("a"), variadic("b"))
        """);
    assertEquals(
        List.of(
            List.of("x"),
            List.of("y"),
            List.of("xy", "zdefault", "akeyword", List.of("b", BigInteger.ZERO, BigInteger.ZERO))),
        host.calls);
    var failure =
        assertThrows(EvaluationException.class, () -> host.run("def f(a, *, b): pass\nf(1, 2)"));
    assertTrue(failure.getMessage(), failure.getMessage().contains("too many arguments"));
    assertEquals(2, failure.location().line());
  }

  @Test
  public void functionsAndBranching() throws Exception {
    var host = new Host();
    host.run(
        """
        def collect(items, prefix = "", *, suffix = ".java"):
            selected = []
            for item in items:
                if item == "skip":
                    continue
                elif item == "stop":
                    break
                selected += [prefix + item + suffix]
            return selected

        def forward(*names, **options):
            return collect(names, **options)

        record(forward(*["main", "skip", "test", "stop", "ignored"], prefix = "src/"))
        record([str(x) for x in range(10) if x > 2 if x % 2 == 0])
        record(False and fail("oops"), "ok" or fail("oops"), "yes" if True else fail("oops"))
        record({}.get("a"), {"b": "B", "a": "A"}.keys(), 123456789012345678901234567890)
        """);
    assertEquals(List.of(List.of("src/main.java", "src/test.java")), host.calls.get(0));
    assertEquals(List.of(List.of("4", "6", "8")), host.calls.get(1));
    assertEquals(List.of(false, "ok", "yes"), host.calls.get(2));
    assertEquals(
        Arrays.asList(null, List.of("b", "a"), new BigInteger("123456789012345678901234567890")),
        host.calls.get(3));
    assertTrue(host.steps > 10);
  }

  @Test
  public void modulesAreExecutedOnceAndNeverReExportImports() throws Exception {
    var host = new Host();
    host.sources.put(":base.bzl", "record('once')\nNAME='doc'");
    host.sources.put(":a.bzl", "load(':base.bzl', 'NAME')\ndef a(): return NAME");
    host.sources.put(":b.bzl", "load(':base.bzl', 'NAME')\nB = NAME");
    host.run(
        """
        load(":a.bzl", alias = "a")
        load(":b.bzl", "B")
        record(alias(), B)
        """);
    assertEquals(List.of(List.of("once"), List.of("doc", "doc")), host.calls);
    assertThrows(EvaluationException.class, () -> host.run("load(':a.bzl', 'NAME')"));
  }

  @Test
  public void returnedLambdasRetainIndependentFramesAndFreezePrivateLocals() throws Exception {
    var host = new Host();
    host.sources.put(
        ":defs.bzl",
        """
        prefix = "value"
        def make(arg):
            cell = [arg]
            f = lambda: lambda suffix=arg: [prefix, cell, suffix]
            arg = "after"
            return f()
        a = make("one")
        b = make("two")
        """);
    host.run(
        """
        load(":defs.bzl", "a", "b")
        record(a(), b(suffix="override"))
        """);
    assertEquals(
        List.of(
            List.of("value", List.of("one"), "after"),
            List.of("value", List.of("two"), "override")),
        host.calls.getFirst());
    var cell = (List<?>) ((List<?>) host.calls.getFirst().getFirst()).get(1);
    assertThrows(UnsupportedOperationException.class, cell::clear);
  }

  @Test
  public void indexedAssignmentEvaluatesRightThenReceiverThenIndexOnce() throws Exception {
    var host = new Host();
    host.run(
        """
        xs = [0]
        def trace(label, value):
            record(label)
            return value
        def write():
            trace("receiver", xs)[trace("index", 0)] = trace("right", 42)
        write()
        record(xs)
        """);
    assertEquals(
        List.of(
            List.of("right"),
            List.of("receiver"),
            List.of("index"),
            List.of(List.of(BigInteger.valueOf(42)))),
        host.calls);
  }

  @Test
  public void loadedClosureCannotMutateCapturedState() {
    for (String write : List.of("xs[0] = 2", "xs.append(2)", "d.update(a=2)", "d['a'] = 2")) {
      var host = new Host();
      host.sources.put(
          ":frozen.bzl",
          """
          def make():
              xs = [1]
              d = {"a": 1}
              return lambda: (xs, d)
          data = make()
          """);
      var failure =
          assertThrows(
              EvaluationException.class,
              () -> host.run("load(':frozen.bzl', 'data')\nxs, d = data()\n" + write));
      assertTrue(failure.getMessage(), failure.getMessage().contains("trying to mutate a frozen"));
      assertEquals(3, failure.location().line());
    }
  }

  @Test
  public void cyclesAreReportedAtLoadAndFunctionSites() {
    var host = new Host();
    host.sources.put(":a.bzl", "load(':b.bzl','B')\nA = B");
    host.sources.put(":b.bzl", "load(':a.bzl','A')\nB = A");
    var cycle = assertThrows(EvaluationException.class, () -> host.run("load(':a.bzl','A')"));
    assertTrue(cycle.getMessage(), cycle.getMessage().contains(":a.bzl -> :b.bzl -> :a.bzl"));
    assertEquals(":b.bzl", cycle.location().file());
    var recursion =
        assertThrows(EvaluationException.class, () -> host.run("def f(): return f()\nf()"));
    assertTrue(recursion.getMessage(), recursion.getMessage().contains("recursive"));
  }

  @Test
  public void activeCallsTrackIndirectRecursionButReleaseReturnedTargets() throws Exception {
    var host = new Host();
    host.run("def f(x): return x + 1\ndef g(x): return f(f(x))\nrecord(g(2), g(4))");
    assertEquals(List.of(List.of(BigInteger.valueOf(4), BigInteger.valueOf(6))), host.calls);
    var recursive =
        assertThrows(
            EvaluationException.class,
            () -> host.run("def f(): return g()\ndef g(): return f()\nf()"));
    assertTrue(recursive.getMessage(), recursive.getMessage().contains("'f' called recursively"));
  }

  @Test
  public void directAndNestedReturnsStopAtTheSameStatementBudget() throws Exception {
    var host = new Host();
    host.run(
        """
        def choose(flag):
            if flag:
                return "nested"
            return "direct"
            record("unreachable")
        record(choose(True), choose(False))
        """);
    assertEquals(List.of(List.of("nested", "direct")), host.calls);
    assertEquals(6, host.steps);
  }

  @Test
  public void callbackArgumentsAreSnapshotsWithSource() throws Exception {
    var mutable = new ArrayList<>(List.of("before"));
    var host =
        new Host() {
          @Override
          public Object call(
              String name, List<Object> args, Map<String, Object> kwargs, Location at) {
            if (args.isEmpty()) return mutable;
            mutable.clear();
            assertEquals(new Location("test.star", 2, 8), at);
            assertEquals(List.of(List.of("before")), args);
            assertNull(kwargs.get("missing"));
            assertThrows(UnsupportedOperationException.class, args::clear);
            assertThrows(UnsupportedOperationException.class, ((List<?>) args.getFirst())::clear);
            assertThrows(UnsupportedOperationException.class, kwargs::clear);
            return null;
          }
        };
    host.run("data = record()\nrecord (data, missing=None)");
    assertTrue(mutable.isEmpty());
  }

  @Test
  public void tupleVarargsAndItemPairsRemainDistinctFromLists() throws Exception {
    var host = new Host();
    host.run(
        """
        def pack(*args, **kwargs):
            return args, tuple(kwargs.items())
        record(pack(), pack(*("a", "b"), **dict(x = "c")))
        record({pack(): "empty"}[((), ())], ("a",) != ["a"], ["a"] != ("a",))
        """);
    var empty = new Tuple(List.of());
    var pair = new Tuple(List.of("x", "c"));
    assertEquals(
        List.of(
            List.of(
                new Tuple(List.of(empty, empty)),
                new Tuple(List.of(new Tuple(List.of("a", "b")), new Tuple(List.of(pair))))),
            List.of("empty", true, true)),
        host.calls);
  }

  @Test
  public void evaluatesKeywordBeforeLaterTupleExpansion() throws Exception {
    var host = new Host();
    host.run(
        """
        def trace(x):
            record(x)
            return (x,)
        def pack(*args, **kwargs):
            return args, kwargs
        t, kw = pack(trace("a"), x = trace("b"), *trace("c"), **dict(y = trace("d")))
        record(t == (("a",), "c"), kw == {"x": ("b",), "y": ("d",)})
        """);
    assertEquals(
        List.of(List.of("a"), List.of("b"), List.of("c"), List.of("d"), List.of(true, true)),
        host.calls);
  }

  @Test
  public void tupleArgumentsRetainAliasesAndNestedMutation() throws Exception {
    var host =
        new Host() {
          @Override
          @SuppressWarnings("unchecked")
          public Object call(
              String name, List<Object> args, Map<String, Object> kwargs, Location at) {
            calls.add(args);
            var tuple = (Tuple) args.getFirst();
            var child = (List<Object>) tuple.items().getFirst();
            assertThrows(UnsupportedOperationException.class, tuple.items()::clear);
            assertNull(tuple.items().getLast());
            assertSame(child, args.get(1));
            if (calls.size() == 1) {
              child.add("added");
              return new Tuple(List.of(tuple, child));
            }
            assertSame(calls.getFirst().getFirst(), tuple);
            assertEquals("added", args.get(2));
            return null;
          }
        };
    host.run(
        """
        xs = []
        t = (xs, None)
        result = record(t, xs)
        record(result[0], result[1], xs[0])
        """);
    assertEquals(2, host.calls.size());
  }

  @Test
  public void tupleDefaultsFreezeTheirChildrenAtModulePublication() throws Exception {
    var host = new Host();
    host.sources.put(
        ":defs.bzl",
        """
        _T = (["safe"],)
        record(_T)
        def check(t = _T):
            record(t)
        """);
    host.run("load(':defs.bzl', 'check')\ncheck()");
    assertEquals(2, host.calls.size());
    var tuple = (Tuple) host.calls.getLast().getFirst();
    var child = (List<?>) tuple.items().getFirst();
    assertEquals(List.of("safe"), child);
    assertThrows(UnsupportedOperationException.class, child::clear);
  }

  @Test
  public void rejectsMutableKeysReturnedByHostBeforeCallingAgain() {
    for (var key : List.of(List.of(), new Tuple(List.of(List.of())))) {
      var host =
          new Host() {
            @Override
            public Object call(
                String name, List<Object> args, Map<String, Object> kwargs, Location at) {
              calls.add(args);
              return Map.of(key, "bad");
            }
          };
      var error = assertThrows(EvaluationException.class, () -> host.run("record()\nrecord()"));
      assertEquals(
          key instanceof Tuple ? "unhashable type: 'list'" : "unhashable key", error.getMessage());
      assertEquals(new Location("test.star", 1, 7), error.location());
      assertEquals(1, host.calls.size());
    }
  }

  @Test
  public void tupleSnapshotsRespectExpandedSizeDepthAndCycles() throws Exception {
    for (String child : List.of("(t, t)", "(t,)")) {
      var host = new Host();
      var error =
          assertThrows(
              EvaluationException.class,
              () ->
                  host.run(
                      """
                      def tree():
                          t = ("leaf",)
                          for i in range(100):
                              t = %s
                          return t
                      record(tree())
                      """
                          .formatted(child)));
      assertTrue(error.getMessage(), error.getMessage().contains("too deeply nested"));
      assertTrue(host.calls.isEmpty());
    }
    var host = new Host();
    var error =
        assertThrows(EvaluationException.class, () -> host.run("record(((1,) * 1000,) * 100)"));
    assertTrue(error.getMessage(), error.getMessage().contains("too large"));
    assertTrue(host.calls.isEmpty());

    var loop = new ArrayList<Object>();
    var cyclic = new Tuple(List.of(loop));
    loop.add(cyclic);
    var returning =
        new Host() {
          @Override
          public Object call(
              String name, List<Object> args, Map<String, Object> kwargs, Location at) {
            calls.add(args);
            return cyclic;
          }
        };
    returning.run("t = record()\nrecord(t, t[0][0] == t, repr(t))");
    assertEquals(2, returning.calls.size());
    var snapshot = (Tuple) returning.calls.getLast().getFirst();
    var nested = (List<?>) snapshot.items().getFirst();
    assertSame(snapshot, nested.getFirst());
    assertThrows(UnsupportedOperationException.class, nested::clear);
    assertEquals(Boolean.TRUE, returning.calls.getLast().get(1));
    assertEquals("([...],)", returning.calls.getLast().getLast());
  }

  @Test
  public void callbacksCanCreateCyclesAndRetainLiveAliases() throws Exception {
    var host =
        new Host() {
          @Override
          @SuppressWarnings("unchecked")
          public Object call(
              String name, List<Object> args, Map<String, Object> kwargs, Location at) {
            calls.add(args);
            var list = (List<Object>) args.getFirst();
            if (calls.size() == 1) {
              list.add(list);
              return list;
            }
            assertSame(calls.getFirst().getFirst(), list);
            assertSame(list, list.getFirst());
            assertEquals("late", list.getLast());
            return null;
          }
        };
    host.run("xs=[]\nalias=record(xs)\nxs.append('late')\nrecord(alias, len(xs[0]))");
    assertEquals(2, host.calls.size());
    assertEquals(BigInteger.TWO, host.calls.getLast().getLast());
  }

  @Test
  public void publishingACycleFreezesAllAliases() {
    var host = new Host();
    host.sources.put(":defs.bzl", "xs=[]\nd={'xs':xs}\nxs.append(d)");
    var ex =
        assertThrows(
            EvaluationException.class,
            () -> host.run("load(':defs.bzl','xs')\nrecord(xs)\nxs[0]['xs'].clear()"));
    assertTrue(ex.getMessage(), ex.getMessage().contains("trying to mutate a frozen list value"));
    assertEquals(1, host.calls.size());
    var xs = (List<?>) host.calls.getFirst().getFirst();
    var d = (Map<?, ?>) xs.getFirst();
    assertSame(xs, d.get("xs"));
    assertThrows(UnsupportedOperationException.class, xs::clear);
    assertThrows(UnsupportedOperationException.class, d::clear);
  }

  @Test
  public void callbacksPreserveAliasesAndDetachedChildren() throws Exception {
    var inserted = new ArrayList<Object>();
    var host =
        new Host() {
          @Override
          @SuppressWarnings("unchecked")
          public Object call(
              String name, List<Object> args, Map<String, Object> kwargs, Location at) {
            calls.add(args);
            assertThrows(UnsupportedOperationException.class, args::clear);
            assertThrows(UnsupportedOperationException.class, kwargs::clear);
            if (calls.size() == 1) {
              var box = (Map<Object, Object>) args.getFirst();
              var old = (List<Object>) box.put("items", inserted);
              assertSame(old, kwargs.get("alias"));
              old.add(null);
              return inserted;
            }
            if (calls.size() == 2) {
              assertSame(inserted, args.getFirst());
              assertSame(inserted, kwargs.get("alias"));
              inserted.add("new");
              return null;
            }
            assertSame(calls.getFirst().getFirst(), args.getFirst());
            assertEquals(List.of(Map.of("items", List.of("new")), true, "new"), args);
            return null;
          }
        };
    host.run(
        """
        old = []
        box = {"items": old}
        fresh = record(box, alias = old)
        record(fresh, alias = box["items"])
        record(box, old[0] == None, box["items"][0])
        """);
    assertEquals(3, host.calls.size());
  }

  @Test
  public void defaultHostUpdatesExistingContainersAndRejectsFrozenTargets() throws Exception {
    var host = new Host();
    var original = new ArrayList<Object>(List.of("old"));
    var box = new java.util.LinkedHashMap<Object, Object>();
    box.put("child", original);
    var child = new ArrayList<Object>();
    host.updateContainer(original, Arrays.asList(child, null, child));
    assertSame(original, box.get("child"));
    assertSame(child, original.getFirst());
    assertNull(original.get(1));
    assertSame(child, original.getLast());

    host.updateContainer(box, Map.of("new", original));
    assertEquals(Set.of("new"), box.keySet());
    assertSame(original, box.get("new"));
    for (var container : List.of(original, box)) {
      var frozen = host.toHost(container, true);
      var error = assertThrows(HostException.class, () -> host.updateContainer(frozen, container));
      assertTrue(error.getMessage(), error.getMessage().contains("frozen"));
    }
    assertSame(original, box.get("new"));
    assertEquals(3, original.size());
  }

  @Test
  public void augmentedIndexEvaluatesReceiverAndKeyOnceBeforeTheRightHandSide() throws Exception {
    var host = new Host();
    host.run(
        """
        trace = []
        table = {"item": 5}
        def observe(name, value):
            trace.append(name)
            return value
        def rhs():
            trace.append("rhs")
            table["item"] = 10
            return 2
        observe("receiver", table)[observe("key", "item")] += rhs()
        record(trace, table["item"])
        """);
    assertEquals(
        List.of(List.of(List.of("receiver", "key", "rhs"), BigInteger.valueOf(7))), host.calls);
  }

  @Test
  public void hostCanShareItsOwnContainerAcrossReturns() throws Exception {
    var shared = new ArrayList<Object>();
    var host =
        new Host() {
          @Override
          public boolean shareContainer(Object value) {
            return value == shared;
          }

          @Override
          public Object call(
              String name, List<Object> args, Map<String, Object> kwargs, Location at) {
            calls.add(args);
            if (args.isEmpty()) return shared;
            if (args.size() == 1) {
              assertSame(shared, args.getFirst());
              shared.add("item");
            } else {
              assertEquals(List.of("item", "item"), args);
            }
            return null;
          }
        };
    host.run(
        """
        xs = record()
        ys = record()
        record(xs)
        record(xs[0], ys[0])
        """);
    assertEquals(4, host.calls.size());
  }

  @Test
  public void publishedGlobalsAndDefaultsRemainFrozen() throws Exception {
    var host =
        new Host() {
          @Override
          public Object call(
              String name, List<Object> args, Map<String, Object> kwargs, Location at) {
            calls.add(args);
            if (calls.size() == 1) return null;
            var box = (Map<?, ?>) args.getFirst();
            assertThrows(UnsupportedOperationException.class, box::clear);
            assertThrows(UnsupportedOperationException.class, ((List<?>) box.get("xs"))::clear);
            assertThrows(UnsupportedOperationException.class, ((List<?>) args.getLast())::clear);
            return null;
          }
        };
    host.sources.put(
        ":defs.bzl",
        """
        _BOX = {"xs": [1]}
        record(_BOX)
        def check(xs = [2]):
            record(_BOX, xs)
        """);
    host.run("load(':defs.bzl', 'check')\ncheck()");
    assertEquals(2, host.calls.size());
  }

  @Test
  public void invalidWriteFailsAtCallbackWithoutReplay() {
    var host =
        new Host() {
          @Override
          @SuppressWarnings("unchecked")
          public Object call(
              String name, List<Object> args, Map<String, Object> kwargs, Location at) {
            calls.add(args);
            var list = (List<Object>) args.getFirst();
            list.add(new Object());
            return null;
          }
        };
    var ex =
        assertThrows(EvaluationException.class, () -> host.run("xs = []\nrecord(xs)\nrecord(xs)"));
    assertTrue(ex.getMessage(), ex.getMessage().contains("unsupported value"));
    assertEquals(new Location("test.star", 2, 7), ex.location());
    assertEquals(1, host.calls.size());
  }

  @Test
  public void noCallbacksBeforeStaticValidation() {
    var host = new Host();
    for (var bad :
        List.of(
            "def f(): return unknown",
            "x = 2 ** 3",
            "return True",
            "x = 1 < 2 < 3",
            "while True: pass",
            "x = {**{}}",
            "x = 2 is 2",
            "def f(a: int): pass")) {
      var ex = assertThrows(EvaluationException.class, () -> host.run("record('first')\n" + bad));
      assertTrue(bad, ex.isSyntaxError());
      assertTrue(host.calls.isEmpty());
    }
  }

  @Test
  public void interruptionsAndHostErrorsCrossTheGuestBoundary() {
    var cancelled = new InterruptedException("cancelled");
    var failure = new HostException("host rejected call");
    var host =
        new Host() {
          @Override
          public Object call(
              String name, List<Object> args, Map<String, Object> kwargs, Location at)
              throws HostException, InterruptedException {
            if (args.isEmpty()) throw cancelled;
            throw failure;
          }
        };
    assertSame(cancelled, assertThrows(InterruptedException.class, () -> host.run("record()")));
    var ex = assertThrows(EvaluationException.class, () -> host.run("record(False)"));
    assertSame(failure, ex.getCause());
    assertEquals(new Location("test.star", 1, 7), ex.location());
  }

  @Test
  public void snapshotsLimitRepeatedReferencesBeforeCallingHost() {
    var host = new Host();
    var ex =
        assertThrows(
            EvaluationException.class,
            () ->
                host.run(
                    """
                    def tree():
                        x = ["leaf"]
                        for i in range(20):
                            x = [x, x]
                        return x
                    record(tree())
                    """));
    assertTrue(ex.getMessage().contains("too large"));
    assertTrue(host.calls.isEmpty());
  }

  @Test
  public void cancellationReleasesNestedIterationWithoutReplayingTheCall() {
    var cancelled = new InterruptedException("stop");
    var host =
        new Host() {
          Object guarded;
          int exits;

          @Override
          public void setIterating(Object container, boolean active) {
            if (active) {
              assertNull(guarded);
              guarded = container;
            } else {
              assertSame(guarded, container);
              guarded = null;
              exits++;
            }
          }

          @Override
          public Object call(
              String name, List<Object> args, Map<String, Object> kwargs, Location at)
              throws InterruptedException {
            calls.add(args);
            assertSame(guarded, args.getFirst());
            throw cancelled;
          }
        };
    var thrown =
        assertThrows(
            InterruptedException.class,
            () -> host.run("xs = [1]\nresult = [record(xs) for x in xs for y in xs]"));
    assertSame(cancelled, thrown);
    assertNull(host.guarded);
    assertEquals(1, host.exits);
    assertEquals(1, host.calls.size());
    assertEquals(4, host.steps);
  }

  @Test
  public void chargesEveryGeneratorIterationEvenWhenFiltersRejectIt() {
    var host =
        new Host() {
          @Override
          public long maxSteps() {
            return 3;
          }
        };
    var ex =
        assertThrows(
            EvaluationException.class,
            () -> host.run("x = [i for i in [1, 2] for j in [1, 2, 3] if False]"));
    assertTrue(ex.getMessage(), ex.getMessage().contains("evaluation step limit exceeded"));
    assertEquals(4, host.steps);
    assertEquals(new Location("test.star", 1, 5), ex.location());
  }

  @Test
  public void budgetIncludesNestedLoops() {
    var host =
        new Host() {
          @Override
          public long maxSteps() {
            return 10;
          }
        };
    var ex =
        assertThrows(
            EvaluationException.class, () -> host.run("record([i for i in range(2147483647)])"));
    assertTrue(ex.getMessage().contains("step limit"));
    assertTrue(host.calls.isEmpty());
    assertEquals(11, host.steps);
  }

  @Test
  public void rangeLoopsVisitOnlyTheRequiredPrefix() throws Exception {
    var host = new Host();
    host.run(
        """
        def visit():
            for i in range(2, 1):
                record("empty")
            for i in range(2147483647):
                if i == 0:
                    continue
                record(str(i))
                break
            for i in range(5, -3, -2):
                if i == 1:
                    return str(i)
                record(str(i))
        record(visit())
        """);
    assertEquals(List.of(List.of("1"), List.of("5"), List.of("3"), List.of("1")), host.calls);
  }

  @Test
  public void rangeLoopsChargeTheSameStepsAsListLoops() throws Exception {
    var host =
        new Host() {
          @Override
          public long maxSteps() {
            return 10;
          }
        };
    String source = "def visit(xs):\n    for i in xs:\n        pass\nvisit(%s)";
    for (String input : List.of("range(2147483647)", "[0, 1, 2, 3, 4, 5, 6, 7, 8, 9]")) {
      var ex = assertThrows(EvaluationException.class, () -> host.run(source.formatted(input)));
      assertTrue(ex.getMessage(), ex.getMessage().contains("step limit"));
      assertEquals(11, host.steps);
      assertEquals(new Location("test.star", 2, 5), ex.location());
    }
  }

  @Test
  public void rangeComprehensionsKeepOrderAndFilterBeforeEmission() throws Exception {
    var host = new Host();
    host.run(
        """
        record([str(i) for i in range(5, -3, -2) if i != 1])
        record({str(i): str(j) for i in range(2) for j in range(i, 3)})
        record([i for i in range(2, 1)])
        """);
    assertEquals(
        List.of(
            List.of(List.of("5", "3", "-1")),
            List.of(Map.of("0", "2", "1", "2")),
            List.of(List.of())),
        host.calls);
  }

  @Test
  public void rangeComprehensionEvaluatesOnceAndKeepsMutableResults() throws Exception {
    var host = new Host();
    host.run(
        """
        def source(xs):
            record("source")
            return xs
        def item(i):
            record(str(i))
            return str(i)
        def collect(xs):
            return [item(i) for i in source(xs)]
        values = collect(range(5, -3, -2))
        alias = values
        values[0] = "first"
        values.append("last")
        record(alias)
        record(collect(["other"]), collect(range(0)))
        """);
    assertEquals(
        List.of(
            List.of("source"),
            List.of("5"),
            List.of("3"),
            List.of("1"),
            List.of("-1"),
            List.of(List.of("first", "3", "1", "-1", "last")),
            List.of("source"),
            List.of("other"),
            List.of("source"),
            List.of(List.of("other"), List.of())),
        host.calls);
  }

  @Test
  public void rangeProgressionsAreMutableListsAndPreserveAliasesAcrossHostCalls() throws Exception {
    var host =
        new Host() {
          @Override
          public Object call(String name, List<Object> args, Map<String, Object> kwargs, Location at) {
            if (args.getFirst() instanceof List<?> list) {
              assertSame(list, args.get(1));
              assertEquals(List.of(7, 5, 3, 1).stream().map(BigInteger::valueOf).toList(), list);
              list.clear();
            } else {
              calls.add(args);
            }
            return null;
          }
        };
    host.run(
        """
        def groups():
            result = []
            for offset in range(3):
                result.append([offset + i for i in range(2)])
            return result
        values = [i + 2 for i in range(5, -3, -2)]
        alias = values
        record(values, alias)
        items = groups()
        middle = items[1]
        middle[0] = 42
        middle.append(7)
        record(type(values), str(alias), str(items))
        """);
    assertEquals(List.of(List.of("list", "[]", "[[0, 1], [42, 2, 7], [2, 3]]")), host.calls);
  }

  @Test
  public void rangeProgressionsPreserveScopesAndNumericFallbacks() throws Exception {
    var host = new Host();
    host.run(
        """
        i = 3
        record(str([i + 1 for i in range(i)]), str(i))
        record(str([i + i for i in range(3)]), [i + 0.25 for i in range(2)])
        record(str([2147483647 + j for j in range(1, 3)]))
        record(str([j + 123456789012345678901 for j in range(2)]))
        record([late + j for j in range(0)])
        late = 9
        """);
    assertEquals(
        List.of(
            List.of("[1, 2, 3]", "3"),
            List.of("[0, 2, 4]", List.of(0.25, 1.25)),
            List.of("[2147483648, 2147483649]"),
            List.of("[123456789012345678901, 123456789012345678902]"),
            List.of(List.of())),
        host.calls);
  }

  @Test
  public void rangeProgressionsChargeBeforeReadingLocalsAndDoNotHoistHostReads() throws Exception {
    var host =
        new Host() {
          int reads;
          long limit = 10;

          @Override
          public long maxSteps() {
            return limit;
          }

          @Override
          public boolean isPredeclared(String name) {
            return name.equals("next") || super.isPredeclared(name);
          }

          @Override
          public Object predeclared(String name) throws HostException, InterruptedException {
            return name.equals("next") ? BigInteger.valueOf(++reads) : super.predeclared(name);
          }
        };
    host.run("record(str([next + i for i in range(3)]))");
    assertEquals(List.of(List.of("[1, 3, 5]")), host.calls);
    assertEquals(4, host.steps);
    host.limit = 1;
    var failure =
        assertThrows(
            EvaluationException.class,
            () -> host.run("record([late + i for i in range(1)])\nlate = 9"));
    assertTrue(failure.getMessage(), failure.getMessage().contains("step limit"));
    assertEquals(2, host.steps);
  }

  @Test
  public void progressionStepsMatchEagerIterationAtEveryBudgetBoundary() throws Exception {
    var host =
        new Host() {
          long limit;

          @Override
          public long maxSteps() {
            return limit;
          }
        };
    for (String input : List.of("range(307, 300, -2)", "[307, 305, 303, 301]")) {
      String source = "record(str([i + 9 for i in " + input + "]))";
      for (host.limit = 1; host.limit < 5; host.limit++) {
        var error = assertThrows(EvaluationException.class, () -> host.run(source));
        assertTrue(error.getMessage(), error.getMessage().contains("step limit"));
        assertEquals(new Location("test.star", 1, 12), error.location());
        assertEquals(host.limit + 1, host.steps);
        assertTrue(host.calls.isEmpty());
      }
      host.run(source);
      assertEquals(5, host.steps);
      assertEquals(List.of(List.of("[316, 314, 312, 310]")), host.calls);
      host.calls.clear();
    }
    host.limit = 2;
    host.run("record(str([i for i in range(1)]))");
    assertEquals(2, host.steps);
    assertEquals(List.of(List.of("[0]")), host.calls);
  }

  @Test
  public void progressionBindingsStayPrivateAndCapturedIndicesAreEvaluated() throws Exception {
    var host = new Host();
    host.run(
        """
        i = 300
        items = [i + 2 for i in range(i, 305)]
        readers = [lambda saved=i: saved for i in range(300, 305)]
        record(str(items), str([read() for read in readers]), str(i))
        """);
    assertEquals(
        List.of(List.of("[302, 303, 304, 305, 306]", "[300, 301, 302, 303, 304]", "300")),
        host.calls);
  }

  @Test
  public void rangeComprehensionPreservesStepsAndFirstError() {
    var host =
        new Host() {
          @Override
          public long maxSteps() {
            return 4;
          }
        };
    for (String input : List.of("range(8)", "[0, 1, 2, 3, 4, 5, 6, 7]")) {
      var error =
          assertThrows(
              EvaluationException.class, () -> host.run("record([1 // i for i in " + input + "])"));
      assertTrue(error.getMessage(), error.getMessage().contains("integer division by zero"));
      assertEquals(2, host.steps);
      var budget =
          assertThrows(
              EvaluationException.class, () -> host.run("record([i for i in " + input + "])"));
      assertTrue(budget.getMessage(), budget.getMessage().contains("step limit"));
      assertEquals(5, host.steps);
      assertTrue(host.calls.isEmpty());
    }
  }

  @Test
  public void guestKeysRunOnceInInputOrderAndPreserveTies() throws Exception {
    var host = new Host();
    host.run(
        """
        def size(value):
            record(value)
            return len(value)
        xs = ["a", "bc", "d", "ef"]
        record(sorted(xs, key = size, reverse = True), xs)
        record(min("bc", "ef", key = size), max(("a", "d"), key = size))
        """);
    assertEquals(
        List.of(
            List.of("a"),
            List.of("bc"),
            List.of("d"),
            List.of("ef"),
            List.of(List.of("bc", "ef", "a", "d"), List.of("a", "bc", "d", "ef")),
            List.of("bc"),
            List.of("ef"),
            List.of("a"),
            List.of("d"),
            List.of("bc", "a")),
        host.calls);
  }

  @Test
  public void hostKeysKeepTheBuiltinCallSiteAndStopImmediatelyOnCancellation() {
    var cancelled = new InterruptedException("cancel key");
    var host =
        new Host() {
          @Override
          public Object call(
              String name, List<Object> args, Map<String, Object> kwargs, Location at)
              throws InterruptedException {
            assertEquals(new Location("test.star", 1, 7), at);
            assertTrue(kwargs.isEmpty());
            calls.add(args);
            if (calls.size() == 2) throw cancelled;
            return args.getFirst();
          }
        };
    var failure =
        assertThrows(
            InterruptedException.class, () -> host.run("sorted(['b', 'a', 'c'], key = record)"));
    assertSame(cancelled, failure);
    assertEquals(List.of(List.of("b"), List.of("a")), host.calls);
  }

  @Test
  public void keyBudgetStopsBeforeTheNextCallback() {
    var host =
        new Host() {
          @Override
          public long maxSteps() {
            return 2;
          }
        };
    var failure =
        assertThrows(
            EvaluationException.class, () -> host.run("max(['a', 'b', 'c'], key = record)"));
    assertEquals(new Location("test.star", 1, 4), failure.location());
    assertTrue(
        failure.getMessage(), failure.getMessage().contains("evaluation step limit exceeded"));
    assertEquals(List.of(List.of("a")), host.calls);
    assertEquals(3, host.steps);
  }

  @Test
  public void keyErrorsPreserveGuestFunctionLocationWithoutReplayingWork() {
    var host = new Host();
    var failure =
        assertThrows(
            EvaluationException.class,
            () ->
                host.run(
                    """
                    def key(x):
                        record(x)
                        return int(x)
                    sorted(["1", "oops", "2"], key = key)
                    """));
    assertEquals(new Location("test.star", 3, 15), failure.location());
    assertTrue(failure.getMessage(), failure.getMessage().contains("invalid base-10 literal"));
    assertEquals(List.of(List.of("1"), List.of("oops")), host.calls);
  }

  @Test
  public void repeatedFailuresDoNotPoisonCachedEvaluation() throws Exception {
    try (var cache = new StarlarkEngine.BuildCache()) {
      var names = Set.of("record");
      String code = "x = [None]\nx[0] = x\nrecord(x)\nrecord(x)";
      for (int i = 0; i < 3; i++) {
        var limited =
            new Host() {
              @Override
              public long maxHostElements() {
                return 3;
              }
            };
        var failure =
            assertThrows(
                EvaluationException.class, () -> cache.execute("BUILD", code, names, limited));
        assertEquals("evaluation host element limit exceeded", failure.getMessage());
        assertEquals(1, limited.calls.size());
        var interrupted =
            new Host() {
              @Override
              public Object call(
                  String name, List<Object> args, Map<String, Object> kwargs, Location at) {
                calls.add(args);
                Thread.currentThread().interrupt();
                return null;
              }
            };
        try {
          assertThrows(
              InterruptedException.class,
              () -> cache.execute("BUILD", "record()", names, interrupted));
          assertEquals(1, interrupted.calls.size());
        } finally {
          Thread.interrupted();
        }
        var fresh = new Host();
        cache.execute("BUILD", code, names, fresh);
        assertEquals(2, fresh.calls.size());
        assertSame(fresh.calls.get(0).get(0), fresh.calls.get(1).get(0));
      }
    }
  }

  @Test
  public void acyclicCallAndLoadChainsAreBounded() throws Exception {
    var host = new Host();
    var code = new StringBuilder("def f0():\n    return 0\n");
    for (int i = 1; i <= 110; i++) {
      code.append("def f" + i + "():\n    return f" + (i - 1) + "()\n");
      host.sources.put(":" + i + ".bzl", "load(':" + (i - 1) + ".bzl', 'x')\n");
    }
    host.sources.put(":0.bzl", "x = 0");
    var calls = assertThrows(EvaluationException.class, () -> host.run(code + "record(f110())"));
    assertTrue(calls.getMessage(), calls.getMessage().contains("function call depth"));
    var loads = assertThrows(EvaluationException.class, () -> host.run("load(':110.bzl', 'x')"));
    assertTrue(loads.getMessage(), loads.getMessage().contains("module load depth"));
    assertTrue(host.calls.isEmpty());
  }
}
