package dev.trufflestar;

import static dev.trufflestar.Numbers.integer;
import static dev.trufflestar.Values.NONE;
import static dev.trufflestar.Values.checkSize;
import static dev.trufflestar.Values.key;
import static dev.trufflestar.Values.type;

import com.oracle.graal.python.pegparser.sst.OperatorTy;
import com.oracle.truffle.api.CompilerDirectives.CompilationFinal;
import com.oracle.truffle.api.CompilerDirectives.TruffleBoundary;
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
    if (op == OperatorTy.Add || op == OperatorTy.Mult) {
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
    checkSize(items.size(), at);
    return items;
  }

  static List<?> iterableOrNull(Object value) {
    if (value instanceof SetValue set) return List.copyOf(set.items());
    if (value instanceof Tuple tuple) return tuple.items();
    if (value instanceof List<?> list) return list;
    if (value instanceof Map<?, ?> map) return List.copyOf(map.keySet());
    if (value instanceof Range range) return range.elements();
    return null;
  }

  static Object index(Object x, Object subscript, Node at) {
    if (x instanceof SetValue)
      throw new StarException("type 'set' has no operator [](" + type(subscript) + ")", at);
    if (x instanceof Map<?, ?> map) {
      Object result = map.get(key(subscript, at, true));
      if (result == null)
        throw new StarException(
            "key " + StringMethods.text(subscript, true, at) + " not found in dictionary", at);
      return result;
    }
    int n = length(x, at);
    if (x instanceof Tuple || x instanceof List<?> || subscript instanceof Double) {
      if (!(subscript instanceof BigInteger number))
        throw new StarException("got " + type(subscript) + " for sequence index, want int", at);
      if (number.bitLength() > 31)
        throw new StarException(
            "got " + number + " for sequence index, want value in signed 32-bit range", at);
    }
    int i = integer(subscript, at);
    if (i < 0) i += n;
    if ((i < 0 || i >= n) && (x instanceof Tuple || x instanceof List<?>))
      throw new StarException(
          "index out of range (index is " + subscript + ", but sequence has " + n + " elements)",
          at);
    if (i < 0 || i >= n) throw new StarException("index out of range", at);
    if (x instanceof String s) return s.substring(i, i + 1);
    if (x instanceof Range range) return range.elements().get(i);
    return iterable(x, at).get(i);
  }

  // Match Bazel's Java string indexing. The Go interpreter counts UTF-8 bytes instead.
  static int length(Object x, Node at) {
    if (x instanceof SetValue set) return set.items().size();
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
      return of(start, stop, step, at);
    }

    // A descriptor may be larger than the materialization budget. Only expanding it
    // into guest storage is subject to the per-allocation limit.
    static Range of(int start, int stop, int step, Node at) {
      long size = Math.max(0, Math.ceilDiv((long) stop - start, step));
      if (size > Integer.MAX_VALUE) {
        String descriptor = new Range(start, stop, step, 0).toString();
        throw new StarException("len(" + descriptor + ") exceeds signed 32-bit range", at);
      }
      return new Range(start, stop, step, (int) size);
    }

    // Nested loops often iterate the same small indices. Never retain guest inputs.
    @CompilationFinal(dimensions = 1)
    private static final BigInteger[] SMALL = new BigInteger[256];

    static {
      for (int i = 0; i < SMALL.length; i++) SMALL[i] = BigInteger.valueOf(i);
    }

    BigInteger element(int i) {
      long value = start + (long) i * step;
      return value >= 0 && value < SMALL.length ? SMALL[(int) value] : box(value);
    }

    @TruffleBoundary
    private static BigInteger box(long value) {
      return BigInteger.valueOf(value);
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
          return element(i);
        }
      };
    }

    boolean contains(Object x, Node at) {
      if (!(x instanceof BigInteger n)) return false;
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
      return "range(" + start + ", " + stop + ")";
    }
  }

  private static void atMostOne(String name, List<Object> args, Node at) {
    if (args.size() > 1)
      throw new StarException(
          name + "() accepts no more than 1 positional argument but got " + args.size(), at);
  }

  // Collection arguments are positional except for the optional dictionary default.
  static Object[] bind(
      String name,
      List<Object> args,
      Map<String, Object> kwargs,
      Node at,
      int required,
      String... params) {
    var values = new Object[params.length];
    for (int i = 0; i < Math.min(args.size(), params.length); i++) {
      String param = params[i];
      Object arg = args.get(i);
      boolean needsInt =
          switch (param) {
            case "index", "start", "end", "i" -> true;
            default -> false;
          };
      if ((needsInt && !(arg instanceof BigInteger))
          || ((param.equals("items") || param.equals("elements")) && iterableOrNull(arg) == null))
        throw new StarException(
            "in call to "
                + name
                + "(), parameter '"
                + param
                + "' got value of type '"
                + type(arg)
                + "', want '"
                + (needsInt ? "int" : "iterable")
                + "'",
            at);
      values[i] = arg;
    }
    if (args.size() > params.length) {
      if (params.length == 0)
        throw new StarException(name + "() got unexpected positional argument", at);
      throw new StarException(
          name
              + "() accepts no more than "
              + params.length
              + " positional argument"
              + (params.length == 1 ? "" : "s")
              + " but got "
              + args.size(),
          at);
    }
    for (var entry : kwargs.entrySet()) {
      String key = entry.getKey();
      int i = List.of(params).indexOf(key);
      if (i < 0)
        throw new StarException(
            name
                + "() got unexpected keyword argument '"
                + key
                + "'"
                + StringMethods.keywordHint(key, List.of(params)),
            at);
      if (!key.equals("default"))
        throw new StarException(
            name + "() got named argument for positional-only parameter '" + key + "'", at);
      if (values[i] != null)
        throw new StarException(name + "() got multiple values for argument '" + key + "'", at);
      values[i] = entry.getValue();
    }
    if (args.size() < required) {
      int n = required - args.size();
      throw new StarException(
          name
              + "() missing "
              + n
              + " required positional argument"
              + (n == 1 ? "" : "s")
              + ": "
              + String.join(", ", List.of(params).subList(args.size(), required)),
          at);
    }
    return values;
  }

  private static Object extend(List<?> list, List<?> extra, Node at) {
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
    addPairs("update", items, args, kwargs, at);
    state.replaceDict(dict, items, at);
    return NONE;
  }

  static GuestDict constructDict(List<Object> args, Map<String, Object> kwargs, Node at) {
    atMostOne("dict", args, at);
    var items = Numbers.newDict();
    addPairs("dict", items, args, kwargs, at);
    return new GuestDict(items);
  }

  private static void addPairs(
      String operation,
      Map<Object, Object> items,
      List<Object> args,
      Map<String, Object> kwargs,
      Node at) {
    if (!args.isEmpty()) {
      Object arg = args.getFirst();
      if (arg instanceof Map<?, ?> entries) {
        putEntries(items, entries, at);
      } else {
        var pairs = iterableOrNull(arg);
        if (pairs == null)
          throw new StarException("in " + operation + ", got " + type(arg) + ", want iterable", at);
        for (int i = 0; i < pairs.size(); i++) {
          Builtins.poll(i, at);
          Object entry = pairs.get(i);
          var pair = iterableOrNull(entry);
          if (pair == null)
            throw new StarException(
                "in "
                    + operation
                    + ", dictionary update sequence element #"
                    + i
                    + " is not iterable ("
                    + type(entry)
                    + ")",
                at);
          if (pair.size() != 2)
            throw new StarException(
                "in "
                    + operation
                    + ", item #"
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
  }

  private static void putEntries(Map<Object, Object> items, Map<?, ?> entries, Node at) {
    int index = 0;
    for (var entry : entries.entrySet()) {
      Builtins.poll(index++, at);
      items.put(entry.getKey(), entry.getValue());
      checkSize(items.size(), at);
    }
  }

  private static int bound(Object value, String param, int size, int fallback, Node at) {
    if (value == null) return fallback;
    int i = StringMethods.intArg(value, param, at);
    return i < 0 ? Math.max(0, size + i) : Math.min(size, i);
  }

  private static int find(List<?> list, Object item, int start, int end, Node at) {
    for (int i = start; i < end; i++) if (Values.equal(list.get(i), item, at)) return i;
    throw new StarException(
        "item " + StringMethods.text(item, true, at) + " not found in list", at);
  }

  private static Object listMethod(
      List<?> list, String name, List<Object> args, Map<String, Object> kwargs, Node at) {
    int index;
    switch (name) {
      case "append" -> {
        bind(name, args, kwargs, at, 1, "item");
        return extend(list, args, at);
      }
      case "extend" -> {
        var values = bind(name, args, kwargs, at, 1, "items");
        return extend(list, iterable(values[0], at), at);
      }
      case "index" -> {
        var values = bind(name, args, kwargs, at, 1, "x", "start", "end");
        int start = bound(values[1], "start", list.size(), 0, at);
        int end = bound(values[2], "end", list.size(), list.size(), at);
        return BigInteger.valueOf(find(list, values[0], start, end, at));
      }
      case "insert" -> {
        var values = bind(name, args, kwargs, at, 2, "index", "item");
        index = bound(values[0], "index", list.size(), 0, at);
        checkSize((long) list.size() + 1, at);
      }
      case "remove" -> {
        var values = bind(name, args, kwargs, at, 1, "x");
        index = find(list, values[0], 0, list.size(), at);
      }
      case "pop" -> {
        var values = bind(name, args, kwargs, at, 0, "i");
        int i = values[0] == null ? -1 : StringMethods.intArg(values[0], "i", at);
        index = i < 0 ? list.size() + i : i;
        if (index < 0 || index >= list.size())
          throw new StarException(
              "index out of range (index is "
                  + i
                  + ", but sequence has "
                  + list.size()
                  + " elements)",
              at);
      }
      case "clear" -> {
        bind(name, args, kwargs, at, 0);
        StarLanguage.MODULES.get(at).replaceList(list, List.of(), at);
        return NONE;
      }
      default -> throw new StarException("unsupported method list." + name, at);
    }
    var state = StarLanguage.MODULES.get(at);
    state.checkMutable(list, at);
    var items = new ArrayList<Object>(list);
    Object result = NONE;
    if (name.equals("insert")) items.add(index, args.get(1));
    else {
      Object removed = items.remove(index);
      if (name.equals("pop")) result = removed;
    }
    state.replaceList(list, items, at);
    return result;
  }

  private static Object dictMethod(
      Map<?, ?> map, String name, List<Object> args, Map<String, Object> kwargs, Node at) {
    if (name.equals("update")) return update(map, args, kwargs, at);
    if (name.equals("get") || name.equals("pop") || name.equals("setdefault")) {
      var values = bind(name, args, kwargs, at, 1, "key", "default");
      boolean read = name.equals("get");
      if (!read) StarLanguage.MODULES.get(at).checkMutable(map, at);
      var k = key(values[0], at, true);
      var existing = map.get(k);
      Object fallback = values[1] == null ? NONE : values[1];
      if (read) return existing == null ? fallback : existing;
      boolean pop = name.equals("pop");
      if (!pop && existing != null) return existing;
      if (pop && existing == null) {
        if (values[1] != null) return fallback;
        throw new StarException("KeyError: " + StringMethods.text(k, true, at), at);
      }
      var items = Numbers.newDict(map);
      if (pop) items.remove(k);
      else items.put(k, fallback);
      StarLanguage.MODULES.get(at).replaceDict(map, items, at);
      return pop ? existing : fallback;
    }
    bind(name, args, kwargs, at, 0);
    return switch (name) {
      case "clear" -> {
        StarLanguage.MODULES.get(at).replaceDict(map, Map.of(), at);
        yield NONE;
      }
      case "popitem" -> {
        if (map.isEmpty()) throw new StarException("popitem: empty dictionary", at);
        var state = StarLanguage.MODULES.get(at);
        state.checkMutable(map, at);
        var first = map.entrySet().iterator().next();
        var items = Numbers.newDict(map);
        items.remove(first.getKey());
        state.replaceDict(map, items, at);
        yield new Tuple(List.of(first.getKey(), first.getValue()));
      }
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

  static Object method(
      Object receiver, String name, List<Object> args, Map<String, Object> kwargs, Node at) {
    if (receiver instanceof SetValue set) return set.method(name, args, kwargs, at);
    if (receiver instanceof Tuple)
      throw new StarException("'tuple' value has no field or method '" + name + "'", at);
    if (receiver instanceof List<?> list) return listMethod(list, name, args, kwargs, at);
    if (receiver instanceof Map<?, ?> dict) return dictMethod(dict, name, args, kwargs, at);
    throw new StarException("unsupported method " + type(receiver) + "." + name, at);
  }
}
