package dev.trufflestar;

import static org.junit.Assert.*;

import com.oracle.graal.python.pegparser.sst.CmpOpTy;
import com.oracle.graal.python.pegparser.sst.OperatorTy;
import com.oracle.graal.python.pegparser.sst.UnaryOpTy;
import com.oracle.truffle.api.Truffle;
import com.oracle.truffle.api.frame.FrameDescriptor;
import com.oracle.truffle.api.frame.FrameSlotKind;
import com.oracle.truffle.api.nodes.Node;
import java.math.BigInteger;
import java.util.List;
import java.util.Map;
import org.junit.Test;

public final class ValuesTest {
  private static final Node AT = new Node() {};
  private static final BigInteger ONE = BigInteger.ONE;
  private static final BigInteger TWO = BigInteger.TWO;
  private static final BigInteger ZERO = BigInteger.ZERO;

  private static Object call(String name, Object... args) {
    return Values.builtin(name, List.of(args), Map.of(), AT);
  }

  private static Object method(Object receiver, String name, Object... args) {
    return Values.method(receiver, name, List.of(args), Map.of(), AT);
  }

  @Test
  public void integersRespectStarlarkFloorDivisionAndBooleans() {
    var three = BigInteger.valueOf(3);
    assertEquals(TWO.negate(), Values.binary(OperatorTy.FloorDiv, three.negate(), TWO, AT));
    assertEquals(ONE, Values.binary(OperatorTy.Mod, three.negate(), TWO, AT));
    assertEquals(ONE.negate(), Values.binary(OperatorTy.Mod, three, TWO.negate(), AT));
    var huge = ONE.shiftLeft(120);
    assertEquals(huge.add(ONE), Values.binary(OperatorTy.Add, huge, ONE, AT));
    assertEquals(TWO.negate(), Values.unary(UnaryOpTy.Invert, ONE, AT));
    assertFalse(Values.compare(CmpOpTy.Eq, true, ONE, AT));
    assertThrows(StarException.class, () -> Values.binary(OperatorTy.FloorDiv, ONE, ZERO, AT));
    assertThrows(StarException.class, () -> Values.binary(OperatorTy.Add, false, ONE, AT));
    assertThrows(
        StarException.class,
        () -> Values.binary(OperatorTy.LShift, ONE, BigInteger.valueOf(512), AT));
  }

  @Test
  public void rangesCrossCachedAndUncachedValuesWithoutNarrowing() {
    var range = call("range", BigInteger.valueOf(257), BigInteger.valueOf(-3), TWO.negate());
    assertEquals(BigInteger.valueOf(257), Values.index(range, ZERO, AT));
    assertEquals(BigInteger.valueOf(255), Values.index(range, ONE, AT));
    assertEquals(ONE.negate(), Values.index(range, ONE.negate(), AT));
    var min = BigInteger.valueOf(Integer.MIN_VALUE);
    var max = BigInteger.valueOf(Integer.MAX_VALUE);
    var wide = call("range", min, max, max);
    assertEquals(List.of(min, ONE.negate(), max.subtract(ONE)), call("list", wide));
  }

  @Test
  public void rangesPreserveTypeAndCheckBounds() {
    Object range = call("range", TWO, ZERO, ONE.negate());
    assertEquals("range", call("type", range));
    assertEquals(TWO, call("len", range));
    assertEquals(List.of(TWO, ONE), call("list", range));
    assertEquals(ONE, Values.index(range, ONE.negate(), AT));
    assertEquals(List.of(ONE, TWO), call("sorted", range));
    assertFalse(Values.compare(CmpOpTy.In, ZERO, range, AT));
    assertEquals(call("range", ZERO), call("range", TWO, ONE));
    assertFalse(Values.truth(call("range", ZERO)));
    assertThrows(StarException.class, () -> call("range", ZERO, TWO, ZERO));
    var max = BigInteger.valueOf(Integer.MAX_VALUE);
    assertEquals(max, call("len", call("range", max)));
    assertThrows(StarException.class, () -> call("range", max.add(ONE)));
    assertThrows(StarException.class, () -> Values.index(range, TWO, AT));
  }

  @Test
  public void dictionariesPreserveOrderAndRequireHashableKeys() {
    var map = Values.dict(List.of("b", "a"), List.of(ONE, Values.NONE), AT);
    assertEquals(List.of("b", "a"), Values.iterable(map, AT));
    assertEquals(List.of(ONE, Values.NONE), method(map, "values"));
    assertEquals(
        List.of(
            new StarlarkEngine.Tuple(List.of("b", ONE)),
            new StarlarkEngine.Tuple(List.of("a", Values.NONE))),
        method(map, "items"));
    assertEquals(ONE, Values.index(map, "b", AT));
    assertSame(Values.NONE, method(map, "get", "a", "default"));
    assertEquals("default", method(map, "get", "absent", "default"));
    assertEquals("{\"b\": 1, \"a\": None}", call("str", map));
    assertThrows(UnsupportedOperationException.class, () -> map.put("a", TWO));
    assertThrows(StarException.class, () -> Values.index(map, "absent", AT));
    assertThrows(StarException.class, () -> Values.dict(List.of("a", "a"), List.of(ONE, TWO), AT));
    assertThrows(StarException.class, () -> Values.dict(List.of(List.of()), List.of(ONE), AT));
  }

  @Test
  public void indexedWritesPreserveDictionarySnapshotsAndNumericKeys() {
    var original = Numbers.newDict();
    original.put(ONE, "initial");
    var dict = new Values.GuestDict(original);
    var state = new Execution(null);
    state.putDictItem(dict, 1.0, "first", AT);
    state.putDictItem(dict, TWO, "second", AT);
    assertEquals("initial", original.get(ONE));
    assertEquals(List.of(ONE, TWO), List.copyOf(dict.keySet()));
    var snapshot = dict.entrySet();
    var first = snapshot.iterator().next();
    state.putDictItem(dict, ONE, "updated", AT);
    state.putDictItem(dict, ZERO, "third", AT);
    assertEquals("first", first.getValue());
    assertEquals(2, snapshot.size());
    assertEquals("updated", dict.get(1.0));
    assertThrows(UnsupportedOperationException.class, () -> first.setValue("outside"));
    assertThrows(UnsupportedOperationException.class, () -> dict.remove(ONE));
    assertTrue(state.enterIteration(dict));
    assertThrows(StarException.class, () -> state.putDictItem(dict, ONE, "blocked", AT));
    state.leaveIteration(dict);
    assertEquals("updated", dict.get(ONE));
    state.replaceDict(dict, Map.of(), AT);
    state.putDictItem(dict, "after clear", ONE, AT);
    assertEquals(Map.of("after clear", ONE), dict);
  }

  @Test
  public void stringsAndLists() {
    assertEquals(List.of("a", "a"), Values.binary(OperatorTy.Mult, TWO, List.of("a"), AT));
    assertEquals("aa", Values.binary(OperatorTy.Mult, "a", TWO, AT));
    assertEquals("lib/File.java", Values.binary(OperatorTy.Mod, "lib/%s.java", "File", AT));
    assertEquals("2%", Values.binary(OperatorTy.Mod, "%d%%", TWO, AT));
    assertThrows(StarException.class, () -> Values.binary(OperatorTy.Mod, "%s%s", "x", AT));
    assertEquals("pkg/Foo", method("pkg/Foo.java", "removesuffix", ".java"));
    assertEquals("pkg/Foo", method("/", "join", List.of("pkg", "Foo")));
    assertEquals(List.of("a", "b", ""), method("a.b.", "split", "."));
    assertEquals("a_b_c", method("a.b.c", "replace", ".", "_"));
    assertEquals("b", Values.index("abc", ONE, AT));
    assertTrue(Values.compare(CmpOpTy.In, "bc", "abc", AT));
    assertEquals(
        List.of(TWO, ONE),
        Values.builtin("sorted", List.of(List.of(ONE, TWO)), Map.of("reverse", true), AT));
    assertFalse(Values.truth(Values.NONE));
    assertTrue(Values.truth("x"));
    assertThrows(StarException.class, () -> Values.iterable("abc", AT));
    assertThrows(StarException.class, () -> method("abc", "split", ""));
    assertThrows(StarException.class, () -> method("abc", "join", List.of(ONE)));
    assertThrows(
        StarException.class,
        () -> Values.binary(OperatorTy.Mult, BigInteger.valueOf(Integer.MAX_VALUE), "xx", AT));
  }

  @Test
  public void characterPredicatesFollowBazelCaseAndWhitespaceRules() {
    for (String name :
        List.of("isalpha", "isalnum", "isdigit", "isspace", "isupper", "islower", "istitle"))
      assertEquals(false, method("", name));
    assertEquals(true, method("\u0085\u00a0\u2008", "isspace"));
    assertEquals(false, method("\u001c", "isspace"));
    assertEquals(false, method("é", "isalpha"));
    assertEquals(true, method("٣", "isdigit"));
    assertEquals(false, method("٣", "islower"));
    assertEquals("Éa", method("ÉA", "lower"));
    assertEquals("éA", method("éa", "upper"));
    assertEquals("Usa-B2C", method("USA-b2c", "title"));
    var elements = (List<?>) method("ab", "elems");
    assertEquals(List.of("a", "b"), elements);
    assertThrows(UnsupportedOperationException.class, elements::clear);
    error(
        "partition() missing 1 required positional argument: sep", () -> method("ab", "partition"));
    error(
        "isalpha() got unexpected keyword argument 'bad'",
        () -> Values.method("a", "isalpha", List.of(), Map.of("bad", ONE), AT));
  }

  @Test
  public void replacementFieldsKeepTheirOwnNumbering() {
    assertEquals(
        "{a} x b",
        Values.method("{{{}}} {name} {}", "format", List.of("a", "b"), Map.of("name", "x"), AT));
    assertEquals("b a b", method("{01} {0} {1}", "format", "a", "b"));
    assertEquals("a", method("{-0}", "format", "a"));
    assertEquals("{}", method("{{}}", "format", "unused"));
    error(
        "Cannot mix manual and automatic numbering of positional fields",
        () -> method("{}{0}", "format", ONE));
    error("No replacement found for index -1", () -> method("{-1}", "format", ONE));
    error("Missing argument '2147483648'", () -> method("{2147483648}", "format"));
    error("Missing argument ':02'", () -> method("{:02}", "format", ONE));
    error("Invalid character '[' inside replacement field", () -> method("{a[0]}", "format"));
  }

  @Test
  public void percentConversionsKeepListsAsSingleValues() {
    assertEquals("100%", StringMethods.formatPercent("100%%", List.of(), AT));
    assertEquals(
        "1:%:\"x\":False",
        StringMethods.formatPercent("%d:%%:%r:%s", List.of(ONE, "x", false), AT));
    assertEquals("[\"x\"]", StringMethods.format("%s", List.of("x"), AT));
    assertEquals(
        "\"\\x00\\x0c\\t\\n\\r\\\\\\\"\"", StringMethods.format("%r", "\000\f\t\n\r\\\"", AT));
    assertEquals(
        "ffffffff7fffffff", StringMethods.format("%x", BigInteger.valueOf(-2147483649L), AT));
    assertEquals("-10000000000000000", StringMethods.format("%x", ONE.shiftLeft(64).negate(), AT));
    assertEquals("1E+17", StringMethods.format("%G", BigInteger.TEN.pow(17), AT));
    assertEquals("2.000000e+00", StringMethods.format("%e", TWO, AT));
    error(
        "not enough arguments for format pattern \"%s\": ()",
        () -> StringMethods.formatPercent("%s", List.of(), AT));
    error(
        "not enough arguments for format pattern \"%s%s%s\": (1, 2)",
        () -> StringMethods.formatPercent("%s%s%s", List.of(ONE, TWO), AT));
  }

  @Test
  public void separatorsAndCountsAreLiteralAndBounded() {
    assertEquals(List.of("", "", ""), method(".*.*", "split", ".*", ONE.negate()));
    assertEquals(
        List.of("a/b", ""),
        Values.method("a/b/", "rsplit", List.of("/"), Map.of("maxsplit", ONE), AT));
    assertEquals(List.of("", "ab", ""), method("\rab\r\n\n", "splitlines"));
    assertEquals("x", method("\205\240x\013", "strip"));
    assertEquals("\u2003x\u2003", method("\u2003x\u2003", "strip"));
    assertEquals("!a!b", method("ab", "replace", "", "!", TWO));
    assertEquals("a", method("aaa", "replace", "aa", ""));
    assertEquals("!", method("", "replace", "", "!"));
    assertEquals("xab", method("abab", "replace", "ab", "x", ONE));
    error(
        "in call to split(), parameter 'sep' got value of type 'int', want 'string'",
        () -> Values.method("a", "split", List.of("a"), Map.of("sep", TWO), AT));
    error(
        "strip() got unexpected keyword argument 'char' (did you mean 'chars'?)",
        () -> Values.method("a", "strip", List.of(), Map.of("char", "a"), AT));
    error(
        "split() got multiple values for argument 'sep'",
        () -> Values.method("a", "split", List.of("a"), Map.of("sep", "b"), AT));
    error(
        "replace() missing 2 required positional arguments: old, new",
        () -> method("a", "replace"));
    error(
        "in call to strip(), parameter 'chars' got value of type 'int', want 'string or NoneType'",
        () -> method("a", "strip", ZERO));
    error(
        "got 2147483648 for maxsplit, want value in signed 32-bit range",
        () -> method("", "split", ",", ONE.shiftLeft(31)));
  }

  @Test
  public void searchClampsBoundsAndReportsAbsolutePositions() {
    assertEquals(ONE, method("abc", "find", "b", TWO.negate(), Values.NONE));
    assertEquals(ONE.negate(), method("abc", "rfind", "bc", ZERO, TWO));
    assertEquals(TWO, method("abc", "rfind", "", TWO, ZERO));
    assertEquals(TWO, method("aaaa", "count", "aa"));
    assertEquals(ONE, method("abc", "count", "", TWO, ZERO));
    assertEquals(true, method("abc", "endswith", "a", BigInteger.valueOf(Integer.MIN_VALUE), ONE));
    assertEquals(false, method("abc", "startswith", "ab", ZERO, ONE));
    assertTrue(StringMethods.matches("abc", "startswith", List.of("z", "ab"), AT));
    error(
        "at index 1 of sub, got element of type int, want string",
        () -> StringMethods.matches("abc", "endswith", List.of("c", ONE), AT));
    error("substring not found", () -> method("abc", "rindex", "c", ZERO, ONE));
    error(
        "in call to find(), parameter 'end' got value of type 'bool', want 'int or NoneType'",
        () -> method("", "find", "", ZERO, true));
  }

  private static void error(String message, Runnable action) {
    var failure = assertThrows(StarException.class, action::run);
    assertEquals(message, failure.getMessage());
    assertSame(AT, failure.getLocation());
  }

  @Test
  public void dispatchPreservesMixedOperationsAndShallowCopies() {
    var child = Values.list(List.of(ONE));
    var left = Values.list(List.of(child));
    var both = (List<?>) Values.binary(OperatorTy.Add, left, left, AT);
    assertNotSame(left, both);
    assertSame(child, both.get(0));
    assertSame(child, both.get(1));
    assertEquals(List.of(), Values.binary(OperatorTy.Mult, left, ONE.negate(), AT));
    assertEquals("xx", Values.binary(OperatorTy.Mult, TWO, "x", AT));
    assertEquals("1", Values.binary(OperatorTy.Mod, "%s", ONE, AT));
    assertEquals(ZERO, Values.binary(OperatorTy.Mod, TWO, ONE, AT));
    assertEquals(BigInteger.valueOf(3), Values.binary(OperatorTy.BitOr, ONE, TWO, AT));
    var merged = Values.binary(OperatorTy.BitOr, Map.of("x", ONE), Map.of("x", TWO), AT);
    assertEquals(Map.of("x", TWO), merged);
    assertEquals(true, Values.unary(UnaryOpTy.Not, Values.NONE, AT));
  }

  @Test
  public void allocationLimitsSurviveDispatch() {
    var limit = BigInteger.valueOf(1 << 20);
    String message = "result exceeds size limit of 1048576";
    assertEquals(limit, call("len", call("range", limit)));
    var full = call("range", limit);
    error(message, () -> call("zip", full, full));
    error(message, () -> call("enumerate", full));
    error(message, () -> call("int", "f".repeat(262145), BigInteger.valueOf(16)));
    assertEquals(List.of(), call("zip", full, List.of()));
    error(message, () -> call("list", call("range", limit.add(ONE))));
    error(message, () -> Values.binary(OperatorTy.Mult, ONE.shiftLeft(1 << 20), TWO, AT));
    error(message, () -> Values.binary(OperatorTy.Mult, limit, List.of(ONE, TWO), AT));
    error(message, () -> Values.binary(OperatorTy.Mult, "ab", limit, AT));
    String large = "a".repeat(1 << 20);
    error(message, () -> method("{0}{0}", "format", large));
    error(message, () -> StringMethods.format("%s!", large, AT));
    error(message, () -> StringMethods.format("%r", "\f".repeat(1 << 19), AT));
    error(message, () -> method(large, "split", "a"));
    error(message, () -> method(large + "b", "elems"));
    error(message, () -> method(large + "b", "title"));
    error(message, () -> method("abc", "replace", "", large, ONE));
    assertEquals(large, method("aaa", "replace", "aaa", large, ONE));
    assertEquals(large, method("{}", "format", large));
    error(message, () -> method("a".repeat(1024), "replace", "a", "b".repeat(1025)));
  }

  @Test
  public void failuresKeepMessagesAndCallSites() {
    error("integer modulo by zero", () -> Values.binary(OperatorTy.Mod, ONE, ZERO, AT));
    error("invalid shift count", () -> Values.binary(OperatorTy.RShift, TWO, ONE.negate(), AT));
    error("cannot repeat bool", () -> Values.binary(OperatorTy.Mult, true, ONE, AT));
    error("range expects 1 to 3 arguments, got 0", () -> call("range"));
    error("fail: 1 2", () -> call("fail", ONE, TWO));
    error("key \"k\" not found in dictionary", () -> Values.index(Map.of(), "k", AT));
    error("unhashable type: 'list'", () -> method(Map.of(), "get", List.of()));
    error(
        "expected string for sequence element 0, got '1' of type int",
        () -> method(",", "join", List.of(ONE)));
    error(
        "join() got unexpected keyword argument 'items'",
        () -> Values.method(",", "join", List.of(), Map.of("items", List.of()), AT));
    error(
        "get() got named argument for positional-only parameter 'key'",
        () -> Values.method(Map.of(), "get", List.of(), Map.of("key", "k"), AT));
    error(
        "incomplete format pattern ends with %: \"%\"",
        () -> Values.binary(OperatorTy.Mod, "%", ONE, AT));
  }

  @Test
  public void extremaUseTheFirstTiedItemAndCompareInInputOrder() {
    var first = Values.list(List.of(ONE));
    var second = Values.list(List.of(ONE));
    assertSame(first, call("max", first, second));
    assertSame(first, call("min", List.of(first, second)));
    assertSame(
        first,
        Values.builtin(
            "min", List.of(first, second), Map.of("key", new Expression.Builtin("len")), AT));
    assertEquals(TWO, call("max", call("range", BigInteger.valueOf(3))));
    assertEquals(false, call("min", true, false));
    error("expected at least one item", () -> call("max", List.of()));
    error("type 'string' is not iterable", () -> call("min", "abc"));
    error("unsupported comparison: int <=> string", () -> call("max", List.of(ONE), List.of("a")));
    error(
        "unsupported comparison: int <=> string",
        () -> Values.builtin("sorted", List.of(List.of(ONE, "a")), Map.of("reverse", true), AT));
  }

  @Test
  public void intValidatesTheSignPrefixAndExplicitBase() {
    assertEquals(ONE, call("int", true));
    assertEquals(ZERO, call("int", false));
    assertEquals(ONE.negate(), call("int", "-0B01", ZERO));
    assertEquals(BigInteger.valueOf(2832), call("int", "0b10", BigInteger.valueOf(16)));
    assertEquals(BigInteger.valueOf(42), call("int", "+042"));
    assertEquals(ONE.shiftLeft(120), call("int", ONE.shiftLeft(120).toString()));
    error("invalid base-10 literal: \"0-1\"", () -> call("int", "0-1"));
    error("invalid base-16 literal: \"0x+1\"", () -> call("int", "0x+1", ZERO));
    error("invalid base-10 literal: \"0x1\"", () -> call("int", "0x1"));
    error("invalid base 1 (want 2 <= base <= 36)", () -> call("int", "1", ONE));
    error(
        "got 2147483648 for base, want value in signed 32-bit range",
        () -> call("int", "1", ONE.shiftLeft(31)));
    error(
        "int() got named argument for positional-only parameter 'x'",
        () -> Values.builtin("int", List.of(), Map.of("x", true), AT));
    error(
        "int() got multiple values for argument 'base'",
        () -> Values.builtin("int", List.of("1", TWO), Map.of("base", TWO), AT));
  }

  @Test
  public void tupleRowsAndReversedListsKeepShallowAliases() {
    var child = Values.list(List.of(ONE));
    var input = Values.list(List.of(child, "last"));
    var zipped = (List<?>) call("zip", input, List.of("a"));
    assertEquals(1, zipped.size());
    var pair = (StarlarkEngine.Tuple) zipped.getFirst();
    assertSame(child, pair.items().getFirst());
    assertEquals("a", pair.items().getLast());
    var indexed = (List<?>) call("enumerate", input, ONE.negate());
    assertEquals(new StarlarkEngine.Tuple(List.of(ZERO, "last")), indexed.getLast());
    assertSame(child, ((StarlarkEngine.Tuple) indexed.getFirst()).items().getLast());
    var reverse = (List<?>) call("reversed", input);
    assertSame(child, reverse.getLast());
    assertSame(child, input.getFirst());
    assertEquals(List.of(), call("zip"));
    error("type 'NoneType' is not iterable", () -> call("zip", List.of(), Values.NONE));
    error("enumerate() missing 1 required positional argument: list", () -> call("enumerate"));
    error("sorted() missing 1 required positional argument: iterable", () -> call("sorted"));
    error("reversed() missing 1 required positional argument: sequence", () -> call("reversed"));
  }

  @Test
  public void mutationPreservesIdentitiesAcrossRecursiveAssignments() {
    var state = new Execution(null);
    var list = Values.list(List.of(ONE));
    var other = Values.list(List.of(ONE));
    var dict = Values.dict(List.of("child"), List.of(list), AT);
    var tuple = Values.tuple(List.of(dict), AT);
    state.replaceList(list, List.of(list), AT);
    assertSame(list, list.getFirst());
    state.replaceList(list, List.of(tuple), AT);
    assertSame(tuple, list.getFirst());
    assertSame(list, dict.get("child"));
    state.replaceDict(dict, Map.of("self", tuple), AT);
    assertSame(tuple, dict.get("self"));
    state.replaceDict(dict, Map.of("child", list), AT);
    state.replaceList(list, List.of(other, other), AT);
    state.replaceList(other, List.of(TWO), AT);
    assertSame(other, list.getFirst());
    assertSame(other, list.getLast());
    assertEquals(List.of(List.of(TWO), List.of(TWO)), dict.get("child"));
    assertThrows(UnsupportedOperationException.class, () -> list.add(TWO));
    state.replaceDict(dict, Map.of("child", other), AT);
    assertSame(other, ((Map<?, ?>) tuple.items().getFirst()).get("child"));
    assertThrows(UnsupportedOperationException.class, () -> dict.put("key", TWO));
  }

  @Test
  public void recursiveRenderingLimitsBothDepthAndExpansion() {
    var state = new Execution(null);
    var list = Values.list(List.of());
    Object nested = list;
    for (int i = 0; i < 20_000; i++) nested = List.of(nested);
    var chain = List.of(nested);
    state.replaceList(list, chain, AT);
    error("value too deeply nested to render", () -> call("repr", list));
    var foreign = new java.util.ArrayList<Object>();
    foreign.add(foreign);
    state.replaceList(list, List.of(foreign), AT);
    assertSame(foreign, list.getFirst());
    assertEquals("[[...]]", call("repr", list));
    Object dag = List.of(ONE);
    for (int i = 0; i < 60; i++) dag = List.of(dag, dag);
    state.replaceList(list, List.of(dag), AT);
    assertSame(dag, list.getFirst());
    error("result exceeds size limit of 1048576", () -> call("repr", list));
  }

  @Test
  public void recursiveEqualityStillChecksSiblingsAndOrderingIsBounded() {
    var state = new Execution(null);
    var a = Values.list(List.of());
    var b = Values.list(List.of());
    state.replaceList(a, List.of(a, ONE), AT);
    state.replaceList(b, List.of(b, ONE), AT);
    assertTrue(Values.compare(CmpOpTy.Eq, a, b, AT));
    state.replaceList(b, List.of(b, TWO), AT);
    assertFalse(Values.compare(CmpOpTy.Eq, a, b, AT));
    error("comparison too deeply nested", () -> Values.order(a, b, AT));
  }

  @Test
  public void mutationRejectsReadOnlySnapshotsAndOversizeReplacements() {
    var state = new Execution(null);
    error(
        "trying to mutate a frozen list value",
        () -> state.replaceList(List.of(), List.of(ONE), AT));
    error(
        "trying to mutate a frozen dict value",
        () -> state.replaceDict(Map.of(), Map.of("a", TWO), AT));
    var list = Values.list(List.of(TWO));
    error(
        "result exceeds size limit of 1048576",
        () -> state.replaceList(list, java.util.Collections.nCopies(1048577, ONE), AT));
    assertEquals(List.of(TWO), list);
  }

  @Test
  public void iterationLocksOnlyTheActiveContainer() {
    var state = new Execution(null);
    var list = Values.list(List.of(ONE));
    var equal = Values.list(List.of(ONE));
    var dict = Values.dict(List.of("a"), List.of(list), AT);
    assertTrue(state.enterIteration(list));
    assertFalse(state.enterIteration(list));
    assertTrue(state.enterIteration(dict));
    state.replaceList(equal, List.of(TWO), AT);
    error(
        "list value is temporarily immutable due to active for-loop iteration",
        () -> state.replaceList(dict.get("a"), List.of(), AT));
    error(
        "dict value is temporarily immutable due to active for-loop iteration",
        () -> state.replaceDict(dict, Map.of(), AT));
    state.leaveIteration(list);
    state.leaveIteration(dict);
    state.replaceList(list, List.of(TWO), AT);
    assertEquals(List.of(TWO), dict.get("a"));
    state.replaceDict(dict, Map.of(), AT);
    assertTrue(dict.isEmpty());
  }

  @Test
  public void publishedContainersFreezeThroughTupleAndDictionaryAliases() {
    var state = new Execution(null);
    var list = Values.list(List.of(ONE));
    var dict = Values.dict(List.of("items"), List.of(list), AT);
    var builder = FrameDescriptor.newBuilder();
    int slot = builder.addSlot(FrameSlotKind.Object, "published", null);
    var frame = Truffle.getRuntime().createMaterializedFrame(new Object[0], builder.build());
    frame.setObject(slot, Values.tuple(List.of(dict), AT));
    state.publish("defs.bzl", new StarLanguage.Module(Map.of("published", slot), frame), AT);
    error("trying to mutate a frozen list value", () -> state.replaceList(list, List.of(TWO), AT));
    error("trying to mutate a frozen dict value", () -> state.replaceDict(dict, Map.of(), AT));
    assertEquals(List.of(ONE), dict.get("items"));
    var unrelated = Values.list(List.of(ONE));
    state.replaceList(unrelated, List.of(TWO), AT);
    assertEquals(List.of(TWO), unrelated);
  }

  @Test
  public void floatingArithmeticKeepsSignedZeroAndReportsTheOperator() {
    assertEquals(0.5, Values.binary(OperatorTy.Div, ONE, TWO, AT));
    assertEquals(-2.0, Values.binary(OperatorTy.FloorDiv, -3.5, TWO, AT));
    assertEquals(0.5, Values.binary(OperatorTy.Mod, -3.5, TWO, AT));
    assertEquals(-0.5, Values.binary(OperatorTy.Mod, 3.5, TWO.negate(), AT));
    assertEquals(-0.0, Values.binary(OperatorTy.Mod, -2.0, TWO, AT));
    assertEquals(-0.0, Values.unary(UnaryOpTy.USub, 0.0, AT));
    assertEquals(
        Double.POSITIVE_INFINITY, Values.binary(OperatorTy.Mult, Double.MAX_VALUE, TWO, AT));
    error("floating-point division by zero", () -> Values.binary(OperatorTy.Div, ONE, -0.0, AT));
    error("floating-point modulo by zero", () -> Values.binary(OperatorTy.Mod, 2.0, ZERO, AT));
    error("integer division by zero", () -> Values.binary(OperatorTy.FloorDiv, ONE, 0.0, AT));
    error("unsupported unary operation: ~float", () -> Values.unary(UnaryOpTy.Invert, 3.0, AT));
    error(
        "int too large to convert to float",
        () -> Values.binary(OperatorTy.Add, ONE.shiftLeft(1024), 2.0, AT));
  }

  @Test
  public void numericKeysPreserveTheFirstSpellingAndUseExactComparison() {
    var dict = Numbers.newDict();
    dict.put(-0.0, ONE);
    dict.put(ZERO, TWO);
    assertEquals(List.of(-0.0), List.copyOf(dict.keySet()));
    assertEquals(TWO, dict.get(0.0));
    assertEquals(TWO, dict.remove(ZERO));
    assertFalse(dict.containsKey(-0.0));
    var rounded = 1e23;
    var exact = new BigInteger("99999999999999991611392");
    assertEquals(exact, call("int", rounded));
    assertTrue(Values.compare(CmpOpTy.Eq, rounded, exact, AT));
    assertTrue(Values.compare(CmpOpTy.Gt, exact.add(ONE), rounded, AT));
    assertTrue(Values.compare(CmpOpTy.Lt, rounded, exact.add(ONE), AT));
    dict.put(Values.tuple(List.of(rounded, ONE), AT), "first");
    dict.put(Values.tuple(List.of(exact, 1.0), AT), "second");
    assertEquals(1, dict.size());
    assertEquals("second", dict.get(Values.tuple(List.of(exact, ONE), AT)));
    assertFalse(dict.containsKey(Values.tuple(List.of(exact.add(ONE), ONE), AT)));
    assertFalse(Values.compare(CmpOpTy.Eq, true, 1.0, AT));
    assertTrue(Values.compare(CmpOpTy.Eq, Double.NaN, Double.NaN, AT));
    assertTrue(Values.compare(CmpOpTy.Lt, Double.POSITIVE_INFINITY, Double.NaN, AT));
    assertTrue(Values.compare(CmpOpTy.Lt, ONE.shiftLeft(2048), Double.POSITIVE_INFINITY, AT));
  }

  @Test
  public void floatConversionsAndFormattingMatchBazel() {
    assertEquals(0.0, call("float"));
    assertEquals(1.0, call("float", true));
    assertEquals(0.5, call("float", " .5 "));
    assertEquals(Double.NEGATIVE_INFINITY, call("float", "-INFINITY"));
    assertEquals(Double.NaN, call("float", "+NaN"));
    assertEquals("1e-05", call("repr", 1e-5));
    assertEquals("0.125", StringMethods.format("%g", 0.125, AT));
    assertEquals("3", StringMethods.format("%d", 3.75, AT));
    error("empty string", () -> call("float", ""));
    error("invalid float literal: Infinity", () -> call("float", "Infinity"));
    error("invalid float literal: 1f", () -> call("float", "1f"));
    error("can't convert float +inf to int", () -> call("int", Double.POSITIVE_INFINITY));
    error("got nan, want a finite number", () -> StringMethods.format("%d", Double.NaN, AT));
  }
}
