package dev.trufflestar;

import static dev.trufflestar.Sequences.iterable;
import static dev.trufflestar.Values.NONE;
import static dev.trufflestar.Values.checkSize;
import static dev.trufflestar.Values.type;

import com.oracle.truffle.api.nodes.Node;
import dev.trufflestar.Sequences.Range;
import dev.trufflestar.StarlarkEngine.Tuple;
import dev.trufflestar.Values.GuestList;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.StringJoiner;

/** String operations, percent formatting and rendering of nested values. */
final class StringMethods {
  private StringMethods() {}

  static String string(Object value, Node at) {
    if (value instanceof String s) return s;
    throw new StarException("expected string, got " + type(value), at);
  }

  private static void append(StringBuilder out, String piece, Node at) {
    checkSize((long) out.length() + piece.length(), at);
    out.append(piece);
  }

  static String format(String pattern, Object value, Node at) {
    return formatPercent(
        pattern, value instanceof Tuple tuple ? tuple.items() : List.of(value), at);
  }

  static String formatPercent(String pattern, List<?> args, Node at) {
    var result = new StringBuilder();
    int next = 0;
    for (int i = 0; i < pattern.length(); i++) {
      char c = pattern.charAt(i);
      if (c != '%') {
        result.append(c);
      } else if (++i == pattern.length()) {
        throw new StarException(
            "incomplete format pattern ends with %: " + text(pattern, true, at), at);
      } else if (pattern.charAt(i) == '%') {
        result.append('%');
      } else {
        if (next == args.size()) {
          var values = new StringJoiner(", ", "(", args.size() == 1 ? ",)" : ")");
          for (Object arg : args) {
            values.add(text(arg, true, at));
            checkSize(values.length(), at);
          }
          throw new StarException(
              "not enough arguments for format pattern " + text(pattern, true, at) + ": " + values,
              at);
        }
        char spec = pattern.charAt(i);
        Object arg = args.get(next++);
        String rendered =
            switch (spec) {
              case 'r', 's' -> text(arg, spec == 'r', at);
              case 'd', 'o', 'x', 'X', 'e', 'E', 'f', 'F', 'g', 'G' -> numericFormat(spec, arg, at);
              default ->
                  throw new StarException(
                      "unsupported format character \""
                          + spec
                          + "\" at index "
                          + i
                          + " in "
                          + text(pattern, true, at),
                      at);
            };
        append(result, rendered, at);
      }
      checkSize(result.length(), at);
    }
    if (next != args.size())
      throw new StarException("not all arguments converted during string formatting", at);
    return result.toString();
  }

  private static String numericFormat(char spec, Object value, Node at) {
    if (!(value instanceof Number number)) {
      throw new StarException(
          "got " + type(value) + " for '%" + spec + "' format, want int or float", at);
    }
    if ("doxX".indexOf(spec) < 0) return formatFloat(number.doubleValue(), spec);
    if (value instanceof Double d && !Double.isFinite(d))
      throw new StarException("got " + formatFloat(d, 'g') + ", want a finite number", at);
    BigInteger n = value instanceof BigInteger i ? i : Numbers.truncate(number.doubleValue());
    if (spec == 'd') return n.toString();
    // Bazel formats negative machine integers in two's complement at their storage width.
    int bits = n.bitLength();
    if (n.signum() < 0 && bits <= 63) n = n.add(BigInteger.ONE.shiftLeft(bits <= 31 ? 32 : 64));
    String digits = n.toString(spec == 'o' ? 8 : 16);
    return spec == 'X' ? digits.toUpperCase(Locale.ROOT) : digits;
  }

  private static String formatFloat(double d, char spec) {
    if (Double.isNaN(d)) return "nan";
    if (!Double.isFinite(d)) return d < 0 ? "-inf" : "+inf";
    if (spec == 'f' || spec == 'F') return String.format(Locale.ROOT, "%f", d);
    if (spec == 'e' || spec == 'E') return String.format(Locale.ROOT, spec == 'e' ? "%e" : "%E", d);
    String digits = String.format(Locale.ROOT, spec == 'g' ? "%.17g" : "%.17G", d);
    int exponent = digits.indexOf(spec == 'g' ? 'e' : 'E');
    int point = digits.indexOf('.');
    if (exponent < 0 && point < 0) return digits + ".0";
    int end = exponent < 0 ? digits.length() : exponent;
    int min = exponent < 0 ? point + 2 : point + 1;
    while (end > min && digits.charAt(end - 1) == '0') end--;
    if (exponent < 0) return digits.substring(0, end);
    if (end == point + 1) end--;
    return digits.substring(0, end) + digits.substring(exponent);
  }

  // Fields that are not signed decimal int indices (including overflow) are keyword names.
  private static Integer fieldIndex(String field) {
    for (int i = 0; i < field.length(); i++) {
      char c = field.charAt(i);
      if (!(c == '-' && i == 0) && (c < '0' || c > '9')) return null;
    }
    try {
      return Integer.valueOf(field);
    } catch (NumberFormatException e) {
      return null;
    }
  }

  private static String formatFields(
      String pattern, List<Object> args, Map<String, Object> kwargs, Node at) {
    var out = new StringBuilder();
    int next = 0;
    boolean manual = false;
    for (int i = 0; i < pattern.length(); i++) {
      char c = pattern.charAt(i);
      if (c != '{' && c != '}') {
        out.append(c);
      } else if (i + 1 < pattern.length() && pattern.charAt(i + 1) == c) {
        out.append(c);
        i++;
      } else if (c == '}') {
        throw new StarException("Found '}' without matching '{'", at);
      } else {
        int start = ++i;
        while (i < pattern.length() && pattern.charAt(i) != '}') {
          char ch = pattern.charAt(i++);
          if (ch == '{') throw new StarException("Nested replacement fields are not supported", at);
          if (".[],".indexOf(ch) >= 0) {
            throw new StarException("Invalid character '" + ch + "' inside replacement field", at);
          }
        }
        if (i == pattern.length()) throw new StarException("Found '{' without matching '}'", at);
        String field = pattern.substring(start, i);
        Integer index = field.isEmpty() ? Integer.valueOf(next++) : fieldIndex(field);
        Object value;
        if (index != null) {
          if (!field.isEmpty()) manual = true;
          if (manual && next != 0)
            throw new StarException(
                "Cannot mix manual and automatic numbering of positional fields", at);
          if (index < 0 || index >= args.size())
            throw new StarException("No replacement found for index " + index, at);
          value = args.get(index);
        } else {
          value = kwargs.get(field);
          if (value == null) throw new StarException("Missing argument '" + field + "'", at);
        }
        append(out, text(value, false, at), at);
      }
      checkSize(out.length(), at);
    }
    return out.toString();
  }

  static Object method(
      String s, String name, List<Object> args, Map<String, Object> kwargs, Node at) {
    switch (name) {
      case "format" -> {
        return formatFields(s, args, kwargs, at);
      }
      case "strip", "lstrip", "rstrip" -> {
        var a = bind(name, args, kwargs, at, 0, List.of("chars"));
        return strip(s, name, a[0]);
      }
      case "split", "rsplit" -> {
        var a = bind(name, args, kwargs, at, 1, List.of("sep", "maxsplit"));
        String sep = (String) a[0];
        if (sep.isEmpty()) throw new StarException("Empty separator", at);
        return split(s, sep, limit(a[1], "maxsplit", at), name.equals("rsplit"), at);
      }
      case "splitlines" -> {
        var a = bind(name, args, kwargs, at, 0, List.of("keepends"));
        return splitLines(s, Boolean.TRUE.equals(a[0]), at);
      }
      case "replace" -> {
        var a = bind(name, args, kwargs, at, 2, List.of("old", "new", "count"));
        return replace(s, (String) a[0], (String) a[1], limit(a[2], "count", at), at);
      }
      case "startswith", "endswith", "find", "rfind", "index", "rindex", "count" -> {
        var a = bind(name, args, kwargs, at, 1, List.of("sub", "start", "end"));
        int start = bound(a[1], "start", 0, s.length(), at);
        int end = bound(a[2], "end", s.length(), s.length(), at);
        return search(s.substring(start, Math.max(start, end)), start, name, a[0], at);
      }
      case "lower", "upper", "capitalize", "title" -> {
        bind(name, args, kwargs, at, 0, List.of());
        checkSize(s.length(), at);
        return changeCase(s, name);
      }
      case "isalpha", "isalnum", "isdigit", "isspace", "isupper", "islower", "istitle" -> {
        bind(name, args, kwargs, at, 0, List.of());
        return classify(s, name);
      }
      case "elems" -> {
        bind(name, args, kwargs, at, 0, List.of());
        checkSize(s.length(), at);
        var chars = new ArrayList<String>(s.length());
        for (int i = 0; i < s.length(); i++) chars.add(String.valueOf(s.charAt(i)));
        return Collections.unmodifiableList(chars);
      }
      case "partition", "rpartition" -> {
        var a = bind(name, args, kwargs, at, 1, List.of("sep"));
        String sep = (String) a[0];
        if (sep.isEmpty()) throw new StarException("empty separator", at);
        boolean first = name.equals("partition");
        int pos = first ? s.indexOf(sep) : s.lastIndexOf(sep);
        if (pos < 0) return new Tuple(first ? List.of(s, "", "") : List.of("", "", s));
        return new Tuple(List.of(s.substring(0, pos), sep, s.substring(pos + sep.length())));
      }
      case "join" -> {
        var a = bind(name, args, kwargs, at, 1, List.of("elements"));
        var result = new StringJoiner(s);
        int index = 0;
        for (Object item : (List<?>) a[0]) {
          if (!(item instanceof String str))
            throw new StarException(
                "expected string for sequence element "
                    + index
                    + ", got '"
                    + text(item, false, at)
                    + "' of type "
                    + type(item),
                at);
          result.add(str);
          checkSize(result.length(), at);
          index++;
        }
        return result.toString();
      }
      case "removeprefix", "removesuffix" -> {
        boolean prefix = name.equals("removeprefix");
        var a = bind(name, args, kwargs, at, 1, List.of(prefix ? "prefix" : "suffix"));
        String part = (String) a[0];
        if (prefix) return s.startsWith(part) ? s.substring(part.length()) : s;
        return s.endsWith(part) ? s.substring(0, s.length() - part.length()) : s;
      }
      default -> throw new StarException("unsupported string method " + name, at);
    }
  }

  private static boolean asciiLower(char c) {
    return c >= 'a' && c <= 'z';
  }

  private static boolean asciiUpper(char c) {
    return c >= 'A' && c <= 'Z';
  }

  // Bazel uses ASCII case conversion except for title and the first char of capitalize.
  private static String changeCase(String s, String name) {
    char[] chars = s.toCharArray();
    boolean previousLetter = false;
    for (int i = 0; i < chars.length; i++) {
      char c = chars[i];
      if (name.equals("title")) {
        if (Character.isLetter(c)) {
          if (!previousLetter && Character.isLowerCase(c)) chars[i] = Character.toUpperCase(c);
          if (previousLetter && Character.isUpperCase(c)) chars[i] = Character.toLowerCase(c);
          previousLetter = true;
        } else previousLetter = false;
      } else if (name.equals("upper")) {
        if (asciiLower(c)) chars[i] = Character.toUpperCase(c);
      } else if (i == 0 && name.equals("capitalize")) {
        chars[i] = Character.toUpperCase(c);
      } else if (asciiUpper(c)) chars[i] = Character.toLowerCase(c);
    }
    return new String(chars);
  }

  private static boolean classify(String s, String name) {
    if (s.isEmpty()) return false;
    boolean previousCased = false;
    boolean anyCased = false;
    for (int i = 0; i < s.length(); i++) {
      char c = s.charAt(i);
      boolean lower = asciiLower(c);
      boolean upper = asciiUpper(c);
      boolean cased = upper || lower;
      boolean match =
          switch (name) {
            case "isalpha" -> cased;
            case "isalnum" -> cased || Character.isDigit(c);
            case "isdigit" -> Character.isDigit(c);
            case "isspace" -> (c >= 9 && c <= 13) || c == 0x85 || Character.isSpaceChar(c);
            case "isupper" -> !lower;
            case "islower" -> !upper;
            case "istitle" -> !cased || lower == previousCased;
            default -> throw new AssertionError(name);
          };
      if (!match) return false;
      previousCased = cased;
      anyCased |= cased;
    }
    return switch (name) {
      case "islower", "isupper", "istitle" -> anyCased;
      default -> true;
    };
  }

  // Bind positional arguments before keywords. Only split and rsplit have named parameters.
  private static Object[] bind(
      String name,
      List<Object> args,
      Map<String, Object> kwargs,
      Node at,
      int required,
      List<String> params) {
    int max = params.size();
    Object[] values = new Object[max];
    for (int i = 0; i < Math.min(max, args.size()); i++) {
      values[i] = checked(name, params.get(i), args.get(i), at);
    }
    if (args.size() > max) {
      if (max == 0) throw new StarException(name + "() got unexpected positional argument", at);
      throw new StarException(
          name
              + "() accepts no more than "
              + max
              + " positional argument"
              + (max == 1 ? "" : "s")
              + " but got "
              + args.size(),
          at);
    }
    for (var entry : kwargs.entrySet()) {
      String key = entry.getKey();
      int i = params.indexOf(key);
      if (i == -1)
        throw new StarException(
            name + "() got unexpected keyword argument '" + key + "'" + keywordHint(key, params),
            at);
      if (!name.equals("split") && !name.equals("rsplit")) {
        throw new StarException(
            name + "() got named argument for positional-only parameter '" + key + "'", at);
      }
      Object value = checked(name, key, entry.getValue(), at);
      if (values[i] != null)
        throw new StarException(name + "() got multiple values for argument '" + key + "'", at);
      values[i] = value;
    }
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
                + String.join(", ", params.subList(i, required)),
            at);
      }
    }
    return values;
  }

  // Bazel suggests a nearby parameter name based on case-insensitive edit distance.
  static String keywordHint(String key, List<String> params) {
    int best = Math.min(5, (key.length() + 1) / 2);
    String hint = "";
    for (String param : params) {
      if (Math.abs(key.length() - param.length()) >= best) continue;
      String word = key.toLowerCase(Locale.ROOT);
      int[] row = new int[param.length() + 1];
      for (int j = 0; j < row.length; j++) row[j] = j;
      for (int i = 1; i <= word.length(); i++) {
        int diagonal = row[0];
        row[0] = i;
        for (int j = 1; j < row.length; j++) {
          int above = row[j];
          int cost = word.charAt(i - 1) == param.charAt(j - 1) ? 0 : 1;
          row[j] = Math.min(diagonal + cost, 1 + Math.min(above, row[j - 1]));
          diagonal = above;
        }
      }
      if (row[param.length()] < best) {
        best = row[param.length()];
        hint = " (did you mean '" + param + "'?)";
      }
    }
    return hint;
  }

  private static Object checked(String name, String param, Object value, Node at) {
    if (param.equals("elements")) {
      var items = Sequences.iterableOrNull(value);
      if (items != null) return items;
    }
    String expected =
        switch (param) {
          case "elements" -> "iterable";
          case "keepends" -> value instanceof Boolean ? null : "bool";
          case "maxsplit", "count" -> value instanceof BigInteger ? null : "int";
          case "start", "end" ->
              value == NONE || value instanceof BigInteger ? null : "int or NoneType";
          case "chars" -> value == NONE || value instanceof String ? null : "string or NoneType";
          case "sub" ->
              value instanceof String || (name.endsWith("with") && value instanceof Tuple)
                  ? null
                  : name.endsWith("with") ? "string or tuple" : "string";
          default -> value instanceof String ? null : "string";
        };
    if (expected != null)
      throw new StarException(
          "in call to "
              + name
              + "(), parameter '"
              + param
              + "' got value of type '"
              + type(value)
              + "', want '"
              + expected
              + "'",
          at);
    return value;
  }

  static int intArg(Object value, String param, Node at) {
    BigInteger n = (BigInteger) value;
    if (n.bitLength() > 31)
      throw new StarException(
          "got " + n + " for " + param + ", want value in signed 32-bit range", at);
    return n.intValue();
  }

  private static int limit(Object value, String param, Node at) {
    int n = value == null ? -1 : intArg(value, param, at);
    return n < 0 ? Integer.MAX_VALUE : n;
  }

  private static int bound(Object value, String param, int fallback, int length, Node at) {
    if (value == null || value == NONE) return fallback;
    int i = intArg(value, param, at);
    return i < 0 ? Math.max(0, i + length) : Math.min(length, i);
  }

  private static Object search(String slice, int start, String name, Object sub, Node at) {
    if (name.endsWith("with"))
      return matches(slice, name, sub instanceof Tuple tuple ? tuple.items() : List.of(sub), at);
    String part = (String) sub;
    if (name.equals("count")) {
      if (part.isEmpty()) return BigInteger.valueOf(slice.length() + 1L);
      int count = 0;
      for (int i = slice.indexOf(part); i >= 0; i = slice.indexOf(part, i + part.length())) count++;
      return BigInteger.valueOf(count);
    }
    int index = name.startsWith("r") ? slice.lastIndexOf(part) : slice.indexOf(part);
    if (index < 0 && name.endsWith("index")) throw new StarException("substring not found", at);
    return BigInteger.valueOf(index < 0 ? -1 : start + index);
  }

  static boolean matches(String slice, String name, List<?> parts, Node at) {
    boolean found = false;
    for (int i = 0; i < parts.size(); i++) {
      if (!(parts.get(i) instanceof String part)) {
        throw new StarException(
            "at index "
                + i
                + " of sub, got element of type "
                + type(parts.get(i))
                + ", want string",
            at);
      }
      found |= name.equals("startswith") ? slice.startsWith(part) : slice.endsWith(part);
    }
    return found;
  }

  // Starlark's default set is Latin-1 whitespace. Explicit characters are a set, not a prefix.
  private static String strip(String s, String name, Object chars) {
    String set = chars instanceof String str ? str : "\t\n\013\f\r\034\035\036\037 \205\240";
    var trim = new BitSet();
    for (int i = 0; i < set.length(); i++) trim.set(set.charAt(i));
    int start = 0;
    int end = s.length();
    if (!name.equals("rstrip")) while (start < end && trim.get(s.charAt(start))) start++;
    if (!name.equals("lstrip")) while (end > start && trim.get(s.charAt(end - 1))) end--;
    return s.substring(start, end);
  }

  private static GuestList split(String s, String sep, int limit, boolean reverse, Node at) {
    var result = new ArrayList<String>();
    int start = 0;
    int end = s.length();
    while (result.size() < limit) {
      int i = reverse ? s.lastIndexOf(sep, end - sep.length()) : s.indexOf(sep, start);
      if (i < 0) break;
      checkSize(result.size() + 2L, at);
      if (reverse) {
        result.add(s.substring(i + sep.length(), end));
        end = i;
      } else {
        result.add(s.substring(start, i));
        start = i + sep.length();
      }
    }
    result.add(s.substring(start, end));
    if (reverse) Collections.reverse(result);
    return new GuestList(result);
  }

  private static GuestList splitLines(String s, boolean keepEnds, Node at) {
    var result = new ArrayList<String>();
    int start = 0;
    for (int i = 0; i < s.length(); i++) {
      char c = s.charAt(i);
      if (c != '\n' && c != '\r') continue;
      int end = i;
      if (c == '\r' && i + 1 < s.length() && s.charAt(i + 1) == '\n') i++;
      checkSize(result.size() + 1L, at);
      result.add(s.substring(start, keepEnds ? i + 1 : end));
      start = i + 1;
    }
    if (start < s.length()) {
      checkSize(result.size() + 1L, at);
      result.add(s.substring(start));
    }
    return new GuestList(result);
  }

  private static String replace(String s, String old, String replacement, int count, Node at) {
    if (count == 0 || old.equals(replacement)) return s;
    var out = new StringBuilder();
    int start = 0;
    for (int n = 0; n < count; n++) {
      // Empty matches occur between characters, including both ends.
      int i = old.isEmpty() ? n : s.indexOf(old, start);
      if (i < 0 || i > s.length()) break;
      checkSize((long) out.length() + (i - start) + replacement.length(), at);
      out.append(s, start, i).append(replacement);
      start = i + old.length();
    }
    checkSize((long) out.length() + s.length() - start, at);
    return out.append(s, start, s.length()).toString();
  }

  private static String quote(String s, Node at) {
    checkSize(s.length() + 2L, at);
    var out = new StringBuilder(s.length() + 2);
    out.append('"');
    for (int i = 0; i < s.length(); i++) {
      char c = s.charAt(i);
      switch (c) {
        case '\\', '"' -> out.append('\\').append(c);
        case '\n' -> out.append("\\n");
        case '\r' -> out.append("\\r");
        case '\t' -> out.append("\\t");
        default -> {
          if (c < 32) {
            out.append("\\x")
                .append(Character.forDigit(c >> 4, 16))
                .append(Character.forDigit(c & 15, 16));
          } else {
            out.append(c);
          }
        }
      }
      checkSize(out.length() + 1L, at);
    }
    return out.append('"').toString();
  }

  static String text(Object x, boolean repr, Node at) {
    if (x == NONE) return "None";
    if (x instanceof Boolean b) return b ? "True" : "False";
    if (x instanceof String s) return repr ? quote(s, at) : s;
    if (Values.container(x) || x instanceof Standalone.Depset) {
      var out = new StringBuilder();
      render(x, out, new IdentityHashMap<>(), repr, at);
      return out.toString();
    }
    if (x instanceof Double d) return formatFloat(d, 'g');
    if (x instanceof Range || x instanceof BigInteger) return x.toString();
    if (x instanceof Statement.Function fn) return "<function " + fn.signature().name() + ">";
    if (x instanceof Expression.Builtin builtin)
      return "<built-in function " + builtin.name() + ">";
    if (x instanceof Expression.BoundMethod method)
      return "<built-in method " + method.name() + " of " + type(method.receiver()) + " value>";
    if (x instanceof StarlarkEngine.HostValue value) {
      String rendered = value.render(repr);
      if (rendered != null) return rendered;
    }
    throw new StarException("cannot convert " + type(x) + " to string", at);
  }

  // Track ancestors, not all visited values: repeated aliases render in full unless
  // they occur on the current path. One output buffer bounds the entire expansion.
  private static void render(
      Object x, StringBuilder out, IdentityHashMap<Object, Boolean> active, boolean repr, Node at) {
    if (!Values.container(x) && !(x instanceof Standalone.Depset)) {
      append(out, text(x, true, at), at);
      return;
    }
    // str enters the printer directly. Only repr (including each nested element)
    // registers its argument on the recursion stack.
    if (repr && active.put(x, true) != null) {
      append(out, "...", at);
      return;
    }
    if (active.size() > 100) throw new StarException("value too deeply nested to render", at);
    if (x instanceof Standalone.Struct struct) {
      append(out, "struct(", at);
      boolean first = true;
      for (var field : struct.fields().entrySet()) {
        if (!first) append(out, ", ", at);
        first = false;
        append(out, field.getKey(), at);
        append(out, " = ", at);
        render(field.getValue(), out, active, true, at);
      }
      append(out, ")", at);
    } else if (x instanceof Standalone.Depset set) {
      append(out, "depset(", at);
      render(set.flatten(at), out, active, true, at);
      if (!set.order.equals("default")) append(out, ", order = " + quote(set.order, at), at);
      append(out, ")", at);
    } else if (x instanceof SetValue set) {
      append(out, "set(", at);
      if (!set.items().isEmpty()) {
        append(out, "[", at);
        boolean first = true;
        for (Object element : set.items()) {
          if (!first) append(out, ", ", at);
          first = false;
          render(element, out, active, true, at);
        }
        append(out, "]", at);
      }
      append(out, ")", at);
    } else if (x instanceof Map<?, ?> dict) {
      append(out, "{", at);
      boolean first = true;
      for (var entry : dict.entrySet()) {
        if (!first) append(out, ", ", at);
        first = false;
        render(entry.getKey(), out, active, true, at);
        append(out, ": ", at);
        render(entry.getValue(), out, active, true, at);
      }
      append(out, "}", at);
    } else {
      var items = iterable(x, at);
      boolean tuple = x instanceof Tuple;
      append(out, tuple ? "(" : "[", at);
      for (int i = 0; i < items.size(); i++) {
        if (i != 0) append(out, ", ", at);
        render(items.get(i), out, active, true, at);
      }
      if (tuple && items.size() == 1) append(out, ",", at);
      append(out, tuple ? ")" : "]", at);
    }
    if (repr) active.remove(x);
  }
}
