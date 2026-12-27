package dev.trufflestar;

import static dev.trufflestar.Sequences.iterable;
import static dev.trufflestar.Sequences.length;
import static dev.trufflestar.StringMethods.string;
import static dev.trufflestar.StringMethods.text;
import static dev.trufflestar.Values.checkSize;
import static dev.trufflestar.Values.order;
import static dev.trufflestar.Values.truth;
import static dev.trufflestar.Values.type;

import com.oracle.truffle.api.nodes.Node;
import dev.trufflestar.Sequences.Range;
import dev.trufflestar.StarlarkEngine.HostValue;
import dev.trufflestar.StarlarkEngine.Tuple;
import dev.trufflestar.Values.GuestList;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.StringJoiner;
import java.util.TreeSet;

/** Builtin name resolution and calls, with arity checks shared by methods. */
final class Builtins {
  private Builtins() {}

  static boolean isBuiltin(String name) {
    return switch (name) {
      case "abs",
          "hash",
          "dir",
          "getattr",
          "hasattr",
          "bool",
          "len",
          "range",
          "str",
          "type",
          "repr",
          "list",
          "set",
          "tuple",
          "min",
          "max",
          "int",
          "float",
          "zip",
          "enumerate",
          "reversed",
          "sorted",
          "fail",
          "dict",
          "all",
          "any" ->
          true;
      default -> false;
    };
  }

  static Object call(String name, List<Object> args, Map<String, Object> kwargs, Node at) {
    if (name.equals("set")) return SetValue.construct(args, kwargs, at);
    if (name.equals("tuple")) return tuple(args, kwargs, at);
    if (name.equals("dict")) return Sequences.constructDict(args, kwargs, at);
    if (name.equals("struct")) {
      arity(name, args, 0, 0, at);
      checkSize(kwargs.size(), at);
      return new Standalone.Struct(kwargs);
    }
    if (name.equals("depset")) {
      var a = bind(name, args, kwargs, at, 0, 2, "direct", "order", "transitive");
      return Standalone.Depset.create(a[0], a[1], a[2], at);
    }
    if (name.equals("fail") || name.equals("print")) {
      if (!Set.of("sep").containsAll(kwargs.keySet()))
        throw new StarException(name + " accepts only sep", at);
      var message = new StringJoiner(string(kwargs.getOrDefault("sep", " "), at));
      for (Object arg : args) {
        message.add(text(arg, false, at));
        checkSize(message.length(), at);
      }
      if (name.equals("fail")) throw new StarException("fail: " + message, at);
      StarLanguage.MODULES.get(at).print(message.toString(), at);
      return Values.NONE;
    }
    switch (name) {
      case "abs" -> {
        var x = bind(name, args, kwargs, at, 1, 1, "x")[0];
        if (x instanceof BigInteger integer) return integer.abs();
        return Math.abs((Double) x);
      }
      case "hash" -> {
        String value = (String) bind(name, args, kwargs, at, 1, 1, "value")[0];
        return BigInteger.valueOf(value.hashCode());
      }
      case "dir" -> {
        Object x = bind(name, args, kwargs, at, 1, 1, "x")[0];
        var names =
            x instanceof HostValue host ? host.attributeNames() : Expression.BoundMethod.names(x);
        checkSize(names.size(), at);
        return new GuestList(List.copyOf(new TreeSet<>(names)));
      }
      case "getattr", "hasattr" -> {
        boolean has = name.equals("hasattr");
        Object[] a =
            has
                ? bind(name, args, kwargs, at, 2, 2, "x", "name")
                : bind(name, args, kwargs, at, 3, 3, "x", "name", "default");
        Object receiver = a[0];
        String field = (String) a[1];
        if (receiver instanceof HostValue host) {
          var state = StarLanguage.MODULES.get(at);
          if (has) return state.invoke(at, () -> host.hasAttribute(field));
          return state.attribute(at, host, field, a[2]);
        }
        boolean exists = Expression.BoundMethod.names(receiver).contains(field);
        if (has) return exists;
        if (!exists && a[2] != null) return a[2];
        return Expression.BoundMethod.bind(receiver, field, at);
      }
      case "min", "max" -> {
        Object key = bind(name, List.of(), kwargs, at, 0, 0, "key")[0];
        List<?> items = args.size() == 1 ? elements(args.getFirst(), at) : args;
        return extreme(items, name.equals("max"), key, at);
      }
      case "sorted" -> {
        var a = bind(name, args, kwargs, at, 1, 2, "iterable", "key", "reverse");
        return sorted((List<?>) a[0], a[1], Boolean.TRUE.equals(a[2]), at);
      }
      case "reversed" -> {
        var a = bind(name, args, kwargs, at, 1, 1, "sequence");
        var items = (List<?>) a[0];
        checkSize(items.size(), at);
        var reversed = new ArrayList<Object>(items.size());
        for (Object item : items.reversed()) {
          poll(reversed.size(), at);
          reversed.add(item);
        }
        return new GuestList(reversed);
      }
      case "float" -> {
        if (args.isEmpty() && kwargs.isEmpty()) return 0.0;
        var a = bind(name, args, kwargs, at, 1, 1, "x");
        return Numbers.parseFloat(a[0], at);
      }
      case "int" -> {
        var a = bind(name, args, kwargs, at, 1, 2, "x", "base");
        return parseInt(a[0], a[1], at);
      }
      case "enumerate" -> {
        var a = bind(name, args, kwargs, at, 0, 2, "list", "start");
        int start = a[1] == null ? 0 : StringMethods.intArg(a[1], "start", at);
        var items = elements(a[0], at);
        checkSize(2L * items.size(), at);
        var pairs = new ArrayList<Tuple>(items.size());
        for (Object item : items) {
          poll(pairs.size(), at);
          // Bazel increments a signed 32-bit index, including wraparound.
          pairs.add(new Tuple(List.of(BigInteger.valueOf(start++), item)));
        }
        return new GuestList(pairs);
      }
      case "zip" -> {
        if (!kwargs.isEmpty())
          throw new StarException(
              "zip() got unexpected keyword argument '" + kwargs.keySet().iterator().next() + "'",
              at);
        return zip(args, at);
      }
    }
    rejectKeywords(name, kwargs, at);
    if (name.equals("range")) {
      arity(name, args, 1, 3, at);
      return Range.create(args, at);
    }
    if (name.equals("list") && args.isEmpty()) return new GuestList(List.of());
    if (name.equals("bool") && args.isEmpty()) return false;
    arity(name, args, 1, 1, at);
    Object x = args.get(0);
    return switch (name) {
      case "len" -> {
        if (!(x instanceof String
            || x instanceof SetValue
            || x instanceof List<?>
            || x instanceof Tuple
            || x instanceof Range
            || x instanceof Map<?, ?>)) throw wrongType("len", "x", x, "iterable or string", at);
        yield BigInteger.valueOf(length(x, at));
      }
      case "bool" -> truth(x);
      case "type" -> type(x);
      case "str", "repr" -> text(x, name.equals("repr"), at);
      case "list" -> new GuestList(List.copyOf(iterable(x, at)));
      case "all" -> iterable(x, at).stream().allMatch(Values::truth);
      case "any" -> iterable(x, at).stream().anyMatch(Values::truth);
      default -> throw new StarException("unknown builtin " + name, at);
    };
  }

  // Variadic max/min bind only the optional key here.
  private static Object[] bind(
      String name,
      List<Object> args,
      Map<String, Object> kwargs,
      Node at,
      int positionalOnly,
      int positional,
      String... params) {
    Object[] values = new Object[params.length];
    for (int i = 0; i < Math.min(args.size(), positional); i++) {
      values[i] = checked(name, params[i], args.get(i), at);
    }
    if (args.size() > positional) {
      throw new StarException(
          name
              + "() accepts no more than "
              + positional
              + " positional argument"
              + (positional == 1 ? "" : "s")
              + " but got "
              + args.size(),
          at);
    }
    if (!kwargs.isEmpty()) {
      var names = List.of(params);
      for (var entry : kwargs.entrySet()) {
        String key = entry.getKey();
        int i = names.indexOf(key);
        if (i < 0)
          throw new StarException(
              name
                  + "() got unexpected keyword argument '"
                  + key
                  + "'"
                  + StringMethods.keywordHint(key, names),
              at);
        if (i < positionalOnly)
          throw new StarException(
              name + "() got named argument for positional-only parameter '" + key + "'", at);
        Object value = checked(name, key, entry.getValue(), at);
        if (values[i] != null)
          throw new StarException(name + "() got multiple values for argument '" + key + "'", at);
        values[i] = value;
      }
    }
    int required =
        switch (name) {
          case "depset" -> 0;
          case "getattr", "hasattr" -> 2;
          default -> Math.min(1, positional);
        };
    for (int i = 0; i < required; i++) {
      if (values[i] == null) {
        int missing = required - i;
        throw new StarException(
            name
                + "() missing "
                + missing
                + " required positional argument"
                + (missing == 1 ? "" : "s")
                + ": "
                + String.join(", ", List.of(params).subList(i, required)),
            at);
      }
    }
    return values;
  }

  private static boolean isCallable(Object value) {
    return value instanceof Expression.Builtin
        || value instanceof Expression.BoundMethod
        || value instanceof Statement.Function
        || value instanceof StarlarkEngine.Callable;
  }

  private static Object checked(String name, String param, Object value, Node at) {
    if (param.equals("iterable") || param.equals("sequence")) {
      var items = Sequences.iterableOrNull(value);
      if (items == null) throw wrongType(name, param, value, "iterable", at);
      checkSize(items.size(), at);
      return items;
    }
    String expected =
        switch (param) {
          case "key" -> Values.isNone(value) || isCallable(value) ? null : "callable or NoneType";
          case "reverse" -> value instanceof Boolean ? null : "bool";
          case "value", "name" -> value instanceof String ? null : "string";
          case "x" ->
              switch (name) {
                case "abs" ->
                    value instanceof BigInteger || value instanceof Double ? null : "int or float";
                case "int", "float" ->
                    value instanceof Number || value instanceof Boolean || value instanceof String
                        ? null
                        : "string, bool, int, or float";
                default -> null;
              };
          case "base", "start" -> value instanceof BigInteger ? null : "int";
          default -> null;
        };
    if (expected != null) throw wrongType(name, param, value, expected, at);
    return value;
  }

  private static StarException wrongType(
      String name, String param, Object value, String want, Node at) {
    return new StarException(
        "in call to "
            + name
            + "(), parameter '"
            + param
            + "' got value of type '"
            + type(value)
            + "', want '"
            + want
            + "'",
        at);
  }

  private static List<?> elements(Object value, Node at) {
    var items = Sequences.iterableOrNull(value);
    if (items == null) throw new StarException("type '" + type(value) + "' is not iterable", at);
    checkSize(items.size(), at);
    return items;
  }

  private static GuestList zip(List<Object> args, Node at) {
    if (args.isEmpty()) return new GuestList(List.of());
    checkSize(args.size(), at);
    var columns = new ArrayList<Iterator<?>>(args.size());
    int rows = Integer.MAX_VALUE;
    for (Object arg : args) {
      poll(columns.size(), at);
      // Keep map keys lazy: the shortest input can be empty even for many large maps.
      var column = arg instanceof Map<?, ?> map ? map.keySet() : elements(arg, at);
      columns.add(column.iterator());
      rows = Math.min(rows, column.size());
    }
    checkSize((long) rows * columns.size(), at);
    var result = new ArrayList<Tuple>(rows);
    for (int i = 0; i < rows; i++) {
      poll(i, at);
      var row = new ArrayList<Object>(columns.size());
      for (var column : columns) row.add(column.next());
      result.add(new Tuple(row));
    }
    return new GuestList(result);
  }

  private static Object extreme(List<?> items, boolean max, Object key, Node at) {
    if (items.isEmpty()) throw new StarException("expected at least one item", at);
    if (key != null && !Values.isNone(key) && items instanceof GuestList) {
      checkSize(items.size(), at);
      items = List.copyOf(items);
    }
    Object best = items.getFirst();
    Object bestKey = keyOf(key, best, at);
    for (int i = 1; i < items.size(); i++) {
      if (key == null || Values.isNone(key)) poll(i, at);
      Object item = items.get(i);
      Object candidate = keyOf(key, item, at);
      int cmp = order(bestKey, candidate, at);
      if (max ? cmp < 0 : cmp > 0) {
        best = item;
        bestKey = candidate;
      }
    }
    return best;
  }

  private record Keyed(Object value, Object key) {}

  private static GuestList sorted(List<?> items, Object key, boolean reverse, Node at) {
    checkSize(items.size(), at);
    // Snapshot first. Compute each key once in input order, before making any comparisons.
    var values = new ArrayList<Object>(items);
    var byValue =
        new Comparator<Object>() {
          int comparisons;

          @Override
          public int compare(Object a, Object b) {
            poll(++comparisons, at);
            return reverse ? order(b, a, at) : order(a, b, at);
          }
        };
    if (key == null || Values.isNone(key)) {
      values.sort(byValue);
    } else {
      values.replaceAll(item -> new Keyed(item, keyOf(key, item, at)));
      values.sort((a, b) -> byValue.compare(((Keyed) a).key(), ((Keyed) b).key()));
      values.replaceAll(pair -> ((Keyed) pair).value());
    }
    return new GuestList(values);
  }

  // Poll long builtin loops in blocks. Each user-supplied key call costs a full step.
  static void poll(int index, Node at) {
    if (index > 0 && (index & 1023) == 0 && at instanceof Expression.Call site) {
      StarLanguage.MODULES.get(site).step(site);
    }
  }

  private static Object keyOf(Object key, Object item, Node at) {
    if (key == null || Values.isNone(key)) return item;
    if (at instanceof Expression.Call site) {
      StarLanguage.MODULES.get(site).step(site);
      return site.dispatch(key, List.of(item), Map.of());
    }
    if (key instanceof Expression.Builtin builtin)
      return call(builtin.name(), List.of(item), Map.of(), at);
    throw new StarException("key requires a call site", at);
  }

  private static BigInteger parseInt(Object value, Object baseArg, Node at) {
    if (!(value instanceof String s)) {
      if (baseArg != null)
        throw new StarException("can't convert non-string with explicit base", at);
      if (value instanceof BigInteger n) return n;
      if (value instanceof Double d) {
        if (!Double.isFinite(d))
          throw new StarException("can't convert float " + text(d, false, at) + " to int", at);
        return Numbers.truncate(d);
      }
      return Boolean.TRUE.equals(value) ? BigInteger.ONE : BigInteger.ZERO;
    }
    int base = baseArg == null ? 10 : StringMethods.intArg(baseArg, "base", at);
    if (s.isEmpty()) throw new StarException("empty string", at);
    boolean negative = s.charAt(0) == '-';
    int first = negative || s.charAt(0) == '+' ? 1 : 0;
    if (s.length() > first + 1 && s.charAt(first) == '0') {
      int prefix =
          switch (s.charAt(first + 1)) {
            case 'x', 'X' -> 16;
            case 'o', 'O' -> 8;
            case 'b', 'B' -> 2;
            default -> 0;
          };
      if (base == 0 && prefix == 0) {
        throw new StarException(
            "cannot infer base when string begins with a 0: " + text(s, true, at), at);
      }
      // A mismatched prefix is part of the digits: 0b10 is valid hexadecimal.
      if (prefix != 0 && (base == 0 || base == prefix)) {
        base = prefix;
        first += 2;
      }
    }
    if (base == 0) base = 10;
    if (base < 2 || base > 36)
      throw new StarException("invalid base " + base + " (want 2 <= base <= 36)", at);
    while (first < s.length() - 1 && Character.digit(s.charAt(first), base) == 0) first++;
    if (first == s.length() || Character.digit(s.charAt(first), base) < 0) {
      throw new StarException("invalid base-" + base + " literal: " + text(s, true, at), at);
    }
    // Reject inputs guaranteed to exceed the bit budget before BigInteger parses all digits.
    int bitsPerDigit = 31 - Integer.numberOfLeadingZeros(base);
    checkSize((long) (s.length() - first - 1) * bitsPerDigit + 1, at);
    try {
      BigInteger magnitude = new BigInteger(s.substring(first), base);
      checkSize(magnitude.bitLength(), at);
      return negative ? magnitude.negate() : magnitude;
    } catch (NumberFormatException ex) {
      throw new StarException("invalid base-" + base + " literal: " + text(s, true, at), at);
    }
  }

  private static Tuple tuple(List<Object> args, Map<String, Object> kwargs, Node at) {
    if (!kwargs.isEmpty()) {
      String name = kwargs.keySet().iterator().next();
      throw new StarException(
          name.equals("x")
              ? "tuple() got named argument for positional-only parameter 'x'"
              : "tuple() got unexpected keyword argument '" + name + "'",
          at);
    }
    if (args.isEmpty()) return new Tuple(List.of());
    Object x = args.getFirst();
    var items = Sequences.iterableOrNull(x);
    if (items == null)
      throw new StarException(
          "in call to tuple(), parameter 'x' got value of type '" + type(x) + "', want 'iterable'",
          at);
    if (args.size() > 1)
      throw new StarException(
          "tuple() accepts no more than 1 positional argument but got " + args.size(), at);
    return x instanceof Tuple tuple ? tuple : Values.tuple(items, at);
  }

  static void rejectKeywords(String name, Map<String, Object> kwargs, Node at) {
    if (!kwargs.isEmpty()) throw new StarException(name + " does not accept named arguments", at);
  }

  static void arity(String name, List<Object> args, int min, int max, Node at) {
    if (args.size() < min || args.size() > max) {
      String count = min == max ? Integer.toString(min) : min + " to " + max;
      throw new StarException(name + " expects " + count + " arguments, got " + args.size(), at);
    }
  }
}
