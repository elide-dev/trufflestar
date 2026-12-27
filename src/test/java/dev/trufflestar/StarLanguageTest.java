package dev.trufflestar;

import static java.nio.charset.StandardCharsets.ISO_8859_1;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.Assert.*;

import java.util.List;
import java.util.Set;
import org.graalvm.polyglot.Context;
import org.graalvm.polyglot.PolyglotException;
import org.graalvm.polyglot.ResourceLimits;
import org.graalvm.polyglot.Source;
import org.graalvm.polyglot.Value;
import org.junit.After;
import org.junit.Test;

public final class StarLanguageTest {
  private final Context context = newContext();

  private static Context newContext() {
    return Context.newBuilder("starlark").option("engine.WarnInterpreterOnly", "false").build();
  }

  private static Context withStatementLimit(long limit) {
    return Context.newBuilder("starlark")
        .option("engine.WarnInterpreterOnly", "false")
        .resourceLimits(ResourceLimits.newBuilder().statementLimit(limit, null).build())
        .build();
  }

  @After
  public void close() {
    context.close();
  }

  private static Source source(String name, String text) {
    return Source.newBuilder("starlark", text, name).buildLiteral();
  }

  private Value build(String text) {
    return context.eval(source("BUILD.bazel", text));
  }

  private PolyglotException failure(String file, String text) {
    var ex = assertThrows(PolyglotException.class, () -> context.eval(source(file, text)));
    assertTrue(ex.toString(), ex.isGuestException());
    assertFalse(ex.toString(), ex.isInternalError());
    assertNotNull(ex.toString(), ex.getSourceLocation());
    return ex;
  }

  @Test
  public void nestedDefinitionsCaptureLiveSlotsAndEvaluateDefaultsOnce() {
    context.eval(
        source(
            "defs.bzl",
            """
            def make(seed):
                def inner(prefix = seed):
                    return prefix + seed
                seed += "!"
                return inner

            def choose(use_first):
                if use_first:
                    def value(): return make("A")
                else:
                    def value(): return make("B")
                return value()
            """));
    var targets =
        build(
            """
            load(":defs.bzl", "choose")
            a = choose(True)
            b = choose(False)
            filegroup(name = a() + b() + a("x"), srcs = [])
            """);
    assertEquals("AA!BB!xA!", targets.getArrayElement(0).getMember("name").asString());
    failure("BUILD.bazel", "def disallowed(): pass");
  }

  @Test
  public void nestedDefinitionsResolveForwardAndUninitializedLocals() {
    for (String read : List.of("print(outer)", "print(outer)\n        outer = 3")) {
      var error =
          failure(
              "capture.star",
              """
              def make():
                  def inner():
                      %s
                  inner()
                  outer = 1
              make()
              """
                  .formatted(read));
      assertTrue(error.getMessage(), error.getMessage().contains("read before assignment"));
      assertEquals("outer", error.getSourceLocation().getCharacters().toString());
    }
  }

  @Test
  public void polyglotLimitCountsGuestStatements() {
    var program = source("BUILD", "x = 'target'\nfilegroup(name=x, srcs=[])");
    try (var allowed = withStatementLimit(2)) {
      var result = allowed.eval(program);
      assertEquals("target", result.getArrayElement(0).getMember("name").asString());
    }
    var limited = withStatementLimit(1);
    try {
      var error = assertThrows(PolyglotException.class, () -> limited.eval(program));
      assertTrue(error.toString(), error.isCancelled());
      assertTrue(error.toString(), error.isResourceExhausted());
    } finally {
      // An ordinary close rethrows the cancellation when a statement limit has fired.
      limited.close(true);
    }
  }

  @Test
  public void compactComprehensionRemainsOneInstrumentedStatement() {
    var program =
        source(
            "BUILD",
            "values = [10000 + i for i in range(4096)]\n"
                + "filegroup(name=str(values[-1]), srcs=[])");
    try (var allowed = withStatementLimit(2)) {
      var result = allowed.eval(program);
      assertEquals("14095", result.getArrayElement(0).getMember("name").asString());
    }
    var limited = withStatementLimit(1);
    try {
      var error = assertThrows(PolyglotException.class, () -> limited.eval(program));
      assertTrue(error.toString(), error.isResourceExhausted());
    } finally {
      limited.close(true);
    }
  }

  @Test
  public void tripleQuotedStringsRetainPhysicalCrLfExceptInContinuations() {
    var item =
        build(
                "filegroup(name='x', srcs=["
                    + "'''a\r\nb\\\r\nc\\101''', r'''a\r\nb\\\r\nc\\101'''])")
            .getArrayElement(0);
    assertEquals(List.of("a\r\nbcA", "a\r\nb\\\nc\\101"), item.getMember("srcs").as(List.class));
  }

  @Test
  public void diagnosticPointsToEscapeInUnicodeAndBytePreservingBazelSources() {
    String prefix = "# 📘\r\nx = '''é\r\n📘\\";
    String text = prefix + "x41'''";
    var unicode = failure("BUILD", text).getSourceLocation();
    assertEquals(prefix.length(), unicode.getCharIndex());
    assertEquals(3, unicode.getStartLine());
    assertEquals("x", unicode.getCharacters().toString());

    // The package loader gives each input byte a Latin-1 code unit.
    var bytes = failure("BUILD", new String(text.getBytes(UTF_8), ISO_8859_1)).getSourceLocation();
    assertEquals(prefix.getBytes(UTF_8).length, bytes.getCharIndex());
    assertEquals(3, bytes.getStartLine());
    assertEquals("x", bytes.getCharacters().toString());
  }

  @Test
  public void escapedNewlinesPreserveIndentationAndFollowingLocations() {
    for (String newline : List.of("\n", "\r\n")) {
      String text = "s = \"foo\\" + newline + "  bar\"" + newline;
      var item = build(text + "filegroup(name='x', srcs=[s])").getArrayElement(0);
      assertEquals(List.of("foo  bar"), item.getMember("srcs").as(List.class));
      var ex = failure("BUILD", text + "other = '\\q'");
      assertTrue(ex.isSyntaxError());
      assertEquals(3, ex.getSourceLocation().getStartLine());
      assertTrue(ex.getMessage().contains("invalid escape sequence"));
    }
  }

  @Test
  public void rawAndOctalStrings() {
    var item =
        build("filegroup(name='x', srcs=[r'\\q\\400', '\\1\\12\\1010\\377', r'it\\'s'])")
            .getArrayElement(0);
    assertEquals(
        List.of("\\q\\400", "\1\nA0\u00ff", "it\\'s"), item.getMember("srcs").as(List.class));
    for (String invalid :
        List.of("'\\400'", "'\\777'", "'\\8'", "'\\x41'", "rb'x'", "r'a' 'b'", "r'\\'")) {
      assertTrue(invalid, failure("BUILD", "x = " + invalid).isSyntaxError());
    }
  }

  @Test
  public void immutableStructuredResult() {
    assertEquals(0, build("# empty package").getArraySize());
    var result =
        build(
            """
            PREFIX = "doc/"
            filegroup(name = 'ab' + 'c', srcs = [PREFIX + "one"] + ["two"])
            filegroup(srcs = [], name = "empty")
            """);
    assertEquals(2, result.getArraySize());
    var first = result.getArrayElement(0);
    assertEquals(Set.of("name", "srcs"), first.getMemberKeys());
    assertEquals("abc", first.getMember("name").asString());
    assertEquals("doc/one", first.getMember("srcs").getArrayElement(0).asString());
    assertEquals("two", first.getMember("srcs").getArrayElement(1).asString());
    assertEquals(0, result.getArrayElement(1).getMember("srcs").getArraySize());
    assertThrows(UnsupportedOperationException.class, () -> first.putMember("name", "changed"));
    assertThrows(UnsupportedOperationException.class, () -> result.setArrayElement(0, "changed"));
  }

  @Test
  public void assertIsAnIdentifierInStarlark() {
    var result = build("assert = ['ok']\nfilegroup(name='test', srcs=assert)");
    assertEquals("ok", result.getArrayElement(0).getMember("srcs").getArrayElement(0).asString());
    assertTrue(failure("BUILD", "assert False").isSyntaxError());
  }

  @Test
  public void boundMethodsEvaluateTheReceiverOnceAndRetainIt() {
    var targets =
        context.eval(
            source(
                "methods.star",
                """
                def make():
                    filegroup(name = "once", srcs = [])
                    return {"name": "manual"}
                def apply(native, key):
                    read = native.get
                    return read(key)
                read = make().get
                methods = [read("name").upper, "/".join]
                filegroup(name = methods[0](), srcs = [
                    methods[1]([read("name"), "first"]),
                    apply({"item": "second"}, "item"),
                    type(read),
                    repr(read),
                ])
                """));
    assertEquals(2, targets.getArraySize());
    assertEquals("once", targets.getArrayElement(0).getMember("name").asString());
    var result = targets.getArrayElement(1);
    assertEquals("MANUAL", result.getMember("name").asString());
    assertEquals(
        List.of(
            "manual/first",
            "second",
            "builtin_function_or_method",
            "<built-in method get of dict value>"),
        result.getMember("srcs").as(List.class));
  }

  @Test
  public void builtinAliasesPreserveReceiversAndDictionaryValues() {
    var result =
        build(
                """
                positive, digest, create = abs, hash, dict
                lookup, present, names = getattr, hasattr, dir
                srcs = []
                add = lookup(srcs, "append")
                table = create([("files", srcs), ("other", [])], other = srcs)
                add(str(positive(-42)))
                lookup(table["other"], "append")(str(digest("abc")))
                lookup({}, "files", table["files"]).append(names(srcs)[0])
                filegroup(name = "yes" if present(srcs, "append") else "no", srcs = srcs)
                """)
            .getArrayElement(0);
    assertEquals("yes", result.getMember("name").asString());
    assertEquals(List.of("42", "96354", "append"), result.getMember("srcs").as(List.class));
  }

  @Test
  public void builtinArgumentFailuresUseAliasCallLocation() {
    for (var call :
        List.of(
            "abs(False)",
            "hash(None)",
            "dict([(1, 2), 3])",
            "dir()",
            "getattr(1, 'missing')",
            "hasattr([], 2)")) {
      int start = call.indexOf('(');
      var ex =
          failure(
              "BUILD", "alias = " + call.substring(0, start) + "\nalias" + call.substring(start));
      assertFalse(ex.isSyntaxError());
      assertEquals(2, ex.getSourceLocation().getStartLine());
      assertEquals(6, ex.getSourceLocation().getStartColumn());
      assertEquals("(", ex.getSourceLocation().getCharacters().toString());
    }
  }

  @Test
  public void attributeErrorsPointToTheDotAndCallErrorsToTheOpeningParenthesis() {
    for (String expr :
        List.of("('x').missing", "{}.missing", "(1,).missing", "'x'.upper().missing")) {
      String source = "x = " + expr + "(fail('argument evaluated'))";
      var error = failure("BUILD", source);
      assertFalse(error.isSyntaxError());
      assertTrue(error.getMessage(), error.getMessage().contains("no field or method 'missing'"));
      assertEquals(".", error.getSourceLocation().getCharacters().toString());
      assertEquals(source.indexOf(".missing") + 1, error.getSourceLocation().getStartColumn());
    }
    var error = failure("BUILD", "upper = 'foo'.upper\nx = upper(42)");
    assertFalse(error.isSyntaxError());
    assertEquals(2, error.getSourceLocation().getStartLine());
    assertEquals(10, error.getSourceLocation().getStartColumn());
    assertEquals("(", error.getSourceLocation().getCharacters().toString());
  }

  @Test
  public void comprehensionHasItsOwnScope() {
    var first =
        build(
                """
                x = ["one", "two"]
                y = ["p/" + x for x in x]
                filegroup(name = "docs", srcs = y + x)
                """)
            .getArrayElement(0);
    assertEquals(List.of("p/one", "p/two", "one", "two"), first.getMember("srcs").as(List.class));
    assertTrue(failure("BUILD", "a = [v for v in []]\nb = v").isSyntaxError());
  }

  @Test
  public void functionTargetsShareSlotsWithParametersAndBranches() {
    var first =
        context
            .eval(
                source(
                    "targets.star",
                    """
                    def collect(x):
                        for x in [x, "two"]:
                            if x == "one":
                                saved = x
                            x += ".md"
                        return [saved, x]
                    filegroup(name = "docs", srcs = collect("one"))
                    """))
            .getArrayElement(0);
    assertEquals(List.of("one", "two.md"), first.getMember("srcs").as(List.class));
  }

  @Test
  public void unpacksNestedTargetsInAssignmentsAndLoops() {
    var first =
        context
            .eval(
                source(
                    "targets.star",
                    """
                    a, [b, c] = ["one", ["two", "three"]]
                    def collect(a):
                        for [a, (b, tail)] in [[a, ["second", []]], ["last", ["final", []]]]:
                            if a == "one":
                                first = a + b
                            [] = tail
                        return [first, a, b]
                    filegroup(name = "docs", srcs = collect(a) + [b, c])
                    """))
            .getArrayElement(0);
    assertEquals(
        List.of("onesecond", "last", "final", "two", "three"),
        first.getMember("srcs").as(List.class));
  }

  @Test
  public void tupleLiteralsUnpackAndPreserveTypeThroughSlices() {
    var first =
        build(
                """
                () = ()
                [a, (b,)] = "one", ("two",)
                (c, d,) = ("three", "four")
                pairs = {("one", "two"): (a, b, c, d)}
                xs = pairs[a, b][::-2] + (a,)
                filegroup(name = type(xs), srcs = list(xs) + [repr((None,)), repr(())])
                """)
            .getArrayElement(0);
    assertEquals("tuple", first.getMember("name").asString());
    assertEquals(
        List.of("four", "two", "one", "(None,)", "()"), first.getMember("srcs").as(List.class));

    for (String source : List.of("a, b, = 1, 2", "a, b = 1, 2,", "a = 1,")) {
      var error = failure("BUILD", source);
      assertTrue(error.toString(), error.isSyntaxError());
      assertTrue(error.getMessage(), error.getMessage().contains("Trailing comma"));
    }
    var shortTuple = failure("BUILD", "(x, y) = (1,)");
    assertEquals("(x, y)", shortTuple.getSourceLocation().getCharacters().toString());
    assertTrue(shortTuple.getMessage(), shortTuple.getMessage().contains("too few values"));
    var longTuple = failure("BUILD", "() = (1, 2)");
    assertTrue(longTuple.getMessage(), longTuple.getMessage().contains("too many values"));

    var invalid = failure("BUILD", "x = {(a,): b for a, b in [(1, 2), ([], 3)]}");
    assertTrue(invalid.getMessage(), invalid.getMessage().contains("unhashable type: 'list'"));
    assertEquals("(a,)", invalid.getSourceLocation().getCharacters().toString());
  }

  @Test
  public void tupleAllocationLimitsApplyBeforeMaterializingResults() {
    for (var expr :
        List.of(
            "(1, 2) * 1048576",
            "tuple(range(1048576)) + (1,)",
            "list(range(1048577))",
            "sorted(range(1048577))",
            "tuple(range(1048577))")) {
      var ex = failure("BUILD", "x = " + expr);
      assertTrue(ex.getMessage(), ex.getMessage().contains("result exceeds size limit"));
      assertEquals(
          expr.contains("1048577") ? "(" : expr, ex.getSourceLocation().getCharacters().toString());
    }
  }

  @Test
  public void tupleKeyHashingBoundsDepthAndRepeatedReferences() {
    for (String child : List.of("(k, k)", "(k,)")) {
      var ex =
          failure(
              "tuple.star",
              """
              def table():
                  k = (1,)
                  for i in range(101):
                      k = %s
                  return {k: 1}
              table()
              """
                  .formatted(child));
      assertTrue(ex.getMessage(), ex.getMessage().contains("too deeply nested"));
      assertEquals("{k: 1}", ex.getSourceLocation().getCharacters().toString());
    }
    var ex = failure("BUILD", "x = {((1,) * 1024,) * 1024: 1}");
    assertTrue(ex.getMessage(), ex.getMessage().contains("result exceeds size limit"));
  }

  @Test
  public void reportsUnpackingFailuresAtTheirTargetSpans() {
    var nested = failure("BUILD", "a, [b, c] = [1, [2]]");
    assertFalse(nested.isSyntaxError());
    assertTrue(
        nested.getMessage(),
        nested.getMessage().contains("too few values to unpack (got 1, want 2)"));
    assertEquals("[b, c]", nested.getSourceLocation().getCharacters().toString());

    var loop =
        failure("targets.star", "def f():\n    for (a, b) in [[1, 2, 3]]:\n        pass\nf()");
    assertFalse(loop.isSyntaxError());
    assertTrue(
        loop.getMessage(), loop.getMessage().contains("too many values to unpack (got 3, want 2)"));
    assertEquals("(a, b)", loop.getSourceLocation().getCharacters().toString());
    assertEquals(2, loop.getSourceLocation().getStartLine());

    var unsupported = failure("BUILD", "a[0], b = [1, 2]");
    assertTrue(unsupported.isSyntaxError());
    assertTrue(
        unsupported.getMessage(), unsupported.getMessage().contains("expected a single name"));
    assertEquals("a[0]", unsupported.getSourceLocation().getCharacters().toString());
  }

  @Test
  public void subscriptsPreserveValueKindsAndErrorSpan() {
    var first =
        build(
                """
                names = {"docs": ["one", "two"]}
                filegroup(name = "docs", srcs = [names["docs"][-1], "abc"[1]])
                """)
            .getArrayElement(0);
    assertEquals(List.of("two", "b"), first.getMember("srcs").as(List.class));

    var ex = failure("BUILD", "x = ['📘'][1]");
    assertFalse(ex.isSyntaxError());
    assertTrue(ex.getMessage(), ex.getMessage().contains("index out of range"));
    assertEquals("['📘'][1]", ex.getSourceLocation().getCharacters().toString());
  }

  @Test
  public void slicesUseDefaultsClippingAndUtf16Units() {
    var first =
        build(
                """
                xs = ["a", "b", "c", "d"]
                filegroup(
                    name = "docs",
                    srcs = xs[-2147483648:2147483647:2] +
                           xs[None:None:-2147483648] +
                           xs[:-1:-1] + [][::-1] +
                           ["📘z"[2:], "abc"[8:0:-1], "abc"[2:1]],
                )
                """)
            .getArrayElement(0);
    assertEquals(List.of("a", "c", "d", "z", "cb", ""), first.getMember("srcs").as(List.class));
  }

  @Test
  public void reportsSliceErrorsAtTheSubscriptSpan() {
    for (String[] invalid :
        List.of(
            new String[] {"['📘'][::0]", "slice step cannot be zero"},
            new String[] {"[1][False:]", "got bool for start index, want int"},
            new String[] {
              "[1][:2147483648]", "got 2147483648 for stop index, want value in signed 32-bit range"
            },
            new String[] {
              "[1][::-2147483649]",
              "got -2147483649 for slice step, want value in signed 32-bit range"
            },
            new String[] {"{}[:]", "invalid slice operand: dict"})) {
      var ex = failure("BUILD", "x = " + invalid[0]);
      assertFalse(ex.isSyntaxError());
      assertTrue(ex.getMessage(), ex.getMessage().contains(invalid[1]));
      assertEquals(invalid[0], ex.getSourceLocation().getCharacters().toString());
    }
  }

  @Test
  public void comprehensionFiltersAndNestedExpressionsUseTheirOwnSlots() {
    var first =
        build(
                """
                x = ["one", "two"]
                y = [[x + ".md" for x in [x]][0] + x for x in x if x != "two"]
                filegroup(name = "docs", srcs = y + x)
                """)
            .getArrayElement(0);
    assertEquals(List.of("one.mdone", "one", "two"), first.getMember("srcs").as(List.class));
  }

  @Test
  public void nestedComprehensionsReuseSlotsWithoutLeakingTheirNames() {
    var first =
        context
            .eval(
                source(
                    "comps.star",
                    """
                    numbers = [0, 1]
                    def repeat():
                        out = []
                        for i in numbers:
                            out = out + [x for unused in [0] if i == 0 or x == "ok" for x in ["ok"]]
                        return out
                    x = ["first", "second"]
                    result = [x for x in x for [x, y] in [[x + ".md", x]] if y != "second"]
                    empty = [x for x in x for v in []]
                    filegroup(name = "docs", srcs = repeat() + result + empty + x)
                    """))
            .getArrayElement(0);
    assertEquals(
        List.of("ok", "ok", "first.md", "first", "second"), first.getMember("srcs").as(List.class));
  }

  @Test
  public void comprehensionErrorsKeepScopesSpansAndLiteralSemantics() {
    var unassigned = failure("BUILD", "x = 99\ny = [x for i in [1] if x == 99 for x in [0]]");
    assertFalse(unassigned.isSyntaxError());
    assertTrue(
        unassigned.getMessage(),
        unassigned.getMessage().contains("local variable 'x' is referenced before assignment."));
    assertEquals(2, unassigned.getSourceLocation().getStartLine());
    assertEquals(24, unassigned.getSourceLocation().getStartColumn());

    var unpacking = failure("BUILD", "x = [i for i in [1] for [j, k] in [[1]]]");
    assertFalse(unpacking.isSyntaxError());
    assertTrue(unpacking.getMessage(), unpacking.getMessage().contains("too few values to unpack"));
    assertEquals("[j, k]", unpacking.getSourceLocation().getCharacters().toString());

    var unhashable = failure("BUILD", "x = {[i]: fail('must not run') for i in [1]}");
    assertTrue(
        unhashable.getMessage(), unhashable.getMessage().contains("unhashable type: 'list'"));
    assertEquals("[i]", unhashable.getSourceLocation().getCharacters().toString());

    var literal = failure("BUILD", "x = {'k': 1, 'k': 2}");
    assertTrue(literal.getMessage(), literal.getMessage().contains("duplicate dictionary key"));
  }

  @Test
  public void macroSeesItsDefiningModuleAndEachPackageGetsFreshState() {
    context.eval(
        source(
            "defs.bzl",
            """
            "Module docstring."
            def docs(stem, name):
                "Macro docstring."
                files = [stem + _SUFFIX]
                native.filegroup(name = name, srcs = files)
            _SUFFIX = ".md"
            """));
    var entry =
        source(
            "BUILD",
            """
            load(":defs.bzl", "docs")
            _SUFFIX = ".py"
            docs("one", name = "a")
            docs(name = "b", stem = "two")
            """);
    for (int i = 0; i < 2; i++) {
      var result = context.eval(entry);
      assertEquals(2, result.getArraySize());
      assertEquals(
          "two.md", result.getArrayElement(1).getMember("srcs").getArrayElement(0).asString());
    }
    try (var other = newContext()) {
      var ex = assertThrows(PolyglotException.class, () -> other.eval(entry));
      assertTrue(ex.getMessage().contains("no module supplied"));
    }
  }

  @Test
  public void failedModulesAreNeverPublished() {
    failure("bad.bzl", "X = [] + 'bad'");
    failure("BUILD", "load(':bad.bzl', 'X')");
    failure("BUILD", "load('//foo:defs.bzl', 'x')");
    context.eval(source("bad.bzl", "X = ['ok']\n_Y = []"));
    failure("bad.bzl", "X = []");
    failure("BUILD", "load(':bad.bzl', '_Y')");
    failure("BUILD", "load(':bad.bzl', 'missing')");
    var result = build("name = 'ok'\nload(':bad.bzl', 'X')\nfilegroup(name=name, srcs=X)");
    assertEquals("ok", result.getArrayElement(0).getMember("srcs").getArrayElement(0).asString());
  }

  @Test
  public void rejectsUnsupportedSyntaxBeforeExecution() {
    for (String snippet :
        List.of(
            "import os",
            "def f(): pass",
            "while True: pass",
            "x = 1.23j",
            "x = 1_2.3",
            "x = 1e3_4",
            "x = 1e309",
            "x = 'a' 'b'",
            "x = ('a'\n 'b')",
            "x = f'{abc}'",
            "x = R's'",
            "x = b's'",
            "x = '\\q'",
            "x = [s for s in [] if s is None]",
            "x = object.attr",
            "K = 'no'",
            "x = lambda y: y",
            "x = y = []",
            "x = []\nx = []",
            "filegroup('x', [])",
            "open('BUILD')",
            "load('', 'x')",
            "x = [",
            "filegroup(name='a', name='b', srcs=[])")) {
      var ex = failure("BUILD", "filegroup(name='bad', srcs='not a list')\n" + snippet);
      assertTrue(snippet + " -> " + ex, ex.isSyntaxError());
    }
    for (String snippet :
        List.of(
            "def f(x: int): pass",
            "def f(x): import sys",
            "def f(x): return y",
            "native.filegroup(name='a', srcs=[])",
            "x = []\nload(':d.bzl', 'f')",
            "def f(): load(':x.bzl', 'x')")) {
      assertTrue(failure("defs.bzl", snippet).isSyntaxError());
    }
  }

  @Test
  public void reportsGuestRuntimeFailures() {
    for (String snippet :
        List.of(
            "x = [] + 'x'",
            "x = x",
            "filegroup(name=[], srcs=[])",
            "filegroup(name='x', srcs=[[]])",
            "x = [c for c in 'abc']",
            "filegroup(name='x', srcs=[])\nfilegroup(name='x', srcs=[])")) {
      assertFalse(failure("BUILD", snippet).isSyntaxError());
    }
    context.eval(source("defs.bzl", "def f(a, b):\n    native.filegroup(name=a, srcs=b)"));
    for (String call : List.of("f('a')", "f('a', a=[])", "f(a='a', c=[])")) {
      assertFalse(failure("BUILD", "load(':defs.bzl', 'f')\n" + call).isSyntaxError());
    }
    var ex = failure("BUILD", "load(':defs.bzl', 'f')\nf('a', 'oops')");
    assertEquals("defs.bzl", ex.getSourceLocation().getSource().getName());
    assertEquals(2, ex.getSourceLocation().getStartLine());
  }

  @Test
  public void reportsPreciseSourceAfterSupplementaryCharacters() {
    var ex = failure("BUILD", "# heading\r\nx = ['📘', missing]\r\n");
    assertTrue(ex.isSyntaxError());
    assertEquals(2, ex.getSourceLocation().getStartLine());
    assertEquals("missing", ex.getSourceLocation().getCharacters().toString());
  }

  @Test
  public void floatsAndDivisionRetainTheirSourceSections() {
    var targets = build("filegroup(name = str(3 / 2), srcs = [str(.5), str(2.e1), str(-0.0)])");
    assertEquals("1.5", targets.getArrayElement(0).getMember("name").asString());
    assertEquals(
        List.of("0.5", "20.0", "-0.0"),
        targets.getArrayElement(0).getMember("srcs").as(List.class));
    var literal = failure("BUILD", "x = 1e309");
    assertTrue(literal.isSyntaxError());
    assertTrue(
        literal.getMessage(), literal.getMessage().contains("floating-point literal too large"));
    assertEquals("1e309", literal.getSourceLocation().getCharacters().toString());
    var division = failure("BUILD", "x = 1.25 / -0.0");
    assertFalse(division.isSyntaxError());
    assertTrue(
        division.getMessage(), division.getMessage().contains("floating-point division by zero"));
    assertEquals("1.25 / -0.0", division.getSourceLocation().getCharacters().toString());
  }
}
