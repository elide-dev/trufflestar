package dev.trufflestar;

import com.oracle.truffle.api.CompilerDirectives.CompilationFinal;
import com.oracle.truffle.api.CompilerDirectives.TruffleBoundary;
import com.oracle.truffle.api.RootCallTarget;
import com.oracle.truffle.api.frame.FrameDescriptor;
import com.oracle.truffle.api.frame.MaterializedFrame;
import com.oracle.truffle.api.frame.VirtualFrame;
import com.oracle.truffle.api.instrumentation.GenerateWrapper;
import com.oracle.truffle.api.instrumentation.InstrumentableNode;
import com.oracle.truffle.api.instrumentation.ProbeNode;
import com.oracle.truffle.api.instrumentation.StandardTags;
import com.oracle.truffle.api.instrumentation.Tag;
import com.oracle.truffle.api.nodes.ControlFlowException;
import com.oracle.truffle.api.nodes.ExplodeLoop;
import com.oracle.truffle.api.nodes.Node;
import com.oracle.truffle.api.nodes.RootNode;
import com.oracle.truffle.api.source.SourceSection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@GenerateWrapper
abstract class Statement extends Node implements InstrumentableNode {
  private final SourceSection source;

  Statement(SourceSection source) {
    this.source = source;
  }

  @Override
  public final SourceSection getSourceSection() {
    return source;
  }

  @Override
  public final boolean isInstrumentable() {
    return true;
  }

  @Override
  public final boolean hasTag(Class<? extends Tag> tag) {
    return tag == StandardTags.StatementTag.class;
  }

  @Override
  public final WrapperNode createWrapper(ProbeNode probe) {
    return new StatementWrapper(source, this, probe);
  }

  abstract void execute(VirtualFrame frame, Execution state);

  static final class Block extends Node {
    @Children private final Statement[] body;

    Block(Statement[] body) {
      this.body = body;
    }

    void run(VirtualFrame frame, Execution state) {
      run(frame, state, false);
    }

    // Each safepoint must have a constant AST location during partial evaluation.
    @ExplodeLoop
    Object run(VirtualFrame frame, Execution state, boolean functionBody) {
      for (var stmt : body) {
        state.step(stmt);
        // Direct returns need no control-flow exception. Nested returns still
        // unwind to the root, and instrumentation wrappers still see execute().
        if (functionBody && stmt instanceof Return ret) return ret.result.execute(frame);
        stmt.execute(frame, state);
      }
      return Values.NONE;
    }
  }

  static final class FileRoot extends RootNode {
    @Child private Block body;
    private final SourceSection source;
    private final Map<String, Integer> exports;

    FileRoot(
        StarLanguage language,
        SourceSection source,
        FrameDescriptor descriptor,
        Block body,
        Map<String, Integer> exports) {
      super(language, descriptor);
      this.source = source;
      this.body = body;
      this.exports = Map.copyOf(exports);
    }

    @Override
    public String getName() {
      return source.getSource().getName();
    }

    @Override
    public SourceSection getSourceSection() {
      return source;
    }

    @Override
    public Object execute(VirtualFrame frame) {
      var state = StarLanguage.MODULES.get(this);
      state.start(getName(), this);
      try {
        body.run(frame, state);
        if (getName().endsWith(".bzl")) {
          state.publish(getName(), new StarLanguage.Module(exports, frame.materialize()), this);
        }
        return state.results();
      } finally {
        state.finish(getName());
      }
    }
  }

  static final class Assign extends Statement {
    @Child private Targets.Binding target;
    @Child private Expression value;

    Assign(SourceSection source, Targets.Binding target, Expression value) {
      super(source);
      this.target = target;
      this.value = value;
    }

    @Override
    void execute(VirtualFrame frame, Execution state) {
      Object result = value.execute(frame);
      if (target != null) target.write(frame, result);
    }
  }

  static final class Load extends Statement {
    private final String label;

    @CompilationFinal(dimensions = 1)
    private final String[] symbols;

    @CompilationFinal(dimensions = 1)
    private final int[] slots;

    Load(SourceSection source, String label, Map<Integer, String> imports) {
      super(source);
      this.label = label;
      symbols = imports.values().toArray(String[]::new);
      slots = imports.keySet().stream().mapToInt(Integer::intValue).toArray();
    }

    @Override
    @ExplodeLoop
    void execute(VirtualFrame frame, Execution state) {
      // Keep the caller's frame virtual across the host import boundary.
      Object[] values = state.load(this, label, symbols);
      for (int i = 0; i < slots.length; i++) frame.setObject(slots[i], values[i]);
    }
  }

  static final class Branch extends Statement {
    @Child private Expression test;
    @Child private Block yes;
    @Child private Block no;

    Branch(SourceSection source, Expression test, Block yes, Block no) {
      super(source);
      this.test = test;
      this.yes = yes;
      this.no = no;
    }

    @Override
    void execute(VirtualFrame frame, Execution state) {
      // Keep each block constant when compiling its safepoints.
      if (Values.truth(test.execute(frame))) yes.run(frame, state);
      else no.run(frame, state);
    }
  }

  static final class Loop extends Statement {
    @Child private Targets.Binding target;
    @Child private Expression iterable;
    @Child private Block body;

    Loop(SourceSection source, Targets.Binding target, Expression iterable, Block body) {
      super(source);
      this.target = target;
      this.iterable = iterable;
      this.body = body;
    }

    @Override
    void execute(VirtualFrame frame, Execution state) {
      Object value = iterable.execute(frame);
      // An immutable range needs neither a snapshot nor a mutation guard. Charge each
      // iteration before boxing its index, including when the body exits early.
      if (value instanceof Sequences.Range range) {
        for (int i = 0; i < range.size(); i++) {
          state.step(this);
          if (runBody(frame, state, range.element(i))) break;
        }
        return;
      }
      Object[] items = Values.iterationItems(value, this);
      boolean outermost = state.enterIteration(value);
      try {
        for (Object item : items) {
          state.step(this);
          if (runBody(frame, state, item)) break;
        }
      } finally {
        if (outermost) state.leaveIteration(value);
      }
    }

    private boolean runBody(VirtualFrame frame, Execution state, Object item) {
      target.write(frame, item);
      try {
        body.run(frame, state);
      } catch (LoopControl flow) {
        return flow.stop;
      }
      return false;
    }
  }

  private static final class LoopControl extends ControlFlowException {
    final boolean stop;

    LoopControl(boolean stop) {
      this.stop = stop;
    }
  }

  static final class Jump extends Statement {
    private final boolean stop;

    Jump(SourceSection source, boolean stop) {
      super(source);
      this.stop = stop;
    }

    @Override
    void execute(VirtualFrame frame, Execution state) {
      throw new LoopControl(stop);
    }
  }

  private static final class Returned extends ControlFlowException {
    final Object value;

    Returned(Object value) {
      this.value = value;
    }
  }

  static final class Return extends Statement {
    @Child private Expression result;

    Return(SourceSection source, Expression result) {
      super(source);
      this.result = result;
    }

    @Override
    void execute(VirtualFrame frame, Execution state) {
      throw new Returned(result.execute(frame));
    }
  }

  /** Parameters occupy the first frame slots, followed by optional *args and **kwargs. */
  record Signature(String name, List<String> params, int positional, boolean star, boolean kwargs) {
    boolean acceptsExactPositional(int count) {
      return count == positional && count == params.size() && !star && !kwargs;
    }

    @TruffleBoundary(transferToInterpreterOnException = false)
    Object[] bind(List<Object> args, Map<String, Object> keywords, Object[] defaults, Node site) {
      if (args.size() > positional && !star)
        throw new StarException(name + ": too many arguments", site);
      // Use the same flat argument layout as the exact positional call path.
      Object[] slots = new Object[1 + params.size() + (star ? 1 : 0) + (kwargs ? 1 : 0)];
      int count = Math.min(args.size(), positional);
      System.arraycopy(defaults, count, slots, count + 1, defaults.length - count);
      for (int i = 0; i < count; i++) slots[i + 1] = args.get(i);
      var extras = new LinkedHashMap<String, Object>();
      for (var entry : keywords.entrySet()) {
        int index = params.indexOf(entry.getKey());
        if (index < 0 && kwargs) extras.put(entry.getKey(), entry.getValue());
        else if (index < 0 || index < count)
          throw new StarException(name + ": invalid argument " + entry.getKey(), site);
        else slots[index + 1] = entry.getValue();
      }
      for (int i = 0; i < params.size(); i++) {
        if (slots[i + 1] == null)
          throw new StarException(name + ": missing argument " + params.get(i), site);
      }
      if (star) slots[params.size() + 1] = Values.tuple(args.subList(count, args.size()), site);
      if (kwargs) slots[slots.length - 1] = Collections.unmodifiableMap(extras);
      return slots;
    }
  }

  // A closure owns its defaults. Distinct closures must never compare array contents.
  @SuppressWarnings("ArrayRecordComponent")
  record Function(
      Signature signature, RootCallTarget target, MaterializedFrame enclosing, Object[] defaults) {}

  static final class Closure extends Expression {
    private final RootCallTarget target;
    private final Signature signature;
    @Children private final Expression[] defaults;

    Closure(
        SourceSection source, RootCallTarget target, Signature signature, Expression[] defaults) {
      super(source);
      this.target = target;
      this.signature = signature;
      this.defaults = defaults;
    }

    @Override
    @ExplodeLoop
    Object execute(VirtualFrame frame) {
      var values = new Object[defaults.length];
      for (int i = 0; i < defaults.length; i++) {
        if (defaults[i] != null) values[i] = defaults[i].execute(frame);
      }
      return new Function(signature, target, frame.materialize(), values);
    }
  }

  static final class FunctionRoot extends RootNode {
    private final String name;
    private final SourceSection source;
    @Child private Block body;

    FunctionRoot(
        StarLanguage language,
        SourceSection source,
        FrameDescriptor descriptor,
        String name,
        Block body) {
      super(language, descriptor);
      this.source = source;
      this.name = name;
      this.body = body;
    }

    @Override
    public String getName() {
      return name;
    }

    @Override
    public SourceSection getSourceSection() {
      return source;
    }

    @Override
    public Object execute(VirtualFrame frame) {
      // Argument zero is the lexically enclosing frame. The rest are bound parameters.
      var slots = frame.getArguments();
      for (int i = 1; i < slots.length; i++) frame.setObject(i - 1, slots[i]);
      try {
        return body.run(frame, StarLanguage.MODULES.get(this), true);
      } catch (Returned result) {
        return result.value;
      }
    }
  }
}
