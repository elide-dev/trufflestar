package dev.trufflestar;

import static dev.trufflestar.Values.checkSize;

import com.oracle.truffle.api.nodes.Node;
import dev.trufflestar.StarlarkEngine.Tuple;
import java.util.ArrayDeque;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/** Values for standalone evaluation. Bazel's predeclared constructors own its native values. */
final class Standalone {
  private Standalone() {}

  // Snapshot the field table, preserving the identity of each guest value.
  record Struct(Map<String, Object> fields) {
    Struct {
      fields = Collections.unmodifiableMap(new TreeMap<>(fields));
    }
  }

  /** Keep the transitive graph shared until to_list or rendering requests an enumeration. */
  static final class Depset {
    private static final int MAX_DEPTH = 3500;
    private static final Map<String, Depset> EMPTY =
        Map.of(
            "default", new Depset("default", null, 0, List.of(), List.of()),
            "postorder", new Depset("postorder", null, 0, List.of(), List.of()),
            "preorder", new Depset("preorder", null, 0, List.of(), List.of()),
            "topological", new Depset("topological", null, 0, List.of(), List.of()));

    final String order;
    final List<?> direct;
    final List<Depset> transitive;
    private final String type;
    private final int depth;

    private Depset(String order, String type, int depth, List<?> direct, List<Depset> transitive) {
      this.order = order;
      this.type = type;
      this.depth = depth;
      this.direct = direct;
      this.transitive = transitive;
    }

    boolean isEmpty() {
      return type == null;
    }

    private static List<?> sequence(Object value, String name, Node at) {
      if (value == null || value == Values.NONE) return List.of();
      if (value instanceof List<?> || value instanceof Tuple || value instanceof Sequences.Range)
        return Values.iterable(value, at);
      throw new StarException("depset " + name + " must be a sequence or None", at);
    }

    private static String checkType(String previous, String next, Node at) {
      if (previous != null && !previous.equals(next))
        throw new StarException(
            "cannot add an item of type '" + next + "' to a depset of '" + previous + "'", at);
      return next;
    }

    static Depset create(Object direct, Object orderArg, Object transitive, Node at) {
      String order = orderArg == null ? "default" : StringMethods.string(orderArg, at);
      if (!EMPTY.containsKey(order)) throw new StarException("invalid depset order: " + order, at);
      String type = null;
      int count = 0;
      var items = Numbers.newDict();
      for (Object item : sequence(direct, "direct", at)) {
        Builtins.poll(++count, at);
        type = checkType(type, Values.type(item), at);
        items.put(Values.key(item, at), Values.NONE);
      }
      var children = new LinkedHashSet<Depset>();
      int depth = items.size() > 1 ? 2 : 1;
      for (Object part : sequence(transitive, "transitive", at)) {
        Builtins.poll(++count, at);
        if (!(part instanceof Depset child))
          throw new StarException("transitive elements must be depsets", at);
        if (child.isEmpty()) continue;
        type = checkType(type, child.type, at);
        if (!order.equals("default")
            && !child.order.equals("default")
            && !order.equals(child.order))
          throw new StarException(
              "Order '" + order + "' is incompatible with order '" + child.order + "'", at);
        // Bazel's topological builder deduplicates right-to-left. Retain the
        // final position of a repeated child so [a, b, a] enumerates as b, a.
        if (order.equals("topological")) children.addLast(child);
        else children.add(child);
        depth = Math.max(depth, child.depth + 1);
      }
      if (type == null) return EMPTY.get(order);
      if (children.size() == 1 && children.getFirst().order.equals(order)) {
        Depset child = children.getFirst();
        if (items.isEmpty()
            || (items.size() == 1
                && child.depth == 1
                && items.containsKey(child.direct.getFirst()))) return child;
      }
      if (depth > MAX_DEPTH)
        throw new StarException("depset depth " + depth + " exceeds limit (" + MAX_DEPTH + ")", at);
      return new Depset(order, type, depth, List.copyOf(items.keySet()), List.copyOf(children));
    }

    List<?> flatten(Node at) {
      var seen = Collections.newSetFromMap(new IdentityHashMap<Depset, Boolean>());
      var items = Numbers.newDict();
      var pending = new ArrayDeque<Object>();
      pending.push(this);
      long work = 0;
      int count = 0;
      while (!pending.isEmpty()) {
        Builtins.poll(++count, at);
        Object next = pending.pop();
        if (next instanceof Depset node) {
          if (!seen.add(node)) continue;
          work += (long) node.direct.size() + node.transitive.size();
          checkSize(work, at);
          // Topological order reverses a right-to-left postorder traversal, so parents
          // precede all their children even when two paths share the same descendant.
          boolean reverse = node.order.equals("topological");
          boolean pre = node.order.equals("preorder");
          if (!pre) pending.push(reverse ? node.direct.reversed() : node.direct);
          for (Depset child : reverse ? node.transitive : node.transitive.reversed())
            pending.push(child);
          if (pre) pending.push(node.direct);
        } else {
          for (Object item : (List<?>) next) {
            Builtins.poll(++count, at);
            items.put(item, Values.NONE);
          }
        }
      }
      var result = List.copyOf(items.keySet());
      return order.equals("topological") ? result.reversed() : result;
    }
  }
}
