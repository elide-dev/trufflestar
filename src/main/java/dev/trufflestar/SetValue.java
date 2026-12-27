package dev.trufflestar;

import static dev.trufflestar.Values.NONE;
import static dev.trufflestar.Values.checkSize;

import com.oracle.graal.python.pegparser.sst.OperatorTy;
import com.oracle.truffle.api.nodes.Node;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Insertion-ordered Starlark set. Share dictionary key semantics, including int/float aliases. */
final class SetValue {
  static final Set<String> METHODS =
      Set.of(
          "add",
          "clear",
          "difference",
          "difference_update",
          "discard",
          "intersection",
          "intersection_update",
          "isdisjoint",
          "issubset",
          "issuperset",
          "pop",
          "remove",
          "symmetric_difference",
          "symmetric_difference_update",
          "union",
          "update");

  private final Map<Object, Object> elements = Numbers.newDict();
  private final Set<Object> items = Collections.unmodifiableSet(elements.keySet());

  Set<Object> items() {
    return items;
  }

  void replace(SetValue converted) {
    elements.clear();
    elements.putAll(converted.elements);
  }

  boolean contains(Object value, Node at) {
    return Values.possibleSetElement(value, at) && elements.containsKey(value);
  }

  void add(Object value, Node at) {
    elements.put(Values.key(value, at, true), true);
    checkSize(elements.size(), at);
  }

  static SetValue construct(List<Object> args, Map<String, Object> kwargs, Node at) {
    Sequences.bind("set", args, kwargs, at, 0, "elements");
    return args.isEmpty() ? new SetValue() : copyOf(args.getFirst(), "set", at);
  }

  private static SetValue copyOf(Object value, String name, Node at) {
    var result = new SetValue();
    if (value instanceof SetValue set) {
      result.elements.putAll(set.elements);
    } else {
      var items = Sequences.iterableOrNull(value);
      if (items == null)
        throw new StarException(
            "for "
                + name
                + " argument got value of type '"
                + Values.type(value)
                + "', want a collection of hashable elements",
            at);
      checkSize(items.size(), at);
      for (int i = 0; i < items.size(); i++) {
        Builtins.poll(i, at);
        result.add(items.get(i), at);
      }
    }
    return result;
  }

  private static SetValue other(Object value, String name, Node at) {
    return value instanceof SetValue set ? set : copyOf(value, name, at);
  }

  static Object binary(OperatorTy op, Object x, Object y, boolean inplace, Node at) {
    if (!(x instanceof SetValue left && y instanceof SetValue right)
        || !(op == OperatorTy.BitOr
            || op == OperatorTy.BitAnd
            || op == OperatorTy.BitXor
            || op == OperatorTy.Sub)) {
      throw Numbers.unsupported(op, x, y, at);
    }
    if (inplace) StarLanguage.MODULES.get(at).checkMutable(left, at);
    var result = inplace ? left : copyOf(left, "", at);
    result.combine(op, right, at);
    if (inplace) StarLanguage.MODULES.get(at).syncMutation(left, at);
    return result;
  }

  private void combine(OperatorTy op, SetValue other, Node at) {
    if (this == other) {
      if (op == OperatorTy.Sub || op == OperatorTy.BitXor) elements.clear();
      return;
    }
    int i = 0;
    if (op == OperatorTy.BitAnd) {
      for (var it = elements.keySet().iterator(); it.hasNext(); ) {
        Builtins.poll(i++, at);
        if (!other.elements.containsKey(it.next())) it.remove();
      }
      return;
    }
    // 'other' has already been deduplicated: a repeated input to symmetric
    // difference toggles membership once, preserving left-then-right order.
    for (Object key : other.items) {
      Builtins.poll(i++, at);
      if (op == OperatorTy.Sub) elements.remove(key);
      else if (op == OperatorTy.BitOr || elements.remove(key) == null) {
        elements.put(key, true);
        checkSize(elements.size(), at);
      }
    }
  }

  Object method(String name, List<Object> args, Map<String, Object> kwargs, Node at) {
    switch (name) {
      case "pop", "clear" -> Sequences.bind(name, args, kwargs, at, 0);
      case "add", "remove", "discard" -> Sequences.bind(name, args, kwargs, at, 1, "element");
      case "issubset",
          "issuperset",
          "isdisjoint",
          "symmetric_difference",
          "symmetric_difference_update" ->
          Sequences.bind(name, args, kwargs, at, 1, "other");
      default -> {
        if (!kwargs.isEmpty())
          throw new StarException(
              name
                  + "() got unexpected keyword argument '"
                  + kwargs.keySet().iterator().next()
                  + "'",
              at);
      }
    }
    return switch (name) {
      case "issubset" -> other(args.getFirst(), name, at).items.containsAll(items);
      case "issuperset" -> items.containsAll(other(args.getFirst(), name, at).items);
      case "isdisjoint" -> Collections.disjoint(items, other(args.getFirst(), name, at).items);
      case "union", "intersection", "difference", "symmetric_difference" -> {
        var copy = copyOf(this, name, at);
        copy.combineAll(name, args, at);
        yield copy;
      }
      default -> mutate(name, args, at);
    };
  }

  private Object mutate(String name, List<Object> args, Node at) {
    var state = StarLanguage.MODULES.get(at);
    state.checkMutable(this, at);
    Object result = NONE;
    switch (name) {
      case "clear" -> elements.clear();
      case "add" -> add(args.getFirst(), at);
      case "remove", "discard" -> {
        Object element = Values.key(args.getFirst(), at, true);
        if (elements.remove(element) == null && name.equals("remove"))
          throw new StarException(
              "element " + StringMethods.text(element, true, at) + " not found in set", at);
      }
      case "pop" -> {
        if (elements.isEmpty()) throw new StarException("set is empty", at);
        result = items.iterator().next();
        elements.remove(result);
      }
      default -> combineAll(name, args, at);
    }
    state.syncMutation(this, at);
    return result;
  }

  private void combineAll(String name, List<Object> args, Node at) {
    var op =
        switch (name) {
          case "union", "update" -> OperatorTy.BitOr;
          case "intersection", "intersection_update" -> OperatorTy.BitAnd;
          case "difference", "difference_update" -> OperatorTy.Sub;
          case "symmetric_difference", "symmetric_difference_update" -> OperatorTy.BitXor;
          default -> throw new StarException("unknown set method " + name, at);
        };
    for (Object arg : args) combine(op, other(arg, name, at), at);
  }
}
