package dev.trufflestar;

import static dev.trufflestar.Builtins.arity;
import static dev.trufflestar.Sequences.iterable;
import static dev.trufflestar.Values.NONE;
import static dev.trufflestar.Values.checkSize;
import static dev.trufflestar.Values.type;

import com.oracle.truffle.api.nodes.Node;
import dev.trufflestar.Sequences.Range;
import dev.trufflestar.StarlarkEngine.Tuple;
import dev.trufflestar.Values.GuestList;
import java.math.BigInteger;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.StringJoiner;
import java.util.regex.Pattern;

/** String operations, percent formatting and rendering of nested values. */
final class StringMethods {
  private StringMethods() {}

  static String string(Object value, Node at) {
    if (value instanceof String s) return s;
    throw new StarException("expected string, got " + type(value), at);
  }

  // Tuples are outside the supported data model, so only one conversion consumes a value.
  static String format(String pattern, Object value, Node at) {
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

  static Object method(
      String s, String name, List<Object> args, Map<String, Object> kwargs, Node at) {
    Builtins.rejectKeywords(name, kwargs, at);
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

  static String text(Object x, boolean repr, Node at) {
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
    if (x instanceof Tuple || x instanceof List<?>) {
      var list = iterable(x, at);
      var out =
          x instanceof Tuple
              ? new StringJoiner(", ", "(", list.size() == 1 ? ",)" : ")")
              : new StringJoiner(", ", "[", "]");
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
