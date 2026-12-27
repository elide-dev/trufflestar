package dev.trufflestar;

import static dev.trufflestar.Values.checkSize;
import static dev.trufflestar.Values.type;

import com.oracle.graal.python.pegparser.sst.OperatorTy;
import com.oracle.graal.python.pegparser.sst.UnaryOpTy;
import com.oracle.truffle.api.nodes.Node;
import dev.trufflestar.StarlarkEngine.Tuple;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.AbstractMap;
import java.util.AbstractSet;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** Arithmetic, numeric comparison, and equality of integer and floating-point keys. */
final class Numbers {
  private Numbers() {}

  static double asDouble(Number n, Node at) {
    double d = n.doubleValue();
    if (n instanceof BigInteger && !Double.isFinite(d))
      throw new StarException("int too large to convert to float", at);
    return d;
  }

  static double parseFloat(Object value, Node at) {
    if (value instanceof Number number) return asDouble(number, at);
    if (value instanceof Boolean b) return b ? 1.0 : 0.0;
    String s = (String) value;
    if (s.isEmpty()) throw new StarException("empty string", at);
    // Bazel accepts signed Infinity, but the unsigned form must be abbreviated.
    if ("fFnNyY".indexOf(s.charAt(s.length() - 1)) >= 0) {
      return switch (s.toLowerCase(Locale.ROOT)) {
        case "nan", "+nan", "-nan" -> Double.NaN;
        case "inf", "+inf", "+infinity" -> Double.POSITIVE_INFINITY;
        case "-inf", "-infinity" -> Double.NEGATIVE_INFINITY;
        default -> throw new StarException("invalid float literal: " + s, at);
      };
    }
    try {
      double d = Double.parseDouble(s);
      if (!Double.isFinite(d)) throw new StarException("floating-point number too large", at);
      return d;
    } catch (NumberFormatException e) {
      throw new StarException("invalid float literal: " + s, at);
    }
  }

  // BigDecimal(double) captures the binary value exactly. Parsing Double.toString would
  // silently change large integer keys such as 1e23 to their shortest decimal spelling.
  static BigInteger truncate(double d) {
    if (d >= -0x1p63 && d < 0x1p63) return BigInteger.valueOf((long) d);
    return new BigDecimal(d).toBigInteger();
  }

  static int compare(Number a, Number b) {
    if (a instanceof BigInteger x) {
      if (b instanceof BigInteger y) return x.compareTo(y);
      return compareInt(x, b.doubleValue());
    }
    if (b instanceof BigInteger y) return -compareInt(y, a.doubleValue());
    double x = a.doubleValue();
    double y = b.doubleValue();
    // Signed zeros compare equal. NaN sorts after infinities and equals itself.
    return x == y ? 0 : Double.compare(x, y);
  }

  private static int compareInt(BigInteger integer, double d) {
    if (!Double.isFinite(d)) return d < 0 ? 1 : -1;
    double rounded = integer.doubleValue();
    if (rounded != d) return Double.compare(rounded, d);
    return integer.compareTo(truncate(d));
  }

  static boolean equal(Object x, Object y) {
    if (x instanceof Number a && y instanceof Number b) return compare(a, b) == 0;
    return x.equals(y);
  }

  static Object floating(OperatorTy op, Object x, Object y, Node at) {
    if (x instanceof Number a && y instanceof Number b) {
      double left = asDouble(a, at);
      double right = asDouble(b, at);
      return switch (op) {
        case Add -> left + right;
        case Sub -> left - right;
        case Mult -> left * right;
        case Div -> {
          if (right == 0) throw new StarException("floating-point division by zero", at);
          yield left / right;
        }
        case FloorDiv -> {
          if (right == 0) throw new StarException("integer division by zero", at);
          yield Math.floor(left / right);
        }
        case Mod -> {
          if (right == 0) throw new StarException("floating-point modulo by zero", at);
          double rem = left % right;
          yield rem != 0 && (rem < 0) != (right < 0) ? rem + right : rem;
        }
        default -> throw unsupported(op, x, y, at);
      };
    }
    throw unsupported(op, x, y, at);
  }

  static StarException unsupported(OperatorTy op, Object x, Object y, Node at) {
    String symbol =
        switch (op) {
          case Add -> "+";
          case Sub -> "-";
          case Mult -> "*";
          case Div -> "/";
          case FloorDiv -> "//";
          case Mod -> "%";
          case LShift -> "<<";
          case RShift -> ">>";
          case BitAnd -> "&";
          case BitOr -> "|";
          case BitXor -> "^";
          default -> op.toString();
        };
    return new StarException(
        "unsupported binary operation: " + type(x) + " " + symbol + " " + type(y), at);
  }

  // Canonicalize only for hashing and lookup. Iteration and repr expose the first key as
  // inserted, even if a later assignment used a different equal numeric type.
  private static Object canonical(Object key) {
    if (key instanceof Double d && Double.isFinite(d) && Math.rint(d) == d) return truncate(d);
    if (key instanceof Standalone.Struct struct) {
      Map<String, Object> copy = null;
      for (var field : struct.fields().entrySet()) {
        Object normalized = canonical(field.getValue());
        if (!Values.identical(normalized, field.getValue())) {
          if (copy == null) copy = new LinkedHashMap<>(struct.fields());
          copy.put(field.getKey(), normalized);
        }
      }
      if (copy != null) return new Standalone.Struct(copy);
    }
    if (key instanceof Tuple tuple) {
      var items = tuple.items();
      ArrayList<Object> copy = null;
      for (int i = 0; i < items.size(); i++) {
        Object item = items.get(i);
        Object normalized = canonical(item);
        if (!Values.identical(normalized, item)) {
          if (copy == null) copy = new ArrayList<>(items);
          copy.set(i, normalized);
        }
      }
      if (copy != null) return new Tuple(copy);
    }
    return key;
  }

  static Map<Object, Object> newDict() {
    return new NumericMap();
  }

  static Map<Object, Object> newDict(Map<?, ?> source) {
    var dict = newDict();
    dict.putAll(source);
    return dict;
  }

  private static final class NumericMap extends AbstractMap<Object, Object> {
    private final Map<Object, Entry<Object, Object>> entries = new LinkedHashMap<>();

    @Override
    public Object put(Object key, Object value) {
      Object normalized = canonical(key);
      var previous = entries.get(normalized);
      if (previous != null) return previous.setValue(value);
      entries.put(normalized, new SimpleEntry<>(key, value));
      return null;
    }

    @Override
    public Object get(Object key) {
      var entry = entries.get(canonical(key));
      return entry == null ? null : entry.getValue();
    }

    @Override
    public boolean containsKey(Object key) {
      return entries.containsKey(canonical(key));
    }

    @Override
    public Object remove(Object key) {
      var entry = entries.remove(canonical(key));
      return entry == null ? null : entry.getValue();
    }

    @Override
    public Set<Entry<Object, Object>> entrySet() {
      return new AbstractSet<>() {
        @Override
        public Iterator<Entry<Object, Object>> iterator() {
          return entries.values().iterator();
        }

        @Override
        public int size() {
          return entries.size();
        }
      };
    }
  }

  static int integer(Object value, Node at) {
    if (value instanceof BigInteger i && i.bitLength() <= 31) return i.intValue();
    throw new StarException("expected a 32-bit integer", at);
  }

  static Object unary(UnaryOpTy op, Object x, Node at) {
    if (x instanceof Double d) {
      return switch (op) {
        case USub -> -d;
        case UAdd -> d;
        default -> throw new StarException("unsupported unary operation: ~float", at);
      };
    }
    if (!(x instanceof BigInteger i)) throw new StarException("expected int, got " + type(x), at);
    return switch (op) {
      case USub -> i.negate();
      case UAdd -> i;
      case Invert -> i.not();
      default -> throw new StarException("unsupported unary operation " + op, at);
    };
  }

  static BigInteger binary(OperatorTy op, BigInteger a, BigInteger b, Node at) {
    return switch (op) {
      case Add -> a.add(b);
      case Sub -> a.subtract(b);
      case Mult -> {
        checkSize((long) a.bitLength() + b.bitLength(), at);
        yield a.multiply(b);
      }
      case Mod, FloorDiv -> {
        if (b.signum() == 0)
          throw new StarException(
              op == OperatorTy.Mod ? "integer modulo by zero" : "integer division by zero", at);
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
}
