package net.starlark.java.eval;

import com.oracle.truffle.api.CompilerDirectives.TruffleBoundary;
import com.oracle.truffle.api.frame.VirtualFrame;
import com.oracle.truffle.api.nodes.ControlFlowException;
import com.oracle.truffle.api.nodes.ExplodeLoop;
import com.oracle.truffle.api.nodes.Node;
import dev.trufflestar.ResolvedProgram;
import java.math.BigInteger;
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
    // The resolver also produces programs for REPO.bazel, module includes, cquery
    // formatters and synthetic inputs. Their frame contract is the same as a BUILD file's.
    return Boolean.getBoolean("trufflestar.workspace")
        || (Boolean.getBoolean("trufflestar.bzl") && fn.getLocation().file().endsWith(".bzl"));
  }

  static Object execute(Frame fr, Resolver.Function fn) throws EvalException, InterruptedException {
    try {
      // Skyframe owns module resolution. Cold registry walks create hundreds of
      // distinct top levels that would evict reusable rule and macro targets.
      if (fn.isToplevel() && isModuleFile(fn.getLocation().file())) {
        return new TruffleEvaluator(fn).getCallTarget().call(fr);
      }
      return TARGETS.target(fn).call(fr);
    } catch (Failure failure) {
      if (failure.error instanceof InterruptedException interrupted) throw interrupted;
      throw (EvalException) failure.error;
    }
  }

  private static boolean isModuleFile(String file) {
    return file.equals("MODULE.bazel")
        || file.endsWith("/MODULE.bazel")
        || file.endsWith(":MODULE.bazel")
        || file.endsWith("\\MODULE.bazel");
  }

  private static final class Failure extends ControlFlowException {
    private final Exception error;

    Failure(Exception error) {
      this.error = error;
    }
  }

  // Trace is a daemon startup option. Read it when lowering, never in a compiled loop.
  private final boolean tracing = Boolean.getBoolean("trufflestar.trace");

  @Child private Block body;

  private TruffleEvaluator(Resolver.Function fn) {
    super("TruffleStar " + fn.getLocation().file() + "%" + fn.getName());
    body = new Block(fn.getBody(), fn.isToplevel());
  }

  @TruffleBoundary
  private void trace() {
    System.err.println(getName());
  }

  @Override
  public String toString() {
    return getName();
  }

  @Override
  public Object execute(VirtualFrame frame) {
    Frame fr = (Frame) frame.getArguments()[0];
    if (tracing) trace();
    try {
      body.run(fr);
      return fr.result;
    } catch (EvalException | InterruptedException ex) {
      throw new Failure(ex);
    }
  }

  private static void count(Frame fr) throws EvalException {
    if (++fr.thread.steps >= fr.thread.stepLimit) throw stepLimit();
  }

  @TruffleBoundary
  private static EvalException stepLimit() {
    return new EvalException("Starlark computation cancelled: too many steps");
  }

  // Only LOCAL bindings are plain frame slots. Cells and globals need Bazel's accessors.
  private static int localSlot(Expression expression) {
    if (expression instanceof Identifier id) {
      Resolver.Binding binding = id.getBinding();
      if (binding != null && binding.getScope() == Resolver.Scope.LOCAL) return binding.getIndex();
    }
    return -1;
  }

  private static StarlarkInt add(StarlarkInt x, StarlarkInt y) {
    // The pinned API keeps Int32 private. ZERO has that representation, so the
    // guarded reads cannot throw. Widen before adding, including at MAX_VALUE.
    Class<?> small = StarlarkInt.ZERO.getClass();
    if (x.getClass() == small && y.getClass() == small)
      return StarlarkInt.of((long) x.toIntUnchecked() + y.toIntUnchecked());
    return addWide(x, y);
  }

  // Native Image excludes BigInteger operations from runtime compilation.
  @TruffleBoundary
  private static StarlarkInt addWide(StarlarkInt x, StarlarkInt y) {
    return StarlarkInt.add(x, y);
  }

  private static boolean truth(Object value) {
    if (value instanceof Boolean b) return b;
    if (value instanceof String s) return !s.isEmpty();
    return otherTruth(value);
  }

  @TruffleBoundary
  private static boolean otherTruth(Object value) {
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
    private final int local;
    @Child private Expr value;
    @Child private Expr previous;
    @Child private Block first;
    @Child private Block second;

    Step(Statement statement) {
      this.statement = statement;
      int slot = -1;
      if (statement instanceof IfStatement branch) {
        value = new Expr(branch.getCondition());
        first = new Block(branch.getThenBlock(), false);
        if (branch.getElseBlock() != null) second = new Block(branch.getElseBlock(), false);
      } else if (statement instanceof ForStatement loop) {
        slot = localSlot(loop.getVars());
        value = new Expr(loop.getCollection());
        first = new Block(loop.getBody(), false);
      } else if (statement instanceof AssignmentStatement assign
          && (!assign.isAugmented() || assign.getLHS() instanceof Identifier)) {
        slot = localSlot(assign.getLHS());
        if (assign.isAugmented()) previous = new Expr(assign.getLHS());
        value = new Expr(assign.getRHS());
      } else if (statement instanceof ExpressionStatement expr) {
        value = new Expr(expr.getExpression());
      } else if (statement instanceof ReturnStatement ret && ret.getResult() != null) {
        value = new Expr(ret.getResult());
      }
      local = slot;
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
      // Keep compound l-values with Bazel so each index or field receiver is evaluated once.
      if (value == null) return primitive(fr);
      if (fr.dbg == null) count(fr);
      else before(fr);
      if (statement instanceof IfStatement) {
        Block chosen = truth(value.run(fr)) ? first : second;
        return chosen == null ? TokenKind.PASS : chosen.run(fr);
      }
      if (statement instanceof ForStatement loop) {
        Object collection = value.run(fr);
        if (local >= 0 && collection instanceof RangeList range)
          return iterateRange(fr, loop, range);
        return iterate(fr, loop, collection);
      }
      if (statement instanceof AssignmentStatement assign) {
        try {
          Object left = previous == null ? null : previous.run(fr);
          Object right = value.run(fr);
          if (previous != null) {
            right =
                assign.getOperator() == TokenKind.PLUS
                        && left instanceof StarlarkInt x
                        && right instanceof StarlarkInt y
                    ? add(x, y)
                    : inPlace(fr, assign, left, right);
          }
          if (local >= 0) fr.locals[local] = right;
          else store(fr, assign, right);
          return TokenKind.PASS;
        } catch (EvalException e) {
          assignmentError(fr, assign);
          throw e;
        }
      }
      if (statement instanceof ReturnStatement) {
        fr.result = value.run(fr);
        return TokenKind.RETURN;
      }
      value.run(fr);
      return TokenKind.PASS;
    }

    @TruffleBoundary
    private static void assignmentError(Frame fr, AssignmentStatement assign) {
      fr.setErrorLocation(assign.getOperatorLocation());
    }

    @TruffleBoundary
    private static void store(Frame fr, AssignmentStatement assign, Object result)
        throws EvalException, InterruptedException {
      Eval.assign(fr, assign.getLHS(), result);
    }

    @TruffleBoundary
    private static Object inPlace(Frame fr, AssignmentStatement assign, Object left, Object right)
        throws EvalException {
      return Eval.inplaceBinaryOp(fr, assign.getOperator(), left, right);
    }

    // RangeList is immutable. Keep the loop body in the compiled graph, and leave
    // iterator guards, unpacking and indirect bindings on the general path.
    private TokenKind iterateRange(Frame fr, ForStatement loop, RangeList range)
        throws EvalException, InterruptedException {
      try {
        for (int i = 0; i < range.size(); i++) {
          fr.locals[local] = range.get(i);
          TokenKind flow = first.run(fr);
          if (flow == TokenKind.RETURN) return flow;
          if (flow == TokenKind.BREAK) break;
          fr.thread.checkInterrupt();
        }
      } catch (EvalException e) {
        loopError(fr, loop);
        throw e;
      }
      return TokenKind.PASS;
    }

    @TruffleBoundary
    private static void loopError(Frame fr, ForStatement loop) {
      fr.setErrorLocation(loop.getStartLocation());
    }

    @TruffleBoundary
    private TokenKind iterate(Frame fr, ForStatement loop, Object collection)
        throws EvalException, InterruptedException {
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
      return TokenKind.PASS;
    }
  }

  private static final class Expr extends Node {
    private static final Expr[] NO_INPUTS = new Expr[0];
    private final Expression syntax;
    private final int local;
    private final Object literal;
    @Children private final Expr[] inputs;

    Expr(Expression syntax) {
      this.syntax = syntax;
      // For a single, unfiltered list comprehension the same slot holds the loop variable.
      local =
          syntax instanceof Comprehension comp
                  && !comp.isDict()
                  && comp.getClauses().size() == 1
                  && comp.getClauses().get(0) instanceof Comprehension.For loop
              ? localSlot(loop.getVars())
              : localSlot(syntax);
      literal = literalValue(syntax);
      inputs = literal == null ? lowerInputs(syntax) : NO_INPUTS;
    }

    // Build each child array once. Lowering runs on a target cache miss.
    private static Expr[] lowerInputs(Expression syntax) {
      if (syntax instanceof CallExpression call) {
        var inputs = new Expr[call.getArguments().size() + 1];
        inputs[0] = new Expr(call.getFunction());
        int i = 1;
        for (Argument arg : call.getArguments()) inputs[i++] = new Expr(arg.getValue());
        return inputs;
      }
      if (syntax instanceof BinaryOperatorExpression op)
        return new Expr[] {new Expr(op.getX()), new Expr(op.getY())};
      if (syntax instanceof UnaryOperatorExpression op) return new Expr[] {new Expr(op.getX())};
      if (syntax instanceof ConditionalExpression cond)
        return new Expr[] {
          new Expr(cond.getCondition()), new Expr(cond.getThenCase()), new Expr(cond.getElseCase())
        };
      if (syntax instanceof DotExpression dot) return new Expr[] {new Expr(dot.getObject())};
      if (syntax instanceof IndexExpression index)
        return new Expr[] {new Expr(index.getObject()), new Expr(index.getKey())};
      if (syntax instanceof CastExpression cast) return new Expr[] {new Expr(cast.getValue())};
      if (syntax instanceof SliceExpression slice)
        return new Expr[] {
          new Expr(slice.getObject()),
          optional(slice.getStart()),
          optional(slice.getStop()),
          optional(slice.getStep())
        };
      if (syntax instanceof Comprehension comp) {
        var inputs = new Expr[comp.getClauses().size() + (comp.isDict() ? 2 : 1)];
        int i = 0;
        for (var clause : comp.getClauses()) {
          inputs[i++] =
              new Expr(
                  clause instanceof Comprehension.For loop
                      ? loop.getIterable()
                      : ((Comprehension.If) clause).getCondition());
        }
        if (comp.getBody() instanceof DictExpression.Entry entry) {
          inputs[i++] = new Expr(entry.getKey());
          inputs[i] = new Expr(entry.getValue());
        } else {
          inputs[i] = new Expr((Expression) comp.getBody());
        }
        return inputs;
      }
      if (syntax instanceof ListExpression list && !list.getElements().isEmpty()) {
        var inputs = new Expr[list.getElements().size()];
        int i = 0;
        for (var item : list.getElements()) inputs[i++] = new Expr(item);
        return inputs;
      }
      if (syntax instanceof DictExpression dict && !dict.getEntries().isEmpty()) {
        var inputs = new Expr[dict.getEntries().size() * 2];
        int i = 0;
        for (DictExpression.Entry entry : dict.getEntries()) {
          inputs[i++] = new Expr(entry.getKey());
          inputs[i++] = new Expr(entry.getValue());
        }
        return inputs;
      }
      return NO_INPUTS;
    }

    private static Expr optional(Expression expression) {
      return expression == null ? null : new Expr(expression);
    }

    // Only immutable literals can be shared across Skyframe evaluations.
    private static Object literalValue(Expression syntax) {
      if (syntax instanceof StringLiteral string) return string.getValue();
      if (syntax instanceof FloatLiteral number) return StarlarkFloat.of(number.getValue());
      if (syntax instanceof IntLiteral number) {
        Number value = number.getValue();
        if (value instanceof Integer i) return StarlarkInt.of(i);
        if (value instanceof Long l) return StarlarkInt.of(l);
        return StarlarkInt.of((BigInteger) value);
      }
      // Common BUILD attributes such as srcs and deps need no child nodes for
      // individual strings. Never retain a guest list or its backing array.
      if (syntax instanceof ListExpression list && !list.getElements().isEmpty()) {
        var elements = list.getElements();
        for (var item : elements) if (!(item instanceof StringLiteral)) return null;
        Object[] strings = new Object[elements.size()];
        for (int i = 0; i < strings.length; i++)
          strings[i] = ((StringLiteral) elements.get(i)).getValue();
        return strings;
      }
      return null;
    }

    @TruffleBoundary
    private Object stringSequence(Frame fr, Object[] strings) throws EvalException {
      // Preserve the exact step that trips the limit. Like individual literal
      // reads, these steps do not introduce any extra interruption points.
      for (int i = 0; i < strings.length; i++) count(fr);
      return ((ListExpression) syntax).isTuple()
          ? Tuple.wrap(strings.clone())
          : StarlarkList.wrap(fr.thread.mutability(), strings.clone());
    }

    private Object bound(Frame fr, int index) throws EvalException, InterruptedException {
      return inputs[index] == null ? Starlark.NONE : inputs[index].run(fr);
    }

    private Object listComprehension(Frame fr, Comprehension comp)
        throws EvalException, InterruptedException {
      var list = newList(fr);
      fr.thread.checkInterrupt();
      Object collection = inputs[0].run(fr);
      if (collection instanceof RangeList range) {
        try {
          for (int i = 0; i < range.size(); i++) {
            fr.locals[local] = range.get(i);
            fr.thread.checkInterrupt();
            append(list, inputs[1].run(fr));
          }
        } catch (EvalException e) {
          comprehensionError(fr, comp);
          throw e;
        }
      } else {
        // The iterable expression may have side effects. Reuse its value on fallback.
        collectClause(fr, comp, 0, null, list, collection);
      }
      return list;
    }

    @TruffleBoundary
    private static StarlarkList<Object> newList(Frame fr) {
      return StarlarkList.newList(fr.thread.mutability());
    }

    @TruffleBoundary
    private static void append(StarlarkList<Object> list, Object value) throws EvalException {
      list.addElement(value);
    }

    @TruffleBoundary
    private static void comprehensionError(Frame fr, Comprehension comp) {
      fr.setErrorLocation(comp.getClauses().get(0).getStartLocation());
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
      collectClause(fr, comp, index, dict, list, inputs[index].run(fr));
    }

    @TruffleBoundary
    private void collectClause(
        Frame fr,
        Comprehension comp,
        int index,
        Dict<Object, Object> dict,
        StarlarkList<Object> list,
        Object value)
        throws EvalException, InterruptedException {
      var clause = comp.getClauses().get(index);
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
      if (inputs.length == 0) {
        // Reload live slots on each invocation. Bazel handles unbound diagnostics, cells,
        // globals, lambdas and fresh containers, including their own step accounting.
        Object value = local >= 0 ? fr.locals[local] : literal;
        if (value == null) return atomic(fr);
        count(fr);
        if (literal instanceof Object[] strings) return stringSequence(fr, strings);
        return value;
      }
      count(fr);
      if (syntax instanceof BinaryOperatorExpression || syntax instanceof ConditionalExpression) {
        Object left = inputs[0].run(fr);
        if (syntax instanceof ConditionalExpression) return inputs[truth(left) ? 1 : 2].run(fr);
        if (syntax instanceof BinaryOperatorExpression op) {
          if (op.getOperator() == TokenKind.AND) return truth(left) ? inputs[1].run(fr) : left;
          if (op.getOperator() == TokenKind.OR) return truth(left) ? left : inputs[1].run(fr);
          Object right = inputs[1].run(fr);
          if (op.getOperator() == TokenKind.PLUS
              && left instanceof StarlarkInt x
              && right instanceof StarlarkInt y) return add(x, y);
          try {
            return binary(op.getOperator(), left, right, fr.thread);
          } catch (EvalException e) {
            operatorError(fr, op);
            throw e;
          }
        }
      }
      if (syntax instanceof CastExpression) return inputs[0].run(fr);
      if (syntax instanceof IndexExpression index)
        return index(fr, index, inputs[0].run(fr), inputs[1].run(fr));
      if (local >= 0 && syntax instanceof Comprehension comp) return listComprehension(fr, comp);
      return composite(fr);
    }

    @TruffleBoundary
    private static void operatorError(Frame fr, BinaryOperatorExpression op) {
      fr.setErrorLocation(op.getOperatorLocation());
    }

    @TruffleBoundary
    private static Object index(Frame fr, IndexExpression index, Object object, Object key)
        throws EvalException {
      try {
        return EvalUtils.index(fr.thread, object, key);
      } catch (EvalException e) {
        fr.setErrorLocation(index.getLbracketLocation());
        throw e;
      }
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
