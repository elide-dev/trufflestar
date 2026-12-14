package dev.trufflestar;

import static org.junit.Assert.*;

import com.oracle.graal.python.pegparser.sst.CmpOpTy;
import com.oracle.graal.python.pegparser.sst.OperatorTy;
import com.oracle.graal.python.pegparser.sst.UnaryOpTy;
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
    assertThrows(StarException.class, () -> call("range", BigInteger.valueOf(Integer.MAX_VALUE)));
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
    error(message, () -> call("range", limit.add(ONE)));
    error(message, () -> Values.binary(OperatorTy.Mult, ONE.shiftLeft(1 << 20), TWO, AT));
    error(message, () -> Values.binary(OperatorTy.Mult, limit, List.of(ONE, TWO), AT));
    error(message, () -> Values.binary(OperatorTy.Mult, "ab", limit, AT));
    error(message, () -> method("a".repeat(1024), "replace", "a", "b".repeat(1025)));
  }

  @Test
  public void failuresKeepMessagesAndCallSites() {
    error("division by zero", () -> Values.binary(OperatorTy.Mod, ONE, ZERO, AT));
    error("invalid shift count", () -> Values.binary(OperatorTy.RShift, TWO, ONE.negate(), AT));
    error("cannot repeat bool", () -> Values.binary(OperatorTy.Mult, true, ONE, AT));
    error("range expects 1 to 3 arguments, got 0", () -> call("range"));
    error("fail: 1 2", () -> call("fail", ONE, TWO));
    error("key not found in dictionary", () -> Values.index(Map.of(), "k", AT));
    error("unhashable type: list", () -> method(Map.of(), "get", List.of()));
    error("expected string, got int", () -> method(",", "join", List.of(ONE)));
    error(
        "join does not accept named arguments",
        () -> Values.method(",", "join", List.of(), Map.of("items", List.of()), AT));
    error(
        "get does not accept named arguments",
        () -> Values.method(Map.of(), "get", List.of(), Map.of("key", "k"), AT));
    error("incomplete format specifier", () -> Values.binary(OperatorTy.Mod, "%", ONE, AT));
  }
}
