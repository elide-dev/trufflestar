package dev.trufflestar;

import com.oracle.graal.python.pegparser.sst.ComprehensionTy;
import com.oracle.graal.python.pegparser.sst.ExprTy;
import com.oracle.truffle.api.CompilerDirectives.TruffleBoundary;
import com.oracle.truffle.api.frame.VirtualFrame;
import com.oracle.truffle.api.nodes.ExplodeLoop;
import com.oracle.truffle.api.nodes.Node;
import com.oracle.truffle.api.source.SourceSection;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

final class Comprehensions {
  private Comprehensions() {}

  static Expression lower(Lowering lowering, Targets targets, SourceSection source, ExprTy expr) {
    if (expr instanceof ExprTy.ListComp list) {
      return lower(lowering, targets, source, list.generators, null, list.element, expr);
    }
    if (expr instanceof ExprTy.DictComp dict) {
      return lower(lowering, targets, source, dict.generators, dict.key, dict.value, expr);
    }
    throw lowering.unsupported(expr);
  }

  private static Expression lower(
      Lowering lowering,
      Targets targets,
      SourceSection source,
      ComprehensionTy[] generators,
      ExprTy key,
      ExprTy value,
      ExprTy expr) {
    if (generators == null || generators.length == 0) throw lowering.unsupported(expr);
    var patterns = new ExprTy[generators.length];
    for (int i = 0; i < generators.length; i++) {
      if (generators[i].isAsync) throw lowering.unsupported(expr);
      patterns[i] = generators[i].target;
    }
    // Only the first iterable sees the outer scope. Every target shares the inner scope.
    var first = lowering.expression(generators[0].iter);
    return targets.withTemporaries(
        patterns,
        bindings -> {
          var iterables = new Expression[generators.length];
          var filters = new Expression[generators.length][];
          iterables[0] = first;
          for (int i = 0; i < generators.length; i++) {
            if (i != 0) iterables[i] = lowering.expression(generators[i].iter);
            filters[i] = lowering.expressions(generators[i].ifs);
          }
          Clause next =
              key == null
                  ? new ListElement(source, lowering.expression(value))
                  : new DictEntry(lowering.expression(key), lowering.expression(value));
          for (int i = generators.length - 1; i > 0; i--) {
            next = new Generator(source, iterables[i], bindings[i], filters[i], next);
          }
          var outer = new Generator(source, iterables[0], bindings[0], filters[0], next);
          return new Comprehension(source, outer, key != null);
        });
  }

  private static final class Comprehension extends Expression {
    // Bound speculative storage before the first step check. Large results grow incrementally.
    private static final int MAX_PREALLOCATED = 4096;

    @Child private Generator first;
    private final boolean dictionary;

    Comprehension(SourceSection source, Generator first, boolean dictionary) {
      super(source);
      this.first = first;
      this.dictionary = dictionary;
    }

    @Override
    Object execute(VirtualFrame frame) {
      var state = StarLanguage.MODULES.get(this);
      if (dictionary) {
        var entries = newDict();
        first.run(frame, state, entries);
        return finish(entries);
      }
      Object value = first.iterable.execute(frame);
      if (first.filters.length == 0
          && first.next instanceof ListElement item
          && value instanceof Sequences.Range range
          && range.size() > 0
          && range.size() <= MAX_PREALLOCATED) {
        // Charge and bind before reading even a loop-invariant local. An empty
        // comprehension must not read it and a step failure must take precedence.
        Values.checkSize(range.size(), item);
        bind(frame, state, range, 0);
        var progression = progression(frame, item.element, range);
        if (progression != null) {
          // The only consumer of this temporary is the pure expression represented by
          // the progression. No filter, nested generator or closure can read it. Keep
          // the final binding and every step (including its safepoint and error site).
          int last = range.size() - 1;
          for (int i = 1; i < last; i++) state.step(first);
          if (last > 0) bind(frame, state, range, last);
          return finish(progression);
        }
        var items = new Object[range.size()];
        items[0] = item.element.execute(frame);
        for (int i = 1; i < items.length; i++) {
          bind(frame, state, range, i);
          items[i] = item.element.execute(frame);
        }
        return finish(items);
      }
      var items = newList();
      first.run(frame, state, items, value);
      return Values.list(items);
    }

    private void bind(VirtualFrame frame, Execution state, Sequences.Range range, int i) {
      state.step(first);
      first.target.write(frame, range.element(i));
    }

    private Sequences.Range progression(
        VirtualFrame frame, Expression element, Sequences.Range range) {
      if (!(first.target instanceof Targets.SlotBinding index)) return null;
      if (index.binds(element)) return range;
      if (!(element instanceof Expression.Binary binary)) return null;
      return translate(range, binary.fixedAddend(frame, index));
    }

    @TruffleBoundary
    private static Sequences.Range translate(Sequences.Range range, Object offset) {
      // Leave host operators, floats and arbitrary-precision arithmetic on the normal path.
      if (!(offset instanceof BigInteger n) || n.getClass() != BigInteger.class || n.bitLength() > 31)
        return null;
      long start = range.start() + n.longValue();
      long stop = range.stop() + n.longValue();
      if (start != (int) start || stop != (int) stop) return null;
      return new Sequences.Range((int) start, (int) stop, range.step(), range.size());
    }

    @TruffleBoundary
    private static List<Object> finish(Sequences.Range progression) {
      // Only the backing storage is lazy. Writes replace it on the same guest list.
      return new Values.GuestList(progression.elements());
    }

    @TruffleBoundary
    private static Map<Object, Object> newDict() {
      return Numbers.newDict();
    }

    @TruffleBoundary
    private static List<Object> newList() {
      return new ArrayList<>();
    }

    @TruffleBoundary
    private static List<Object> finish(Object[] items) {
      return Values.list(Arrays.asList(items));
    }

    @TruffleBoundary
    private static Map<Object, Object> finish(Map<Object, Object> entries) {
      return new Values.GuestDict(entries);
    }
  }

  private abstract static class Clause extends Node {
    abstract void run(VirtualFrame frame, Execution state, Object result);
  }

  private static final class Generator extends Clause {
    private final SourceSection source;
    @Child private Expression iterable;
    @Child private Targets.Binding target;
    @Children private final Expression[] filters;
    @Child private Clause next;

    Generator(
        SourceSection source,
        Expression iterable,
        Targets.Binding target,
        Expression[] filters,
        Clause next) {
      this.source = source;
      this.iterable = iterable;
      this.target = target;
      this.filters = filters;
      this.next = next;
    }

    @Override
    public SourceSection getSourceSection() {
      return source;
    }

    @ExplodeLoop
    private boolean matches(VirtualFrame frame) {
      for (var filter : filters) if (!Values.truth(filter.execute(frame))) return false;
      return true;
    }

    @Override
    void run(VirtualFrame frame, Execution state, Object result) {
      run(frame, state, result, iterable.execute(frame));
    }

    private void run(VirtualFrame frame, Execution state, Object result, Object value) {
      // Ranges are immutable. Avoid materializing the whole input before the first
      // step check, especially for large, filtered or interrupted comprehensions.
      if (value instanceof Sequences.Range range) {
        for (int i = 0; i < range.size(); i++) {
          state.step(this);
          emit(frame, state, result, range.element(i));
        }
        return;
      }
      Object[] items = items(value);
      boolean outermost = state.enterIteration(value);
      try {
        for (Object item : items) {
          state.step(this);
          emit(frame, state, result, item);
        }
      } finally {
        if (outermost) state.leaveIteration(value);
      }
    }

    private void emit(VirtualFrame frame, Execution state, Object result, Object item) {
      target.write(frame, item);
      if (matches(frame)) next.run(frame, state, result);
    }

    @TruffleBoundary(transferToInterpreterOnException = false)
    private Object[] items(Object value) {
      var items = Values.iterableOrNull(value);
      if (items == null) {
        throw new StarException("type '" + Values.type(value) + "' is not iterable", iterable);
      }
      return items.toArray();
    }
  }

  private static final class ListElement extends Clause {
    private final SourceSection source;
    @Child private Expression element;

    ListElement(SourceSection source, Expression element) {
      this.source = source;
      this.element = element;
    }

    @Override
    public SourceSection getSourceSection() {
      return source;
    }

    @Override
    void run(VirtualFrame frame, Execution state, Object result) {
      add(result, element.execute(frame));
    }

    @SuppressWarnings("unchecked")
    @TruffleBoundary(transferToInterpreterOnException = false)
    private void add(Object result, Object value) {
      var list = (List<Object>) result;
      Values.checkSize((long) list.size() + 1, this);
      list.add(value);
    }
  }

  private static final class DictEntry extends Clause {
    @Child private Expression key;
    @Child private Expression value;

    DictEntry(Expression key, Expression value) {
      this.key = key;
      this.value = value;
    }

    @Override
    void run(VirtualFrame frame, Execution state, Object result) {
      Object entryKey = checkedKey(key.execute(frame));
      put(result, entryKey, value.execute(frame));
    }

    @TruffleBoundary(transferToInterpreterOnException = false)
    private Object checkedKey(Object entryKey) {
      return Values.key(entryKey, key, true);
    }

    @SuppressWarnings("unchecked")
    @TruffleBoundary(transferToInterpreterOnException = false)
    private void put(Object result, Object entryKey, Object entryValue) {
      var map = (Map<Object, Object>) result;
      map.put(entryKey, entryValue);
      Values.checkSize(map.size(), this);
    }
  }
}
