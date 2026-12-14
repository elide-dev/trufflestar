package dev.trufflestar;

import com.oracle.graal.python.pegparser.sst.ExprTy;
import com.oracle.truffle.api.frame.VirtualFrame;
import com.oracle.truffle.api.nodes.ExplodeLoop;
import com.oracle.truffle.api.source.SourceSection;
import java.util.ArrayList;

final class Comprehensions {
  private Comprehensions() {}

  static Expression lower(
      Lowering lowering, Targets targets, SourceSection source, ExprTy expr) {
    if (!(expr instanceof ExprTy.ListComp comp)
        || comp.generators == null
        || comp.generators.length != 1) {
      throw lowering.unsupported(expr);
    }
    var generator = comp.generators[0];
    if (generator.isAsync || !(generator.target instanceof ExprTy.Name name)) {
      throw lowering.unsupported(comp);
    }
    // The iterable sees the outer binding, while filters and the element see the new slot.
    var iterable = lowering.expression(generator.iter);
    return targets.withTemporary(
        name.id,
        target -> {
          var filters = lowering.expressions(generator.ifs);
          var element = lowering.expression(comp.element);
          return new ListComprehension(source, iterable, target, element, filters);
        });
  }

  private static final class ListComprehension extends Expression {
    @Child private Expression iterable;
    @Child private Targets.Binding target;
    @Child private Expression element;
    @Children private final Expression[] filters;

    ListComprehension(
        SourceSection source,
        Expression iterable,
        Targets.Binding target,
        Expression element,
        Expression[] filters) {
      super(source);
      this.iterable = iterable;
      this.target = target;
      this.element = element;
      this.filters = filters;
    }

    @ExplodeLoop
    private boolean matches(VirtualFrame frame) {
      for (var filter : filters) if (!Values.truth(filter.execute(frame))) return false;
      return true;
    }

    @Override
    Object execute(VirtualFrame frame) {
      var items = Values.iterationItems(iterable.execute(frame), this);
      var result = new ArrayList<>(items.length);
      var state = StarLanguage.MODULES.get(this);
      for (Object item : items) {
        state.step(this);
        target.write(frame, item);
        if (!matches(frame)) continue;
        result.add(element.execute(frame));
      }
      return Values.list(result);
    }
  }
}
