package dev.trufflestar;

import static dev.trufflestar.Builtins.arity;
import static dev.trufflestar.Numbers.integer;
import static dev.trufflestar.Values.NONE;
import static dev.trufflestar.Values.checkSize;
import static dev.trufflestar.Values.key;
import static dev.trufflestar.Values.type;

import com.oracle.graal.python.pegparser.sst.OperatorTy;
import com.oracle.truffle.api.nodes.Node;
import dev.trufflestar.StarlarkEngine.Tuple;
import dev.trufflestar.Values.GuestDict;
import dev.trufflestar.Values.GuestList;
import java.math.BigInteger;
import java.util.AbstractList;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Sequence and dictionary operations, including the lazy range representation. */
final class Sequences {
  private Sequences() {}

  static Object binary(OperatorTy op, Object x, Object y, Node at) {
    if (op == OperatorTy.Add) {
      if (x instanceof String a && y instanceof String b) {
        checkSize((long) a.length() + b.length(), at);
        return a + b;
      }
      if ((x instanceof Tuple && y instanceof Tuple)
          || (x instanceof List<?> && y instanceof List<?>)) {
        var a = iterable(x, at);
        var b = iterable(y, at);
        checkSize((long) a.size() + b.size(), at);
        var result = new ArrayList<Object>(a.size() + b.size());
        result.addAll(a);
        result.addAll(b);
        return x instanceof Tuple ? new Tuple(result) : new GuestList(result);
      }
    }
    if (op == OperatorTy.Mult) {
      if (x instanceof BigInteger i) return repeat(y, i, at);
      if (y instanceof BigInteger i) return repeat(x, i, at);
    }
    if (op == OperatorTy.BitOr && x instanceof Map<?, ?> a && y instanceof Map<?, ?> b) {
      var result = Numbers.newDict(a);
      result.putAll(b);
      return new GuestDict(result);
    }
    if ((x instanceof Tuple || y instanceof Tuple)
        && (op == OperatorTy.Add || op == OperatorTy.Mult)) {
      String symbol = op == OperatorTy.Add ? "+" : "*";
      throw new StarException(
          "unsupported binary operation: " + type(x) + " " + symbol + " " + type(y), at);
    }
    throw new StarException("unsupported operation: " + type(x) + " " + op + " " + type(y), at);
  }

  private static Object repeat(Object x, BigInteger count, Node at) {
    int n = Math.max(0, integer(count, at));
    if (x instanceof String s) {
      checkSize((long) n * s.length(), at);
      return s.repeat(n);
    }
    if (x instanceof Tuple || x instanceof List<?>) {
      var list = iterable(x, at);
      if (list.isEmpty()) return x instanceof Tuple ? x : new GuestList(List.of());
      checkSize((long) n * list.size(), at);
      var result = new ArrayList<>(n * list.size());
      for (int i = 0; i < n; i++) result.addAll(list);
      return x instanceof Tuple ? new Tuple(result) : new GuestList(result);
    }
    throw new StarException("cannot repeat " + type(x), at);
  }

  static Map<Object, Object> dict(List<Object> keys, List<Object> values, Node at) {
    var result = Numbers.newDict();
    for (int i = 0; i < keys.size(); i++) {
      if (result.put(key(keys.get(i), at), values.get(i)) != null) {
        if (keys.get(i) instanceof Tuple || keys.get(i) instanceof Number)
          throw new StarException(
              "dictionary expression has duplicate key: "
                  + StringMethods.text(keys.get(i), true, at),
              at);
        throw new StarException("duplicate dictionary key", at);
      }
    }
    return new GuestDict(result);
  }

  static List<?> iterable(Object value, Node at) {
    var items = iterableOrNull(value);
    if (items == null) throw new StarException(type(value) + " is not iterable", at);
    return items;
  }

  static List<?> iterableOrNull(Object value) {
    if (value instanceof Tuple tuple) return tuple.items();
    if (value instanceof List<?> list) return list;
    if (value instanceof Map<?, ?> map) return List.copyOf(map.keySet());
    if (value instanceof Range range) return range.elements();
    return null;
  }

  static Object index(Object x, Object subscript, Node at) {
    if (x instanceof Map<?, ?> map) {
      Object result = map.get(key(subscript, at));
      if (result == null && (subscript instanceof Tuple || subscript instanceof Double))
        throw new StarException(
            "key " + StringMethods.text(subscript, true, at) + " not found in dictionary", at);
      if (result == null) throw new StarException("key not found in dictionary", at);
      return result;
    }
    int n = length(x, at);
    if (x instanceof Tuple || subscript instanceof Double) {
      if (!(subscript instanceof BigInteger number))
        throw new StarException("got " + type(subscript) + " for sequence index, want int", at);
      if (number.bitLength() > 31)
        throw new StarException(
            "got " + number + " for sequence index, want value in signed 32-bit range", at);
    }
    int i = integer(subscript, at);
    if (i < 0) i += n;
    if ((i < 0 || i >= n) && x instanceof Tuple)
      throw new StarException(
          "index out of range (index is " + subscript + ", but sequence has " + n + " elements)",
          at);
    if (i < 0 || i >= n) throw new StarException("index out of range", at);
    if (x instanceof String s) return s.substring(i, i + 1);
    return iterable(x, at).get(i);
  }

  // Match Bazel's Java string indexing. The Go interpreter counts UTF-8 bytes instead.
  static int length(Object x, Node at) {
    if (x instanceof String s) return s.length();
    if (x instanceof Map<?, ?> m) return m.size();
    if (x instanceof Range r) return r.size;
    return iterable(x, at).size();
  }

  record Range(int start, int stop, int step, int size) {
    static Range create(List<Object> args, Node at) {
      int start = args.size() == 1 ? 0 : integer(args.get(0), at);
      int stop = integer(args.get(args.size() == 1 ? 0 : 1), at);
      int step = args.size() == 3 ? integer(args.get(2), at) : 1;
      if (step == 0) throw new StarException("range step must not be zero", at);
      long size = Math.max(0, Math.ceilDiv((long) stop - start, step));
      checkSize(size, at);
      return new Range(start, stop, step, (int) size);
    }

    List<BigInteger> elements() {
      return new AbstractList<>() {
        @Override
        public int size() {
          return size;
        }

        @Override
        public BigInteger get(int i) {
          java.util.Objects.checkIndex(i, size);
          return BigInteger.valueOf(start + (long) i * step);
        }
      };
    }

    boolean contains(Object x, Node at) {
      if (x instanceof Double) return false;
      if (!(x instanceof BigInteger n)) throw new StarException("expected int in range", at);
      if (n.bitLength() > 31) return false;
      long delta = n.longValue() - start;
      return delta % step == 0 && delta / step >= 0 && delta / step < size;
    }

    @Override
    public boolean equals(Object other) {
      return other instanceof Range r
          && size == r.size
          && (size == 0 || start == r.start)
          && (size < 2 || step == r.step);
    }

    @Override
    public int hashCode() {
      return java.util.Objects.hash(size, size == 0 ? 0 : start, size < 2 ? 0 : step);
    }

    @Override
    public String toString() {
      if (step != 1) return "range(" + start + ", " + stop + ", " + step + ")";
      return "range(" + (start == 0 ? "" : start + ", ") + stop + ")";
    }
  }

  private static void atMostOne(String name, List<Object> args, Node at) {
    if (args.size() > 1)
      throw new StarException(
          name + "() accepts no more than 1 positional argument but got " + args.size(), at);
  }

  private static Object addItems(
      List<?> list, String name, List<Object> args, Map<String, Object> kwargs, Node at) {
    boolean append = name.equals("append");
    String param = append ? "item" : "items";
    List<?> extra = args;
    if (!append && !args.isEmpty()) {
      Object arg = args.getFirst();
      extra = iterableOrNull(arg);
      if (extra == null)
        throw new StarException(
            "in call to extend(), parameter 'items' got value of type '"
                + type(arg)
                + "', want 'iterable'",
            at);
    }
    if (!kwargs.isEmpty()) {
      String key = kwargs.keySet().iterator().next();
      if (key.equals(param))
        throw new StarException(
            name + "() got named argument for positional-only parameter '" + key + "'", at);
      throw new StarException(
          name
              + "() got unexpected keyword argument '"
              + key
              + "'"
              + StringMethods.keywordHint(key, List.of(param)),
          at);
    }
    if (args.isEmpty())
      throw new StarException(name + "() missing 1 required positional argument: " + param, at);
    atMostOne(name, args, at);
    var state = StarLanguage.MODULES.get(at);
    state.checkMutable(list, at);
    checkSize((long) list.size() + extra.size(), at);
    // Build the replacement before committing so xs.extend(xs) reads the original once.
    var items = new ArrayList<Object>(list.size() + extra.size());
    items.addAll(list);
    items.addAll(extra);
    state.replaceList(list, items, at);
    return NONE;
  }

  private static Object update(
      Map<?, ?> dict, List<Object> args, Map<String, Object> kwargs, Node at) {
    atMostOne("update", args, at);
    var state = StarLanguage.MODULES.get(at);
    state.checkMutable(dict, at);
    var items = Numbers.newDict(dict);
    if (!args.isEmpty()) {
      Object arg = args.getFirst();
      if (arg instanceof Map<?, ?> entries) {
        putEntries(items, entries, at);
      } else {
        var pairs = iterableOrNull(arg);
        if (pairs == null)
          throw new StarException("in update, got " + type(arg) + ", want iterable", at);
        for (int i = 0; i < pairs.size(); i++) {
          Object entry = pairs.get(i);
          var pair = iterableOrNull(entry);
          if (pair == null)
            throw new StarException(
                "in update, dictionary update sequence element #"
                    + i
                    + " is not iterable ("
                    + type(entry)
                    + ")",
                at);
          if (pair.size() != 2)
            throw new StarException(
                "in update, item #"
                    + i
                    + " has length "
                    + pair.size()
                    + ", but exactly two elements are required",
                at);
          items.put(key(pair.get(0), at, true), pair.get(1));
          checkSize(items.size(), at);
        }
      }
    }
    // Keyword entries take precedence without moving an existing key.
    putEntries(items, kwargs, at);
    state.replaceDict(dict, items, at);
    return NONE;
  }

  private static void putEntries(Map<Object, Object> items, Map<?, ?> entries, Node at) {
    for (var entry : entries.entrySet()) {
      items.put(entry.getKey(), entry.getValue());
      checkSize(items.size(), at);
    }
  }

  static Object method(
      Object receiver, String name, List<Object> args, Map<String, Object> kwargs, Node at) {
    if (receiver instanceof Tuple)
      throw new StarException("'tuple' value has no field or method '" + name + "'", at);
    if (receiver instanceof List<?> list && (name.equals("append") || name.equals("extend")))
      return addItems(list, name, args, kwargs, at);
    if (receiver instanceof Map<?, ?> dict && name.equals("update"))
      return update(dict, args, kwargs, at);
    Builtins.rejectKeywords(name, kwargs, at);
    if (receiver instanceof Map<?, ?> map) {
      if (name.equals("get")) {
        arity(name, args, 1, 2, at);
        Object value = map.get(key(args.get(0), at));
        if (value != null) return value;
        return args.size() == 2 ? args.get(1) : NONE;
      }
      arity(name, args, 0, 0, at);
      return switch (name) {
        case "keys" -> new GuestList(List.copyOf(map.keySet()));
        case "values" -> new GuestList(List.copyOf(map.values()));
        case "items" ->
            new GuestList(
                map.entrySet().stream()
                    .map(e -> new Tuple(List.of(e.getKey(), e.getValue())))
                    .toList());
        default -> throw new StarException("unsupported dict method " + name, at);
      };
    }
    throw new StarException("unsupported method " + type(receiver) + "." + name, at);
  }
}
