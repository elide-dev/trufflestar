package dev.trufflestar;

import com.oracle.graal.python.pegparser.sst.CmpOpTy;
import com.oracle.graal.python.pegparser.sst.OperatorTy;
import com.oracle.graal.python.pegparser.sst.UnaryOpTy;
import com.oracle.truffle.api.CompilerDirectives.TruffleBoundary;
import com.oracle.truffle.api.nodes.Node;
import dev.trufflestar.Sequences.Range;
import dev.trufflestar.StarlarkEngine.Tuple;
import java.math.BigInteger;
import java.util.AbstractList;
import java.util.AbstractMap;
import java.util.Collection;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Shared value representations and operation boundaries for AST nodes. */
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
    private boolean shared;

    GuestDict(Map<Object, Object> items) {
      replace(items);
    }

    void replace(Map<Object, Object> items) {
      this.items = items;
      shared = true;
    }

    void putItem(Object key, Object value, Node at) {
      // Detach from supplied contents or an exposed entry view once per run of writes.
      if (shared) {
        items = Numbers.newDict(items);
        shared = false;
      }
      if (items.size() >= LIMIT && !items.containsKey(key)) checkSize((long) items.size() + 1, at);
      items.put(key, value);
    }

    @Override
    public int size() {
      return items.size();
    }

    @Override
    public Set<Entry<Object, Object>> entrySet() {
      shared = true;
      return Collections.unmodifiableMap(items).entrySet();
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

  // None is a singleton. Container comparisons must also avoid calling Java equals on cycles.
  @SuppressWarnings("ReferenceEquality")
  static boolean identical(Object x, Object y) {
    return x == y;
  }

  static boolean isNone(Object value) {
    return identical(value, NONE);
  }

  static String type(Object x) {
    if (x instanceof StarlarkEngine.HostValue value) return value.typeName();
    if (x instanceof Standalone.Struct) return "struct";
    if (x instanceof Standalone.Depset) return "depset";
    if (x instanceof Expression.BoundMethod || x instanceof Expression.Builtin)
      return "builtin_function_or_method";
    if (isNone(x)) return "NoneType";
    if (x instanceof Boolean) return "bool";
    if (x instanceof BigInteger) return "int";
    if (x instanceof Double) return "float";
    if (x instanceof String) return "string";
    if (x instanceof Tuple) return "tuple";
    if (x instanceof SetValue) return "set";
    if (x instanceof List<?>) return "list";
    if (x instanceof Map<?, ?>) return "dict";
    if (x instanceof Range) return "range";
    return "function";
  }

  @TruffleBoundary
  static boolean truth(Object x) {
    if (x instanceof StarlarkEngine.HostValue value) return value.truth();
    if (x instanceof Standalone.Depset set) return !set.isEmpty();
    if (isNone(x)) return false;
    if (x instanceof Boolean b) return b;
    if (x instanceof BigInteger i) return i.signum() != 0;
    if (x instanceof Double d) return d != 0;
    if (x instanceof String s) return !s.isEmpty();
    if (x instanceof Tuple tuple) return !tuple.items().isEmpty();
    if (x instanceof SetValue set) return !set.items().isEmpty();
    if (x instanceof List<?> list) return !list.isEmpty();
    if (x instanceof Map<?, ?> map) return !map.isEmpty();
    if (x instanceof Range range) return range.size() > 0;
    return true;
  }

  @TruffleBoundary(transferToInterpreterOnException = false)
  static Object unary(UnaryOpTy op, Object x, Node at) {
    if (op == UnaryOpTy.Not) return !truth(x);
    return Numbers.unary(op, x, at);
  }

  @TruffleBoundary(transferToInterpreterOnException = false)
  static Object binary(OperatorTy op, Object x, Object y, Node at) {
    if (op == OperatorTy.Mod && x instanceof String pattern)
      return StringMethods.format(pattern, y, at);
    if (x instanceof SetValue || y instanceof SetValue) return SetValue.binary(op, x, y, false, at);
    if (op == OperatorTy.Div || x instanceof Double || y instanceof Double)
      return Numbers.floating(op, x, y, at);
    if (x instanceof BigInteger a && y instanceof BigInteger b) {
      return Numbers.binary(op, a, b, at);
    }
    return Sequences.binary(op, x, y, at);
  }

  @TruffleBoundary(transferToInterpreterOnException = false)
  static boolean compare(CmpOpTy op, Object x, Object y, Node at) {
    return switch (op) {
      case Eq -> equal(x, y, at);
      case NotEq -> !equal(x, y, at);
      case Lt -> order(x, y, at) < 0;
      case Gt -> order(x, y, at) > 0;
      case LtE -> order(x, y, at) <= 0;
      case GtE -> order(x, y, at) >= 0;
      case In, NotIn -> {
        boolean found;
        if (y instanceof String s) found = s.contains(StringMethods.string(x, at));
        else if (y instanceof SetValue set) found = set.contains(x, at);
        else if (y instanceof Map<?, ?> map) found = map.containsKey(key(x, at));
        else if (y instanceof Range range) found = range.contains(x, at);
        else {
          found = false;
          for (Object item : iterable(y, at)) {
            if (equal(item, x, at)) {
              found = true;
              break;
            }
          }
        }
        yield op == CmpOpTy.In ? found : !found;
      }
      default -> throw new StarException("unsupported comparison " + op, at);
    };
  }

  static boolean container(Object value) {
    if (value instanceof Standalone.Struct) return true;
    return value instanceof List<?>
        || value instanceof Map<?, ?>
        || value instanceof Tuple
        || value instanceof SetValue;
  }

  static boolean equal(Object x, Object y, Node at) {
    if (identical(x, y)) return true;
    if (!container(x)) return Numbers.equal(x, y);
    return new Equality(at).test(x, y, 0);
  }

  // Compare pairs by identity so recursion cannot call Java collection equals/hashCode.
  // A revisited pair closes a cycle. Other siblings still have to agree.
  private static final class Equality {
    private final Node at;
    private final IdentityHashMap<Object, Set<Object>> pairs = new IdentityHashMap<>();
    private int remaining = LIMIT;

    Equality(Node at) {
      this.at = at;
    }

    boolean test(Object x, Object y, int depth) {
      if (identical(x, y)) return true;
      if (!container(x)) return Numbers.equal(x, y);
      if (!container(y) || !type(x).equals(type(y))) return false;
      if (x instanceof Standalone.Struct a && y instanceof Standalone.Struct b)
        return test(a.fields(), b.fields(), depth);
      int size = Sequences.length(x, at);
      if (size != Sequences.length(y, at)) return false;
      if (size == 0) return true;
      if (!pairs
          .computeIfAbsent(x, ignored -> Collections.newSetFromMap(new IdentityHashMap<>(1)))
          .add(y)) return true;
      if (depth > 100) throw new StarException("comparison too deeply nested", at);
      if ((remaining -= size) < 0) throw new StarException("comparison exceeds size limit", at);
      if (x instanceof SetValue a && y instanceof SetValue b)
        return a.items().containsAll(b.items());
      if (x instanceof Map<?, ?> a && y instanceof Map<?, ?> b) {
        for (var entry : a.entrySet()) {
          Object other = b.get(entry.getKey());
          if (other == null || !test(entry.getValue(), other, depth + 1)) return false;
        }
      } else {
        var a = iterable(x, at);
        var b = iterable(y, at);
        for (int i = 0; i < size; i++) if (!test(a.get(i), b.get(i), depth + 1)) return false;
      }
      return true;
    }
  }

  static int order(Object x, Object y, Node at) {
    return order(x, y, at, 0);
  }

  private static int order(Object x, Object y, Node at, int depth) {
    if (depth > 100) throw new StarException("comparison too deeply nested", at);
    if (x instanceof String a && y instanceof String b) return a.compareTo(b);
    if (x instanceof Number a && y instanceof Number b) return Numbers.compare(a, b);
    if (x instanceof Boolean a && y instanceof Boolean b) return a.compareTo(b);
    if (x instanceof Tuple || y instanceof Tuple) {
      if (!(x instanceof Tuple a && y instanceof Tuple b))
        throw new StarException("unsupported comparison: " + type(x) + " <=> " + type(y), at);
      return order(a.items(), b.items(), at, depth);
    }
    if (x instanceof List<?> a && y instanceof List<?> b) {
      for (int i = 0; i < Math.min(a.size(), b.size()); i++) {
        if (!equal(a.get(i), b.get(i), at)) return order(a.get(i), b.get(i), at, depth + 1);
      }
      return Integer.compare(a.size(), b.size());
    }
    throw new StarException("unsupported comparison: " + type(x) + " <=> " + type(y), at);
  }

  static Object key(Object x, Node at) {
    return key(x, at, false);
  }

  static Object key(Object x, Node at, boolean quoteType) {
    if (x instanceof Tuple || x instanceof Standalone.Struct)
      checkCompositeKey(x, at, 0, 0, false, true);
    if (unhashable(x)) {
      String name = type(x);
      quoteType |=
          x instanceof SetValue
              || x instanceof Expression.BoundMethod
              || x instanceof Expression.Builtin
              || x instanceof StarlarkEngine.HostValue;
      throw new StarException("unhashable type: " + (quoteType ? "'" + name + "'" : name), at);
    }
    return x;
  }

  private static boolean unhashable(Object x) {
    return x instanceof List<?>
        || x instanceof Map<?, ?>
        || x instanceof SetValue
        || x instanceof Range
        || x instanceof Expression.BoundMethod
        || x instanceof Expression.Builtin
        || (x instanceof StarlarkEngine.HostValue value && !value.isHashable());
  }

  // Unlike dictionary lookup, Bazel set membership treats unhashable probes as misses.
  // Avoid calling Java hashCode on such objects, which can even contain themselves.
  static boolean possibleSetElement(Object value, Node at) {
    if (value instanceof Tuple || value instanceof Standalone.Struct)
      return checkCompositeKey(value, at, 0, 0, false, false) >= 0;
    return !unhashable(value);
  }

  // Hashing a tuple or struct walks its expanded contents. Bound the work even when repeated
  // references make a small object graph expand exponentially.
  private static int checkCompositeKey(
      Object value, Node at, int depth, int size, boolean inStruct, boolean required) {
    if (depth > 100) throw new StarException(type(value) + " key too deeply nested", at);
    inStruct |= value instanceof Standalone.Struct;
    Collection<?> items =
        value instanceof Tuple tuple
            ? tuple.items()
            : ((Standalone.Struct) value).fields().values();
    checkSize((long) size + items.size(), at);
    size += items.size();
    for (Object item : items) {
      if (item instanceof Tuple || item instanceof Standalone.Struct) {
        size = checkCompositeKey(item, at, depth + 1, size, inStruct, required);
        if (size < 0) return -1;
      } else if (unhashable(item)) {
        if (!required) return -1;
        throw new StarException(
            "unhashable type: '" + (inStruct ? "struct" : type(item)) + "'", at);
      }
    }
    return size;
  }

  @TruffleBoundary(transferToInterpreterOnException = false)
  static Tuple tuple(List<?> items, Node at) {
    checkSize(items.size(), at);
    return new Tuple(items);
  }

  @TruffleBoundary
  static List<Object> list(List<Object> items) {
    return new GuestList(items);
  }

  @TruffleBoundary(transferToInterpreterOnException = false)
  static Map<Object, Object> dict(List<Object> keys, List<Object> values, Node at) {
    return Sequences.dict(keys, values, at);
  }

  // Avoid compiling arbitrary Java collection iterators into the guest loop.
  @TruffleBoundary
  static Object[] iterationItems(Object value, Node at) {
    return iterable(value, at).toArray();
  }

  static List<?> iterable(Object value, Node at) {
    return Sequences.iterable(value, at);
  }

  static List<?> iterableOrNull(Object value) {
    return Sequences.iterableOrNull(value);
  }

  @TruffleBoundary(transferToInterpreterOnException = false)
  static Object index(Object x, Object subscript, Node at) {
    return Sequences.index(x, subscript, at);
  }

  static boolean isBuiltin(String name) {
    return Builtins.isBuiltin(name);
  }

  @TruffleBoundary(transferToInterpreterOnException = false)
  static Object builtin(String name, List<Object> args, Map<String, Object> kwargs, Node at) {
    return Builtins.call(name, args, kwargs, at);
  }

  @TruffleBoundary(transferToInterpreterOnException = false)
  static Object method(
      Object receiver, String name, List<Object> args, Map<String, Object> kwargs, Node at) {
    if (receiver instanceof String s) return StringMethods.method(s, name, args, kwargs, at);
    if (receiver instanceof Standalone.Depset set && name.equals("to_list")) {
      Builtins.rejectKeywords(name, kwargs, at);
      Builtins.arity(name, args, 0, 0, at);
      return new GuestList(set.flatten(at));
    }
    return Sequences.method(receiver, name, args, kwargs, at);
  }
}
