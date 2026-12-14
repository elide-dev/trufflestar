package dev.trufflestar;

import com.oracle.graal.python.pegparser.sst.CmpOpTy;
import com.oracle.graal.python.pegparser.sst.OperatorTy;
import com.oracle.graal.python.pegparser.sst.UnaryOpTy;
import com.oracle.truffle.api.CompilerDirectives.TruffleBoundary;
import com.oracle.truffle.api.nodes.Node;
import java.math.BigInteger;
import java.util.AbstractList;
import java.util.AbstractMap;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.StringJoiner;
import java.util.regex.Pattern;

/** Starlark scalar and collection operations shared by the AST nodes. */
final class Values {
  private Values() {}

  static final Object NONE = new Object();

  // Guest operations keep a read-only view. A successful host call can replace the contents
  // without invalidating aliases in frames, defaults, or other containers.
  static final class GuestList extends AbstractList<Object> {
    private List<?> items;

    GuestList(List<?> items) {
      this.items = items;
    }

    void replace(List<?> items) {
      this.items = items;
    }

    @Override
    public Object get(int index) {
      return items.get(index);
    }

    @Override
    public int size() {
      return items.size();
    }
  }

  static final class GuestDict extends AbstractMap<Object, Object> {
    private Map<Object, Object> items;

    GuestDict(Map<Object, Object> items) {
      replace(items);
    }

    void replace(Map<Object, Object> items) {
      this.items = Collections.unmodifiableMap(items);
    }

    @Override
    public Set<Entry<Object, Object>> entrySet() {
      return items.entrySet();
    }

    @Override
    public Object get(Object key) {
      return items.get(key);
    }

    @Override
    public boolean containsKey(Object key) {
      return items.containsKey(key);
    }
  }

  // Bound single large allocations, particularly nested repetition and range materialization.
  private static final int LIMIT = 1 << 20;

  static void checkSize(long size, Node at) {
    if (size > LIMIT) throw new StarException("result exceeds size limit of " + LIMIT, at);
  }

  static String type(Object x) {
    if (x instanceof StarlarkEngine.HostValue value) return value.typeName();
    if (x == NONE) return "NoneType";
    if (x instanceof Boolean) return "bool";
    if (x instanceof BigInteger) return "int";
    if (x instanceof String) return "string";
    if (x instanceof List<?>) return "list";
    if (x instanceof Map<?, ?>) return "dict";
    if (x instanceof Range) return "range";
    return "function";
  }

  @TruffleBoundary
  static boolean truth(Object x) {
    if (x instanceof StarlarkEngine.HostValue value) return value.truth();
    if (x == NONE) return false;
    if (x instanceof Boolean b) return b;
    if (x instanceof BigInteger i) return i.signum() != 0;
    if (x instanceof String s) return !s.isEmpty();
    if (x instanceof List<?> list) return !list.isEmpty();
    if (x instanceof Map<?, ?> map) return !map.isEmpty();
    if (x instanceof Range range) return range.size > 0;
    return true;
  }

  private static int integer(Object value, Node at) {
    if (value instanceof BigInteger i && i.bitLength() <= 31) return i.intValue();
    throw new StarException("expected a 32-bit integer", at);
  }

  private static String string(Object value, Node at) {
    if (value instanceof String s) return s;
    throw new StarException("expected string, got " + type(value), at);
  }

  @TruffleBoundary(transferToInterpreterOnException = false)
  static Object unary(UnaryOpTy op, Object x, Node at) {
    if (op == UnaryOpTy.Not) return !truth(x);
    if (!(x instanceof BigInteger i)) throw new StarException("expected int, got " + type(x), at);
    return switch (op) {
      case USub -> i.negate();
      case UAdd -> i;
      case Invert -> i.not();
      default -> throw new StarException("unsupported unary operation " + op, at);
    };
  }

  @TruffleBoundary(transferToInterpreterOnException = false)
  static Object binary(OperatorTy op, Object x, Object y, Node at) {
    if (x instanceof BigInteger a && y instanceof BigInteger b) {
      return switch (op) {
        case Add -> a.add(b);
        case Sub -> a.subtract(b);
        case Mult -> {
          checkSize((long) a.bitLength() + b.bitLength(), at);
          yield a.multiply(b);
        }
        case Mod, FloorDiv -> {
          if (b.signum() == 0) throw new StarException("division by zero", at);
          // BigInteger truncates toward zero. Starlark rounds the quotient down.
          var qr = a.divideAndRemainder(b);
          boolean adjust = qr[1].signum() != 0 && a.signum() != b.signum();
          if (op == OperatorTy.Mod) yield adjust ? qr[1].add(b) : qr[1];
          yield adjust ? qr[0].subtract(BigInteger.ONE) : qr[0];
        }
        case BitOr -> a.or(b);
        case BitAnd -> a.and(b);
        case BitXor -> a.xor(b);
        case LShift, RShift -> {
          int n = integer(b, at);
          if (n < 0 || (op == OperatorTy.LShift && n >= 512))
            throw new StarException("invalid shift count", at);
          yield op == OperatorTy.LShift ? a.shiftLeft(n) : a.shiftRight(n);
        }
        default -> throw new StarException("unsupported integer operation " + op, at);
      };
    }
    if (op == OperatorTy.Mod && x instanceof String pattern) return format(pattern, y, at);
    if (op == OperatorTy.Add) {
      if (x instanceof String a && y instanceof String b) {
        checkSize((long) a.length() + b.length(), at);
        return a + b;
      }
      if (x instanceof List<?> a && y instanceof List<?> b) {
        checkSize((long) a.size() + b.size(), at);
        var result = new ArrayList<Object>(a);
        result.addAll(b);
        return new GuestList(result);
      }
    }
    if (op == OperatorTy.Mult) {
      if (x instanceof BigInteger i) return repeat(y, i, at);
      if (y instanceof BigInteger i) return repeat(x, i, at);
    }
    if (op == OperatorTy.BitOr && x instanceof Map<?, ?> a && y instanceof Map<?, ?> b) {
      var result = new LinkedHashMap<Object, Object>(a);
      result.putAll(b);
      return new GuestDict(result);
    }
    throw new StarException("unsupported operation: " + type(x) + " " + op + " " + type(y), at);
  }

  // Tuples are outside the supported data model, so only one conversion consumes a value.
  private static String format(String pattern, Object value, Node at) {
    var result = new StringBuilder();
    boolean consumed = false;
    for (int i = 0; i < pattern.length(); i++) {
      char c = pattern.charAt(i);
      if (c != '%') {
        result.append(c);
        continue;
      }
      if (++i == pattern.length()) throw new StarException("incomplete format specifier", at);
      char spec = pattern.charAt(i);
      if (spec == '%') {
        result.append('%');
        continue;
      }
      if (consumed) throw new StarException("not enough arguments for format string", at);
      if (spec != 's' && spec != 'r' && !(spec == 'd' && value instanceof BigInteger)) {
        throw new StarException("unsupported format %" + spec + " for " + type(value), at);
      }
      result.append(text(value, spec == 'r', at));
      consumed = true;
    }
    if (!consumed) throw new StarException("too many arguments for format string", at);
    checkSize(result.length(), at);
    return result.toString();
  }

  private static Object repeat(Object x, BigInteger count, Node at) {
    int n = Math.max(0, integer(count, at));
    if (x instanceof String s) {
      checkSize((long) n * s.length(), at);
      return s.repeat(n);
    }
    if (x instanceof List<?> list) {
      if (list.isEmpty()) return new GuestList(List.of());
      checkSize((long) n * list.size(), at);
      var result = new ArrayList<>(n * list.size());
      for (int i = 0; i < n; i++) result.addAll(list);
      return new GuestList(result);
    }
    throw new StarException("cannot repeat " + type(x), at);
  }

  @TruffleBoundary(transferToInterpreterOnException = false)
  static boolean compare(CmpOpTy op, Object x, Object y, Node at) {
    return switch (op) {
      case Eq -> x.equals(y);
      case NotEq -> !x.equals(y);
      case Lt -> order(x, y, at) < 0;
      case Gt -> order(x, y, at) > 0;
      case LtE -> order(x, y, at) <= 0;
      case GtE -> order(x, y, at) >= 0;
      case In, NotIn -> {
        boolean found;
        if (y instanceof String s) found = s.contains(string(x, at));
        else if (y instanceof Map<?, ?> map) found = map.containsKey(key(x, at));
        else if (y instanceof Range range) found = range.contains(x, at);
        else found = iterable(y, at).contains(x);
        yield op == CmpOpTy.In ? found : !found;
      }
      default -> throw new StarException("unsupported comparison " + op, at);
    };
  }

  private static int order(Object x, Object y, Node at) {
    if (x instanceof String a && y instanceof String b) return a.compareTo(b);
    if (x instanceof BigInteger a && y instanceof BigInteger b) return a.compareTo(b);
    if (x instanceof Boolean a && y instanceof Boolean b) return a.compareTo(b);
    if (x instanceof List<?> a && y instanceof List<?> b) {
      for (int i = 0; i < Math.min(a.size(), b.size()); i++) {
        if (!a.get(i).equals(b.get(i))) return order(a.get(i), b.get(i), at);
      }
      return Integer.compare(a.size(), b.size());
    }
    throw new StarException("cannot order " + type(x) + " and " + type(y), at);
  }

  private static Object key(Object x, Node at) {
    return key(x, at, false);
  }

  static Object key(Object x, Node at, boolean quoteType) {
    if (x instanceof List<?>
        || x instanceof Map<?, ?>
        || x instanceof Range
        || (x instanceof StarlarkEngine.HostValue value && !value.isHashable())) {
      String name = type(x);
      throw new StarException("unhashable type: " + (quoteType ? "'" + name + "'" : name), at);
    }
    return x;
  }

  @TruffleBoundary
  static List<Object> list(List<Object> items) {
    return new GuestList(items);
  }

  @TruffleBoundary(transferToInterpreterOnException = false)
  static Map<Object, Object> dict(List<Object> keys, List<Object> values, Node at) {
    var result = new LinkedHashMap<Object, Object>();
    for (int i = 0; i < keys.size(); i++) {
      if (result.put(key(keys.get(i), at), values.get(i)) != null) {
        throw new StarException("duplicate dictionary key", at);
      }
    }
    return new GuestDict(result);
  }

  // Avoid compiling arbitrary Java collection iterators into the guest loop.
  @TruffleBoundary
  static Object[] iterationItems(Object value, Node at) {
    return iterable(value, at).toArray();
  }

  static List<?> iterable(Object value, Node at) {
    var items = iterableOrNull(value);
    if (items == null) throw new StarException(type(value) + " is not iterable", at);
    return items;
  }

  static List<?> iterableOrNull(Object value) {
    if (value instanceof List<?> list) return list;
    if (value instanceof Map<?, ?> map) return List.copyOf(map.keySet());
    if (value instanceof Range range) return range.elements();
    return null;
  }

  @TruffleBoundary(transferToInterpreterOnException = false)
  static Object index(Object x, Object subscript, Node at) {
    if (x instanceof Map<?, ?> map) {
      Object result = map.get(key(subscript, at));
      if (result == null) throw new StarException("key not found in dictionary", at);
      return result;
    }
    int n = length(x, at);
    int i = integer(subscript, at);
    if (i < 0) i += n;
    if (i < 0 || i >= n) throw new StarException("index out of range", at);
    if (x instanceof String s) return s.substring(i, i + 1);
    return iterable(x, at).get(i);
  }

  // Match Bazel's Java string indexing. The Go interpreter counts UTF-8 bytes instead.
  private static int length(Object x, Node at) {
    if (x instanceof String s) return s.length();
    if (x instanceof Map<?, ?> m) return m.size();
    if (x instanceof Range r) return r.size;
    return iterable(x, at).size();
  }

  private record Range(int start, int stop, int step, int size) {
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

  static boolean isBuiltin(String name) {
    return switch (name) {
      case "bool",
          "len",
          "range",
          "str",
          "type",
          "repr",
          "list",
          "sorted",
          "fail",
          "dict",
          "all",
          "any" ->
          true;
      default -> false;
    };
  }

  @TruffleBoundary(transferToInterpreterOnException = false)
  static Object builtin(String name, List<Object> args, Map<String, Object> kwargs, Node at) {
    if (name.equals("dict")) {
      arity(name, args, 0, 1, at);
      var result = new LinkedHashMap<Object, Object>();
      if (!args.isEmpty()) {
        if (!(args.get(0) instanceof Map<?, ?> map))
          throw new StarException("dict expects a mapping", at);
        result.putAll(map);
      }
      result.putAll(kwargs);
      return new GuestDict(result);
    }
    if (name.equals("fail")) {
      if (!Set.of("sep").containsAll(kwargs.keySet()))
        throw new StarException("fail accepts only sep", at);
      var message = new StringJoiner(string(kwargs.getOrDefault("sep", " "), at));
      for (Object arg : args) {
        message.add(text(arg, false, at));
        checkSize(message.length(), at);
      }
      throw new StarException("fail: " + message, at);
    }
    if (name.equals("sorted")) {
      arity(name, args, 1, 1, at);
      if (!Set.of("reverse").containsAll(kwargs.keySet())
          || !(kwargs.getOrDefault("reverse", false) instanceof Boolean reverse)) {
        throw new StarException("sorted accepts only a boolean reverse keyword", at);
      }
      var sorted = new ArrayList<>(iterable(args.get(0), at));
      sorted.sort((a, b) -> reverse ? order(b, a, at) : order(a, b, at));
      return new GuestList(sorted);
    }
    if (!kwargs.isEmpty()) throw new StarException(name + " does not accept named arguments", at);
    if (name.equals("range")) {
      arity(name, args, 1, 3, at);
      return Range.create(args, at);
    }
    if (name.equals("list") && args.isEmpty()) return new GuestList(List.of());
    if (name.equals("bool") && args.isEmpty()) return false;
    arity(name, args, 1, 1, at);
    Object x = args.get(0);
    return switch (name) {
      case "len" -> BigInteger.valueOf(length(x, at));
      case "bool" -> truth(x);
      case "type" -> type(x);
      case "str", "repr" -> text(x, name.equals("repr"), at);
      case "list" -> new GuestList(List.copyOf(iterable(x, at)));
      case "all" -> iterable(x, at).stream().allMatch(Values::truth);
      case "any" -> iterable(x, at).stream().anyMatch(Values::truth);
      default -> throw new StarException("unknown builtin " + name, at);
    };
  }

  private static void arity(String name, List<Object> args, int min, int max, Node at) {
    if (args.size() < min || args.size() > max) {
      String count = min == max ? Integer.toString(min) : min + " to " + max;
      throw new StarException(name + " expects " + count + " arguments, got " + args.size(), at);
    }
  }

  @TruffleBoundary(transferToInterpreterOnException = false)
  static Object method(
      Object receiver, String name, List<Object> args, Map<String, Object> kwargs, Node at) {
    if (!kwargs.isEmpty()) throw new StarException(name + " does not accept named arguments", at);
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
                map.entrySet().stream().map(e -> List.of(e.getKey(), e.getValue())).toList());
        default -> throw new StarException("unsupported dict method " + name, at);
      };
    }
    if (receiver instanceof String s) return stringMethod(s, name, args, at);
    throw new StarException("unsupported method " + type(receiver) + "." + name, at);
  }

  private static Object stringMethod(String s, String name, List<Object> args, Node at) {
    switch (name) {
      case "strip", "lower", "upper" -> {
        arity(name, args, 0, 0, at);
        if (name.equals("strip")) return s.strip();
        return name.equals("lower") ? s.toLowerCase(Locale.ROOT) : s.toUpperCase(Locale.ROOT);
      }
      case "split" -> {
        arity(name, args, 0, 1, at);
        if (args.isEmpty() || args.get(0) == NONE) {
          return new GuestList(
              s.isBlank() ? List.of() : List.of(s.strip().split("\\p{javaWhitespace}+")));
        }
        String sep = string(args.get(0), at);
        if (sep.isEmpty()) throw new StarException("split requires nonempty separator", at);
        return new GuestList(List.of(s.split(Pattern.quote(sep), -1)));
      }
      case "join" -> {
        arity(name, args, 1, 1, at);
        var result = new StringJoiner(s);
        for (Object item : iterable(args.get(0), at)) {
          result.add(string(item, at));
          checkSize(result.length(), at);
        }
        return result.toString();
      }
      case "replace" -> {
        arity(name, args, 2, 2, at);
        String old = string(args.get(0), at);
        String replacement = string(args.get(1), at);
        if (replacement.length() > old.length()) {
          long size = s.length();
          for (int i = s.indexOf(old); i >= 0; i = s.indexOf(old, i + Math.max(1, old.length()))) {
            size += replacement.length() - old.length();
            checkSize(size, at);
            if (i == s.length()) break;
          }
        }
        return s.replace(old, replacement);
      }
      case "startswith", "endswith", "removeprefix", "removesuffix" -> {
        arity(name, args, 1, 1, at);
        String part = string(args.get(0), at);
        if (name.equals("startswith")) return s.startsWith(part);
        if (name.equals("endswith")) return s.endsWith(part);
        if (name.equals("removeprefix")) return s.startsWith(part) ? s.substring(part.length()) : s;
        return s.endsWith(part) ? s.substring(0, s.length() - part.length()) : s;
      }
      default -> throw new StarException("unsupported string method " + name, at);
    }
  }

  private static String text(Object x, boolean repr, Node at) {
    if (x == NONE) return "None";
    if (x instanceof Boolean b) return b ? "True" : "False";
    if (x instanceof String s) {
      if (!repr) return s;
      return "\""
          + s.replace("\\", "\\\\")
              .replace("\"", "\\\"")
              .replace("\n", "\\n")
              .replace("\r", "\\r")
              .replace("\t", "\\t")
          + "\"";
    }
    if (x instanceof List<?> list) {
      var out = new StringJoiner(", ", "[", "]");
      for (Object item : list) {
        out.add(text(item, true, at));
        checkSize(out.length(), at);
      }
      return out.toString();
    }
    if (x instanceof Map<?, ?> dict) {
      var out = new StringJoiner(", ", "{", "}");
      for (var entry : dict.entrySet()) {
        out.add(text(entry.getKey(), true, at) + ": " + text(entry.getValue(), true, at));
        checkSize(out.length(), at);
      }
      return out.toString();
    }
    if (x instanceof Range || x instanceof BigInteger) return x.toString();
    if (x instanceof StarlarkEngine.HostValue value) {
      String rendered = value.render(repr);
      if (rendered != null) return rendered;
    }
    throw new StarException("cannot convert " + type(x) + " to string", at);
  }
}
