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
import dev.trufflestar.StarlarkEngine.Tuple;
import dev.trufflestar.Values.GuestDict;
import dev.trufflestar.Values.GuestList;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.StringJoiner;

/** Builtin name resolution and calls, with arity checks shared by methods. */
final class Builtins {
  private Builtins() {}

  static boolean isBuiltin(String name) {
    return switch (name) {
      case "bool",
          "len",
          "range",
          "str",
          "type",
          "repr",
          "list",
          "tuple",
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
    if (name.equals("tuple")) return tuple(args, kwargs, at);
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
