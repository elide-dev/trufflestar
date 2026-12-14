package net.starlark.java.eval;

import com.oracle.truffle.api.CompilerDirectives.TruffleBoundary;
import com.oracle.truffle.api.frame.VirtualFrame;
import com.oracle.truffle.api.nodes.ControlFlowException;
import com.oracle.truffle.api.nodes.ExplodeLoop;
import com.oracle.truffle.api.nodes.Node;
import dev.trufflestar.ResolvedProgram;
import java.util.ArrayList;
import java.util.List;
import net.starlark.java.eval.StarlarkThread.Frame;
import net.starlark.java.syntax.*;

/**
 * TruffleStar backend for Bazel-resolved programs. Keep Bazel's real function objects, argument
 * binder, cells and module slots. A target owns syntax only. Every invocation receives the current
 * Bazel frame, even when a frozen rule implementation runs in a different Skyframe evaluation.
 */
final class TruffleEvaluator extends ResolvedProgram {
  private static final Cache<Resolver.Function> TARGETS = new Cache<>(512, TruffleEvaluator::new);

  static boolean selected(StarlarkFunction fn) {
    String file = fn.getLocation().file();
    boolean workspace = Boolean.getBoolean("trufflestar.workspace");
    if (file.endsWith(".bzl")) return workspace || Boolean.getBoolean("trufflestar.bzl");
    if (!workspace) return false;
    String base = file.substring(file.lastIndexOf('/') + 1);
    return base.equals("BUILD") || base.equals("BUILD.bazel") || base.equals("MODULE.bazel");
  }

  static Object execute(Frame fr, Resolver.Function fn) throws EvalException, InterruptedException {
    try {
      return TARGETS.target(fn).call(fr);
    } catch (Failure failure) {
      if (failure.error instanceof InterruptedException interrupted) throw interrupted;
      throw (EvalException) failure.error;
    }
  }

  private static final class Failure extends ControlFlowException {
    private final Exception error;

    Failure(Exception error) {
      this.error = error;
    }
  }

  @Child private Block body;

  private TruffleEvaluator(Resolver.Function fn) {
    super("TruffleStar " + fn.getLocation().file() + "%" + fn.getName());
    body = new Block(fn.getBody(), fn.isToplevel());
  }

  @TruffleBoundary
  private void trace() {
    if (Boolean.getBoolean("trufflestar.trace")) System.err.println(getName());
  }

  @Override
  public String toString() {
    return getName();
  }

  @Override
  public Object execute(VirtualFrame frame) {
    Frame fr = (Frame) frame.getArguments()[0];
    trace();
    try {
      body.run(fr);
      return fr.result;
    } catch (EvalException | InterruptedException ex) {
      throw new Failure(ex);
    }
  }

  @TruffleBoundary
  private static boolean truth(Object value) {
    return Starlark.truth(value);
  }

  private static final class Block extends Node {
    @Children private final Step[] steps;
    private final boolean exports;

    Block(List<Statement> body, boolean exports) {
      this.exports = exports;
      steps = new Step[body.size()];
      for (int i = 0; i < steps.length; i++) steps[i] = new Step(body.get(i));
    }

    @TruffleBoundary
    private static void export(Frame fr, Statement statement)
        throws EvalException, InterruptedException {
      Eval.postAssign(fr, statement, true, false);
    }

    @ExplodeLoop
    TokenKind run(Frame fr) throws EvalException, InterruptedException {
      for (Step step : steps) {
        TokenKind flow = step.run(fr);
        if (flow != TokenKind.PASS) return flow;
        if (exports) export(fr, step.statement);
      }
      return TokenKind.PASS;
    }
  }

  private static final class Step extends Node {
    final Statement statement;
    @Child private Expr value;
    @Child private Block first;
    @Child private Block second;

    Step(Statement statement) {
      this.statement = statement;
      if (statement instanceof IfStatement branch) {
        value = new Expr(branch.getCondition());
        first = new Block(branch.getThenBlock(), false);
        if (branch.getElseBlock() != null) second = new Block(branch.getElseBlock(), false);
      } else if (statement instanceof ForStatement loop) {
        value = new Expr(loop.getCollection());
        first = new Block(loop.getBody(), false);
      } else if (statement instanceof AssignmentStatement assign && !assign.isAugmented()) {
        value = new Expr(assign.getRHS());
      } else if (statement instanceof ExpressionStatement expr) {
        value = new Expr(expr.getExpression());
      } else if (statement instanceof ReturnStatement ret && ret.getResult() != null) {
        value = new Expr(ret.getResult());
      }
    }

    @TruffleBoundary
    private void before(Frame fr) throws EvalException, InterruptedException {
      Eval.beforeStatement(fr, statement);
    }

    @TruffleBoundary
    private TokenKind primitive(Frame fr) throws EvalException, InterruptedException {
      return Eval.exec(fr, statement);
    }

    TokenKind run(Frame fr) throws EvalException, InterruptedException {
      // Def/load, augmented assignment, bare return and flow use Bazel's primitive operations.
      if (value == null) return primitive(fr);
      before(fr);
      if (statement instanceof IfStatement) {
        Block chosen = truth(value.run(fr)) ? first : second;
        return chosen == null ? TokenKind.PASS : chosen.run(fr);
      }
      if (statement instanceof ForStatement || statement instanceof AssignmentStatement)
        return write(fr);
      if (statement instanceof ReturnStatement) {
        fr.result = value.run(fr);
        return TokenKind.RETURN;
      }
      value.run(fr);
      return TokenKind.PASS;
    }

    @TruffleBoundary
    private TokenKind write(Frame fr) throws EvalException, InterruptedException {
      if (statement instanceof ForStatement loop) {
        Object collection = value.run(fr);
        Iterable<?> iterable;
        try {
          iterable = Starlark.toIterable(collection);
        } catch (EvalException e) {
          fr.setErrorLocation(loop.getCollection().getStartLocation());
          throw e;
        }
        EvalUtils.addIterator(iterable);
        try {
          for (Object item : iterable) {
            Eval.assign(fr, loop.getVars(), item);
            TokenKind flow = first.run(fr);
            if (flow == TokenKind.RETURN) return flow;
            if (flow == TokenKind.BREAK) break;
            fr.thread.checkInterrupt();
          }
        } catch (EvalException e) {
          fr.setErrorLocation(loop.getStartLocation());
          throw e;
        } finally {
          EvalUtils.removeIterator(iterable);
        }
      } else if (statement instanceof AssignmentStatement assign) {
        try {
          Eval.assign(fr, assign.getLHS(), value.run(fr));
        } catch (EvalException e) {
          fr.setErrorLocation(assign.getOperatorLocation());
          throw e;
        }
      }
      return TokenKind.PASS;
    }
  }

  private static final class Expr extends Node {
    private final Expression syntax;
    @Children private final Expr[] inputs;

    Expr(Expression syntax) {
      this.syntax = syntax;
      var children = new ArrayList<Expression>();
      if (syntax instanceof CallExpression call) {
        children.add(call.getFunction());
        for (Argument arg : call.getArguments()) children.add(arg.getValue());
      } else if (syntax instanceof BinaryOperatorExpression op) {
        children.add(op.getX());
        children.add(op.getY());
      } else if (syntax instanceof UnaryOperatorExpression op) {
        children.add(op.getX());
      } else if (syntax instanceof ConditionalExpression cond) {
        children.add(cond.getCondition());
        children.add(cond.getThenCase());
        children.add(cond.getElseCase());
      } else if (syntax instanceof DotExpression dot) {
        children.add(dot.getObject());
      } else if (syntax instanceof IndexExpression index) {
        children.add(index.getObject());
        children.add(index.getKey());
      } else if (syntax instanceof CastExpression cast) {
        children.add(cast.getValue());
      } else if (syntax instanceof SliceExpression slice) {
        children.add(slice.getObject());
        children.add(slice.getStart());
        children.add(slice.getStop());
        children.add(slice.getStep());
      } else if (syntax instanceof Comprehension comp) {
        for (var clause : comp.getClauses()) {
          children.add(
              clause instanceof Comprehension.For loop
                  ? loop.getIterable()
                  : ((Comprehension.If) clause).getCondition());
        }
        if (comp.getBody() instanceof DictExpression.Entry entry) {
          children.add(entry.getKey());
          children.add(entry.getValue());
        } else {
          children.add((Expression) comp.getBody());
        }
      } else if (syntax instanceof ListExpression list) {
        children.addAll(list.getElements());
      } else if (syntax instanceof DictExpression dict) {
        for (DictExpression.Entry e : dict.getEntries()) {
          children.add(e.getKey());
          children.add(e.getValue());
        }
      }
      inputs = new Expr[children.size()];
      for (int i = 0; i < inputs.length; i++)
        if (children.get(i) != null) inputs[i] = new Expr(children.get(i));
    }

    private Object bound(Frame fr, int index) throws EvalException, InterruptedException {
      return inputs[index] == null ? Starlark.NONE : inputs[index].run(fr);
    }

    private void collect(
        Frame fr,
        Comprehension comp,
        int index,
        Dict<Object, Object> dict,
        StarlarkList<Object> list)
        throws EvalException, InterruptedException {
      fr.thread.checkInterrupt();
      if (index == comp.getClauses().size()) {
        Object keyOrItem = inputs[index].run(fr);
        if (dict == null) {
          list.addElement(keyOrItem);
        } else {
          try {
            Starlark.checkHashable(keyOrItem);
            dict.putEntry(keyOrItem, inputs[index + 1].run(fr));
          } catch (EvalException e) {
            fr.setErrorLocation(((DictExpression.Entry) comp.getBody()).getColonLocation());
            throw e;
          }
        }
        return;
      }
      var clause = comp.getClauses().get(index);
      Object value = inputs[index].run(fr);
      if (clause instanceof Comprehension.For loop) {
        Iterable<?> items;
        try {
          items = Starlark.toIterable(value);
        } catch (EvalException e) {
          fr.setErrorLocation(loop.getIterable().getStartLocation());
          throw e;
        }
        EvalUtils.addIterator(items);
        try {
          for (Object item : items) {
            Eval.assign(fr, loop.getVars(), item);
            collect(fr, comp, index + 1, dict, list);
          }
        } catch (EvalException e) {
          fr.setErrorLocation(loop.getStartLocation());
          throw e;
        } finally {
          EvalUtils.removeIterator(items);
        }
      } else if (Starlark.truth(value)) {
        collect(fr, comp, index + 1, dict, list);
      }
    }

    // Keep Bazel diagnostics, reflection and callback dispatch out of partial evaluation.
    @TruffleBoundary
    private Object atomic(Frame fr) throws EvalException, InterruptedException {
      return Eval.eval(fr, syntax);
    }

    @TruffleBoundary
    private static Object binary(TokenKind op, Object left, Object right, StarlarkThread thread)
        throws EvalException {
      return EvalUtils.binaryOp(op, left, right, thread);
    }

    @TruffleBoundary
    private Object invoke(Frame fr, CallExpression call, Object fn)
        throws EvalException, InterruptedException {
      return Eval.invoke(fr, call, fn, i -> inputs[i + 1].run(fr));
    }

    Object run(Frame fr) throws EvalException, InterruptedException {
      // Atomic reads, empty literals and lambda creation share Bazel's semantics.
      if (inputs.length == 0) return atomic(fr);
      count(fr);
      if (syntax instanceof BinaryOperatorExpression || syntax instanceof ConditionalExpression) {
        Object left = inputs[0].run(fr);
        if (syntax instanceof ConditionalExpression) return inputs[truth(left) ? 1 : 2].run(fr);
        if (syntax instanceof BinaryOperatorExpression op) {
          if (op.getOperator() == TokenKind.AND) return truth(left) ? inputs[1].run(fr) : left;
          if (op.getOperator() == TokenKind.OR) return truth(left) ? left : inputs[1].run(fr);
          Object right = inputs[1].run(fr);
          try {
            return binary(op.getOperator(), left, right, fr.thread);
          } catch (EvalException e) {
            operatorError(fr, op);
            throw e;
          }
        }
      }
      return composite(fr);
    }

    @TruffleBoundary
    private static void operatorError(Frame fr, BinaryOperatorExpression op) {
      fr.setErrorLocation(op.getOperatorLocation());
    }

    @TruffleBoundary
    private static void count(Frame fr) throws EvalException {
      if (++fr.thread.steps >= fr.thread.stepLimit)
        throw new EvalException("Starlark computation cancelled: too many steps");
    }

    @TruffleBoundary
    private Object composite(Frame fr) throws EvalException, InterruptedException {
      if (syntax instanceof Comprehension comp) {
        Dict<Object, Object> dict = comp.isDict() ? Dict.of(fr.thread.mutability()) : null;
        StarlarkList<Object> list =
            comp.isDict() ? null : StarlarkList.newList(fr.thread.mutability());
        collect(fr, comp, 0, dict, list);
        return comp.isDict() ? dict : list;
      }
      if (syntax instanceof SliceExpression slice) {
        Object object = inputs[0].run(fr);
        Object start = bound(fr, 1);
        Object stop = bound(fr, 2);
        Object step = bound(fr, 3);
        try {
          return Starlark.slice(fr.thread.mutability(), object, start, stop, step);
        } catch (EvalException e) {
          fr.setErrorLocation(slice.getLbracketLocation());
          throw e;
        }
      }
      if (syntax instanceof CastExpression) return inputs[0].run(fr);
      if (syntax instanceof CallExpression call) {
        fr.thread.checkInterrupt();
        Object fn = inputs[0].run(fr);
        return invoke(fr, call, fn);
      }
      if (syntax instanceof ListExpression list) {
        Object[] items = new Object[inputs.length];
        for (int i = 0; i < items.length; i++) items[i] = inputs[i].run(fr);
        return list.isTuple()
            ? Tuple.wrap(items)
            : StarlarkList.wrap(fr.thread.mutability(), items);
      }
      if (syntax instanceof DictExpression dict) {
        Dict<Object, Object> result = Dict.of(fr.thread.mutability());
        for (int i = 0; i < inputs.length; i += 2) {
          Object key = inputs[i].run(fr);
          Object val = inputs[i + 1].run(fr);
          try {
            result.putEntry(key, val);
            if (result.size() == i / 2)
              throw Starlark.errorf(
                  "dictionary expression has duplicate key: %s", Starlark.repr(key));
          } catch (EvalException e) {
            fr.setErrorLocation(dict.getEntries().get(i / 2).getColonLocation());
            throw e;
          }
        }
        return result;
      }
      Object left = inputs[0].run(fr);
      if (syntax instanceof IndexExpression index) {
        Object key = inputs[1].run(fr);
        try {
          return EvalUtils.index(fr.thread, left, key);
        } catch (EvalException e) {
          fr.setErrorLocation(index.getLbracketLocation());
          throw e;
        }
      }
      if (syntax instanceof DotExpression dot) {
        try {
          return Starlark.getattr(
              fr.thread.mutability(),
              fr.thread.getSemantics(),
              left,
              dot.getField().getName(),
              null);
        } catch (EvalException e) {
          fr.setErrorLocation(dot.getDotLocation());
          throw e;
        }
      }
      try {
        return EvalUtils.unaryOp(((UnaryOperatorExpression) syntax).getOperator(), left);
      } catch (EvalException e) {
        fr.setErrorLocation(syntax.getStartLocation());
        throw e;
      }
    }
  }
}
