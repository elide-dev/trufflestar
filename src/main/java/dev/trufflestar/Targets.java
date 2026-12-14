package dev.trufflestar;

import com.oracle.graal.python.pegparser.sst.ExprTy;
import com.oracle.graal.python.pegparser.sst.SSTNode;
import com.oracle.graal.python.pegparser.sst.StmtTy;
import com.oracle.truffle.api.frame.FrameDescriptor;
import com.oracle.truffle.api.frame.FrameSlotKind;
import com.oracle.truffle.api.frame.VirtualFrame;
import com.oracle.truffle.api.nodes.Node;
import java.util.HashMap;
import java.util.Map;
import java.util.function.Function;

/** Resolve names before lowering their reads and writes to frame slots. */
final class Targets {
  private final Lowering lowering;
  private final boolean allowRebind;
  private final FrameDescriptor.Builder frame = FrameDescriptor.newBuilder();
  private final Map<String, Integer> locals = new HashMap<>();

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

  int declare(String name, SSTNode site) {
    if (name.equals("load") || locals.containsKey(name)) {
      throw lowering.error(site, "cannot rebind " + name);
    }
    int slot = frame.addSlot(FrameSlotKind.Object, name, null);
    locals.put(name, slot);
    return slot;
  }

  void resolve(StmtTy statement) {
    var name = requireName(target(statement));
    if (!allowRebind || !locals.containsKey(name.id)) declare(name.id, name);
  }

  Binding binding(StmtTy statement) {
    return new SlotBinding(locals.get(requireName(target(statement)).id));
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
      case StmtTy.AugAssign assign -> assign.target;
      default -> throw new IllegalArgumentException("statement has no binding target");
    };
  }

  private ExprTy.Name requireName(ExprTy target) {
    if (target instanceof ExprTy.Name name) return name;
    throw lowering.error(target, "expected a single name");
  }

  Expression withTemporary(String name, Function<Binding, Expression> body) {
    int slot = frame.addSlot(FrameSlotKind.Object, name, null);
    Integer outer = locals.put(name, slot);
    try {
      return body.apply(new SlotBinding(slot));
    } finally {
      if (outer == null) locals.remove(name);
      else locals.put(name, outer);
    }
  }

  abstract static class Binding extends Node {
    abstract void write(VirtualFrame frame, Object value);
  }

  private static final class SlotBinding extends Binding {
    private final int slot;

    SlotBinding(int slot) {
      this.slot = slot;
    }

    @Override
    void write(VirtualFrame frame, Object value) {
      frame.setObject(slot, value);
    }
  }
}
