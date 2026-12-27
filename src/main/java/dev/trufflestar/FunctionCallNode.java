package dev.trufflestar;

import com.oracle.truffle.api.CallTarget;
import com.oracle.truffle.api.dsl.Cached;
import com.oracle.truffle.api.dsl.GenerateInline;
import com.oracle.truffle.api.dsl.Specialization;
import com.oracle.truffle.api.nodes.DirectCallNode;
import com.oracle.truffle.api.nodes.IndirectCallNode;
import com.oracle.truffle.api.nodes.Node;

/** Cache only code. Each invocation supplies the current closure's frame and bound slots. */
@GenerateInline(false)
abstract class FunctionCallNode extends Node {
  abstract Object execute(CallTarget target, Object[] arguments);

  @Specialization(guards = "target == cachedTarget", limit = "3")
  static Object direct(
      CallTarget target,
      Object[] arguments,
      @Cached("target") CallTarget cachedTarget,
      @Cached("create(cachedTarget)") DirectCallNode call) {
    return call.call(arguments);
  }

  @Specialization
  static Object indirect(CallTarget target, Object[] arguments, @Cached IndirectCallNode call) {
    return call.call(target, arguments);
  }
}
