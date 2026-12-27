package dev.trufflestar;

import com.oracle.graal.python.pegparser.sst.ExprTy;
import com.oracle.graal.python.pegparser.sst.OperatorTy;
import com.oracle.graal.python.pegparser.sst.SSTNode;
import com.oracle.graal.python.pegparser.sst.StmtTy;
import com.oracle.truffle.api.CompilerDirectives.CompilationFinal;
import com.oracle.truffle.api.CompilerDirectives.TruffleBoundary;
import com.oracle.truffle.api.frame.FrameDescriptor;
import com.oracle.truffle.api.frame.FrameSlotKind;
import com.oracle.truffle.api.frame.VirtualFrame;
import com.oracle.truffle.api.nodes.ExplodeLoop;
import com.oracle.truffle.api.nodes.Node;
import com.oracle.truffle.api.source.SourceSection;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Function;

/** Resolve names before lowering their reads and writes to frame slots. */
final class Targets {
  private final Lowering lowering;
  private final boolean allowRebind;
  private final FrameDescriptor.Builder frame = FrameDescriptor.newBuilder();
  private final Map<String, Integer> locals = new HashMap<>();
  private final Set<Integer> comprehensionSlots = new HashSet<>();

  Targets(Lowering lowering, boolean allowRebind) {
    this.lowering = lowering;
    this.allowRebind = allowRebind;
  }

  FrameDescriptor descriptor() {
    return frame.build();
  }

  Map<String, Integer> locals() {
    return locals;
  }

  Integer slot(String name) {
    return locals.get(name);
  }

  Expression read(SourceSection source, String name, int slot) {
    if (comprehensionSlots.contains(slot)) return new ComprehensionRead(source, name, slot);
    return new Expression.Read(source, slot, 0);
  }

  int declare(String name, SSTNode site) {
    if (name.equals("load") || locals.containsKey(name)) {
      throw lowering.error(site, "cannot rebind " + name);
    }
    int slot = frame.addSlot(FrameSlotKind.Object, name, null);
    locals.put(name, slot);
    return slot;
  }

  void resolve(StmtTy statement) {
    // Writing a container element does not declare or shadow its receiver.
    if (!(statement instanceof StmtTy.For) && target(statement) instanceof ExprTy.Subscript) return;
    visitNames(
        target(statement),
        name -> {
          if (!allowRebind || !locals.containsKey(name.id)) declare(name.id, name);
        });
  }

  Binding binding(StmtTy statement) {
    ExprTy lhs = target(statement);
    if (!(statement instanceof StmtTy.For) && lhs instanceof ExprTy.Subscript sub) {
      if (sub.slice instanceof ExprTy.Slice) throw lowering.error(sub, "cannot assign a slice");
      return new IndexBinding(
          lowering.at(sub), lowering.expression(sub.value), lowering.expression(sub.slice));
    }
    return binding(lhs);
  }

  private Binding binding(ExprTy target) {
    if (target instanceof ExprTy.Name name) return new SlotBinding(locals.get(name.id));
    var slots = new ArrayList<Integer>();
    var pattern = pattern(target, slots);
    return new SequenceBinding(pattern, slots.stream().mapToInt(Integer::intValue).toArray());
  }

  private Pattern pattern(ExprTy target, List<Integer> slots) {
    if (target instanceof ExprTy.Name name) {
      slots.add(locals.get(name.id));
      return new Pattern(null, null);
    }
    var elements = elements(target);
    var children = new Pattern[elements.length];
    for (int i = 0; i < elements.length; i++) children[i] = pattern(elements[i], slots);
    return new Pattern(lowering.at(target), children);
  }

  private void visitNames(ExprTy target, Consumer<ExprTy.Name> visit) {
    if (target instanceof ExprTy.Name name) visit.accept(name);
    else for (var element : elements(target)) visitNames(element, visit);
  }

  private ExprTy[] elements(ExprTy target) {
    ExprTy[] items;
    if (target instanceof ExprTy.List list) items = list.elements;
    else if (target instanceof ExprTy.Tuple tuple) items = lowering.tupleElements(tuple);
    else throw lowering.error(target, "expected a single name");
    return items == null ? new ExprTy[0] : items;
  }

  private ExprTy target(StmtTy statement) {
    return switch (statement) {
      case StmtTy.Assign assign -> {
        if (assign.targets == null || assign.targets.length != 1) {
          throw lowering.error(assign, "expected one assignment target");
        }
        yield assign.targets[0];
      }
      case StmtTy.For loop -> loop.target;
      case StmtTy.AugAssign assign -> {
        if (!(assign.target instanceof ExprTy.Name || assign.target instanceof ExprTy.Subscript)) {
          throw lowering.error(assign.target, "expected a single name");
        }
        yield assign.target;
      }
      default -> throw new IllegalArgumentException("statement has no binding target");
    };
  }

  Expression withTemporaries(ExprTy[] targets, Function<Binding[], Expression> body) {
    var outer = new HashMap<String, Integer>();
    try {
      for (var target : targets) {
        visitNames(
            target,
            name -> {
              if (!outer.containsKey(name.id)) {
                // Lexical temporaries are out of scope at every statement breakpoint.
                int slot = frame.addSlot(FrameSlotKind.Object, null, null);
                comprehensionSlots.add(slot);
                outer.put(name.id, locals.put(name.id, slot));
              }
            });
      }
      var bindings = new Binding[targets.length];
      for (int i = 0; i < targets.length; i++) bindings[i] = binding(targets[i]);
      return body.apply(bindings);
    } finally {
      outer.forEach((name, slot) -> {
        if (slot == null) locals.remove(name);
        else locals.put(name, slot);
      });
    }
  }

  private static final class ComprehensionRead extends Expression {
    private final String error;
    private final int slot;

    ComprehensionRead(SourceSection source, String name, int slot) {
      super(source);
      error = "local variable '" + name + "' is referenced before assignment.";
      this.slot = slot;
    }

    @Override
    Object execute(VirtualFrame frame) {
      Object value = frame.getValue(slot);
      if (value == null) throw new StarException(error, this);
      return value;
    }
  }

  abstract static class Binding extends Node {
    abstract void write(VirtualFrame frame, Object value);
  }

  // Unlike ordinary assignment the left side of op= is evaluated first. Keep both
  // subexpressions in locals so even a side-effecting receiver or index runs once.
  static final class Augmented extends Statement {
    private final OperatorTy op;
    @Child private Binding target;
    @Child private Expression current;
    @Child private Expression right;

    Augmented(
        SourceSection source, OperatorTy op, Binding target, Expression current, Expression right) {
      super(source);
      this.op = op;
      this.target = target;
      this.current = current;
      this.right = right;
    }

    @Override
    void execute(VirtualFrame frame, Execution state) {
      if (target instanceof IndexBinding sub) {
        Object object = sub.receiver.execute(frame);
        Object key = sub.index.execute(frame);
        Object old = Values.index(object, key, sub);
        sub.set(object, key, combine(old, right.execute(frame)));
      } else {
        target.write(frame, combine(current.execute(frame), right.execute(frame)));
      }
    }

    @TruffleBoundary(transferToInterpreterOnException = false)
    private Object combine(Object left, Object right) {
      if (left instanceof SetValue) return SetValue.binary(op, left, right, true, this);
      if (op == OperatorTy.Add && left instanceof List<?> && right instanceof List<?>) {
        Values.method(left, "extend", List.of(right), Map.of(), this);
        return left;
      }
      if (op == OperatorTy.BitOr && left instanceof Map<?, ?> && right instanceof Map<?, ?>) {
        Values.method(left, "update", List.of(right), Map.of(), this);
        return left;
      }
      return Expression.Binary.apply(op, left, right, this);
    }
  }

  private static final class IndexBinding extends Binding {
    private final SourceSection source;
    @Child private Expression receiver;
    @Child private Expression index;

    IndexBinding(SourceSection source, Expression receiver, Expression index) {
      this.source = source;
      this.receiver = receiver;
      this.index = index;
    }

    @Override
    public SourceSection getSourceSection() {
      return source;
    }

    @Override
    void write(VirtualFrame frame, Object value) {
      // Assign has evaluated the right-hand side. Evaluate receiver and index exactly once.
      set(receiver.execute(frame), index.execute(frame), value);
    }

    @TruffleBoundary(transferToInterpreterOnException = false)
    private void set(Object container, Object key, Object value) {
      Execution state = StarLanguage.MODULES.get(this);
      if (container instanceof Map<?, ?>) {
        state.putDictItem(container, Values.key(key, this, true), value, this);
      } else if (container instanceof List<?> list) {
        if (!(key instanceof java.math.BigInteger))
          throw new StarException("got " + Values.type(key) + " for list index, want int", this);
        int i = StringMethods.intArg(key, "list index", this);
        if (i < 0) i += list.size();
        if (i < 0 || i >= list.size())
          throw new StarException(
              "index out of range (index is "
                  + key
                  + ", but sequence has "
                  + list.size()
                  + " elements)",
              this);
        var copy = new ArrayList<Object>(list);
        copy.set(i, value);
        state.replaceList(container, copy, this);
      } else {
        throw new StarException(
            "can only assign an element in a dictionary or a list, not in a '"
                + Values.type(container)
                + "'",
            this);
      }
    }
  }

  static final class SlotBinding extends Binding {
    private final int slot;

    SlotBinding(int slot) {
      this.slot = slot;
    }

    boolean binds(Expression expression) {
      return expression instanceof ComprehensionRead read && read.slot == slot;
    }

    @Override
    void write(VirtualFrame frame, Object value) {
      frame.setObject(slot, value);
    }
  }

  private static final class SequenceBinding extends Binding {
    @Child private Pattern pattern;

    @CompilationFinal(dimensions = 1)
    private final int[] slots;

    SequenceBinding(Pattern pattern, int[] slots) {
      this.pattern = pattern;
      this.slots = slots;
    }

    @Override
    @ExplodeLoop
    void write(VirtualFrame frame, Object value) {
      // Check every nested pattern before committing any slot writes.
      var values = new Object[slots.length];
      pattern.unpack(value, values, 0);
      for (int i = 0; i < slots.length; i++) frame.setObject(slots[i], values[i]);
    }
  }

  private static final class Pattern extends Node {
    private final SourceSection source;
    @Children private final Pattern[] elements;

    Pattern(SourceSection source, Pattern[] elements) {
      this.source = source;
      this.elements = elements;
    }

    @Override
    public SourceSection getSourceSection() {
      return source;
    }

    @TruffleBoundary(transferToInterpreterOnException = false)
    int unpack(Object value, Object[] values, int offset) {
      if (elements == null) {
        values[offset] = value;
        return offset + 1;
      }
      var items = Values.iterableOrNull(value);
      int want = elements.length;
      if (items == null) {
        throw new StarException(
            "got '"
                + Values.type(value)
                + "' in sequence assignment (want "
                + want
                + "-element sequence)",
            this);
      }
      int got = items.size();
      if (got != want) {
        String mismatch = got < want ? "few" : "many";
        throw new StarException(
            "too " + mismatch + " values to unpack (got " + got + ", want " + want + ")", this);
      }
      for (int i = 0; i < want; i++) offset = elements[i].unpack(items.get(i), values, offset);
      return offset;
    }
  }
}
