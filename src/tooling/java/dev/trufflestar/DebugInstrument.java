package dev.trufflestar;

import com.oracle.truffle.api.RootCallTarget;
import com.oracle.truffle.api.Truffle;
import com.oracle.truffle.api.frame.Frame;
import com.oracle.truffle.api.frame.FrameInstance.FrameAccess;
import com.oracle.truffle.api.frame.VirtualFrame;
import com.oracle.truffle.api.instrumentation.EventContext;
import com.oracle.truffle.api.instrumentation.ExecutionEventListener;
import com.oracle.truffle.api.instrumentation.SourceSectionFilter;
import com.oracle.truffle.api.instrumentation.StandardTags.StatementTag;
import com.oracle.truffle.api.instrumentation.TruffleInstrument;
import com.oracle.truffle.api.source.SourceSection;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Observe the same statement wrappers as Polyglot resource limits, including return statements. */
@TruffleInstrument.Registration(
    id = DebugInstrument.ID,
    name = "TruffleStar Debug Adapter",
    services = DebugInstrument.class)
public final class DebugInstrument extends TruffleInstrument {
  static final String ID = "trufflestar-debug";
  private Env env;

  @Override
  protected void onCreate(Env environment) {
    env = environment;
    env.registerService(this);
  }

  void observe(DebugAdapter adapter) {
    var statements = SourceSectionFilter.newBuilder().tagIs(StatementTag.class).build();
    env.getInstrumenter()
        .attachLoadSourceSectionListener(
            statements, e -> adapter.loaded(e.getSourceSection()), true);
    env.getInstrumenter()
        .attachExecutionEventListener(
            statements,
            new ExecutionEventListener() {
              @Override
              public void onEnter(EventContext context, VirtualFrame frame) {
                if (!adapter.before(context.getInstrumentedSourceSection())) {
                  env.getEnteredContext()
                      .closeCancelled(context.getInstrumentedNode(), "Debugger disconnected");
                }
              }

              @Override
              public void onReturnValue(EventContext context, VirtualFrame frame, Object value) {}

              @Override
              public void onReturnExceptional(
                  EventContext context, VirtualFrame frame, Throwable exception) {}
            });
  }

  static int depth() {
    int[] depth = {0};
    Truffle.getRuntime()
        .iterateFrames(frame -> {
          if (frame.getCallTarget() instanceof RootCallTarget target
              && (target.getRootNode() instanceof Statement.FunctionRoot
                  || target.getRootNode() instanceof Statement.FileRoot)) depth[0]++;
          return null;
        });
    return depth[0];
  }

  record Snapshot(String name, SourceSection location, List<Map<String, Object>> locals) {}

  // Only copy display data while the guest thread owns the frame. Never retain a FrameInstance
  // or query a live guest value on the protocol thread.
  static List<Snapshot> snapshot(SourceSection current) {
    var stack = new ArrayList<Snapshot>();
    Truffle.getRuntime()
        .iterateFrames(instance -> {
          if (!(instance.getCallTarget() instanceof RootCallTarget target)) return null;
          var root = target.getRootNode();
          if (!(root instanceof Statement.FunctionRoot || root instanceof Statement.FileRoot))
            return null;
          var call = instance.getCallNode();
          SourceSection where =
              stack.isEmpty()
                  ? current
                  : call == null ? null : call.getEncapsulatingSourceSection();
          if (where == null) where = root.getSourceSection();
          stack.add(
              new Snapshot(
                  root.getName(), where, locals(instance.getFrame(FrameAccess.READ_ONLY))));
          return null;
        });
    return stack;
  }

  private static List<Map<String, Object>> locals(Frame frame) {
    var result = new ArrayList<Map<String, Object>>();
    var descriptor = frame.getFrameDescriptor();
    for (int i = 0; i < descriptor.getNumberOfSlots(); i++) {
      if (!(descriptor.getSlotName(i) instanceof String name)) continue;
      var value = frame.getValue(i);
      if (value == null) continue;
      result.add(
          Map.of(
              "name",
              name,
              "type",
              Values.type(value),
              "value",
              display(value),
              "variablesReference",
              0));
    }
    return result;
  }

  // Keep inspection bounded even for a very large integer, a shared collection or a cycle.
  private static String display(Object value) {
    if (value == Values.NONE) return "None";
    return switch (value) {
      case String s ->
          StringMethods.text(s.length() <= 256 ? s : s.substring(0, 256) + "…", true, null);
      case BigInteger n ->
          n.bitLength() > 1024 ? "<int, " + n.bitLength() + " bits>" : n.toString();
      case Boolean b -> b ? "True" : "False";
      case Double n -> n.toString();
      case Sequences.Range r -> r.toString();
      case List<?> list -> "list(" + list.size() + ")";
      case SetValue set -> "set(" + set.items().size() + ")";
      case Standalone.Struct struct -> "struct(" + struct.fields().size() + ")";
      // Shared dependency graphs can be large. Inspect the root without flattening it.
      case Standalone.Depset depset ->
          "depset(order="
              + depset.order
              + ", direct="
              + depset.direct.size()
              + ", transitive="
              + depset.transitive.size()
              + ")";
      case Map<?, ?> map -> "dict(" + map.size() + ")";
      case StarlarkEngine.Tuple tuple -> "tuple(" + tuple.items().size() + ")";
      case Statement.Function f -> "<function " + f.signature().name() + ">";
      default -> "<" + Values.type(value) + ">";
    };
  }
}
