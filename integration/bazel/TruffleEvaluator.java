// Portions adapted from Bazel's Eval.java (Apache-2.0).
// Copyright 2017 The Bazel Authors. All rights reserved.
// TruffleStar changes include lowering definitions, targets and argument expressions into nodes.
// See LICENSE-APACHE for the license and warranty disclaimer.

package net.starlark.java.eval;

import com.oracle.truffle.api.CompilerDirectives.TruffleBoundary;
import com.oracle.truffle.api.frame.VirtualFrame;
import com.oracle.truffle.api.nodes.ControlFlowException;
import com.oracle.truffle.api.nodes.ExplodeLoop;
import com.oracle.truffle.api.nodes.Node;
import dev.trufflestar.ResolvedProgram;
import java.math.BigInteger;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.starlark.java.eval.StarlarkThread.Frame;
import net.starlark.java.spelling.SpellChecker;
import net.starlark.java.syntax.*;

/**
 * TruffleStar backend for Bazel-resolved programs. Keep Bazel's real function objects, argument
 * binder, cells and module slots. A target owns syntax only. Every invocation receives the current
 * Bazel frame, even when a frozen rule implementation runs in a different Skyframe evaluation.
 */
final class TruffleEvaluator extends ResolvedProgram {
  private static final Cache<Resolver.Function> TARGETS = new Cache<>(512, TruffleEvaluator::new);

  private static final Object[] EMPTY = {};
  private static final Target[] NO_TARGETS = {};

  static boolean selected(StarlarkFunction fn) {
    // The resolver also produces programs for REPO.bazel, module includes, cquery
    // formatters and synthetic inputs. Their frame contract is the same as a BUILD file's.
    return Boolean.getBoolean("trufflestar.workspace")
        || (Boolean.getBoolean("trufflestar.bzl") && fn.getLocation().file().endsWith(".bzl"));
  }

  static Object execute(Frame fr, Resolver.Function fn) throws EvalException, InterruptedException {
    fr.thread.checkInterrupt();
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

  private static StarlarkFunction owner(Frame fr) {
    return (StarlarkFunction) fr.fn;
  }

  private static void bind(Frame fr, Identifier id, Object value) {
    var slot = id.getBinding();
    int index = slot.getIndex();
    switch (slot.getScope()) {
      case LOCAL -> fr.locals[index] = value;
      case CELL -> ((StarlarkFunction.Cell) fr.locals[index]).x = value;
      case GLOBAL -> writeGlobal(fr, index, value);
      default -> throw new IllegalStateException("Invalid assignment to " + slot);
    }
  }

  // Bazel validates module indices against a HashMap, which Native Image excludes
  // from guest compilation. Local slots and captured cells remain directly accessible.
  @TruffleBoundary
  private static void writeGlobal(Frame fr, int index, Object value) {
    owner(fr).setGlobal(index, value);
  }

  @TruffleBoundary
  private static Object readGlobal(Frame fr, int index) {
    return owner(fr).getGlobal(index);
  }

  // A predeclared value can depend on flag guards and repository-specific host data.
  @TruffleBoundary
  private static Object predeclared(Frame fr, Identifier id) {
    return owner(fr).getModule().getPredeclared(id.getName());
  }

  private static Object read(Frame fr, Identifier id) throws EvalException {
    var slot = id.getBinding();
    int index = slot.getIndex();
    Object value =
        switch (slot.getScope()) {
          case LOCAL -> fr.locals[index];
          case CELL -> ((StarlarkFunction.Cell) fr.locals[index]).x;
          case FREE -> owner(fr).getFreeVar(index).x;
          case GLOBAL -> readGlobal(fr, index);
          case PREDECLARED -> predeclared(fr, id);
          case UNIVERSAL -> throw new IllegalStateException("Universal name was not lowered");
        };
    if (value == null) throw unbound(fr, id);
    return value;
  }

  @TruffleBoundary
  private static EvalException unbound(Frame fr, Identifier id) {
    fr.setErrorLocation(id.getStartLocation());
    return Starlark.errorf(
        "%s variable '%s' is referenced before assignment.",
        id.getBinding().getScope(), id.getName());
  }

  // Lower the defaults once, but compute their values in the defining frame on each execution.
  // The binder expects a suffix of positional and keyword-only parameters with required holes.
  private static final class Closure extends Node {
    private final Resolver.Function function;
    private final int first;
    @Children private final Expr[] defaults;

    Closure(Resolver.Function function) {
      this.function = function;
      var parameters = function.getParameters();
      int end =
          parameters.size() - (function.hasVarargs() ? 1 : 0) - (function.hasKwargs() ? 1 : 0);
      int start = 0;
      while (start < end && parameters.get(start).getDefaultValue() == null) start++;
      first = start;
      defaults = new Expr[end - start];
      for (int i = start; i < end; i++) {
        defaults[i - start] = Expr.optional(parameters.get(i).getDefaultValue());
      }
    }

    @TruffleBoundary
    StarlarkFunction create(Frame fr) throws EvalException, InterruptedException {
      var type = function.getFunctionType();
      boolean check =
          type != null
              && fr.thread
                  .getSemantics()
                  .getBool(StarlarkSemantics.EXPERIMENTAL_STARLARK_TYPE_CHECKING);
      Object[] args = defaults.length == 0 ? EMPTY : new Object[defaults.length];
      for (int i = 0; i < args.length; i++) {
        args[i] = defaults[i] == null ? StarlarkFunction.MANDATORY : defaults[i].run(fr);
        if (check) {
          var expected = type.getParameterTypeByPos(first + i);
          if (!TypeChecker.isValueSubtypeOf(args[i], expected)) {
            throw Starlark.errorf(
                "%s(): parameter '%s' has default value of type '%s', declares '%s'",
                function.getName(),
                function.getParameterNames().get(first + i),
                TypeChecker.type(args[i]),
                expected);
          }
        }
      }

      // Capture cells themselves so that later writes are visible across nested closures.
      StarlarkFunction outer = owner(fr);
      var free = function.getFreeVars();
      Object[] cells = free.isEmpty() ? EMPTY : new Object[free.size()];
      for (int i = 0; i < cells.length; i++) {
        var slot = free.get(i);
        cells[i] =
            switch (slot.getScope()) {
              case CELL -> fr.locals[slot.getIndex()];
              case FREE -> outer.getFreeVar(slot.getIndex());
              default -> throw new IllegalStateException("Invalid capture of " + slot);
            };
      }
      return new StarlarkFunction(
          function,
          outer.getModule(),
          outer.globalIndex,
          Tuple.wrap(args),
          Tuple.wrap(cells),
          fr.thread.getNextIdentityToken());
    }
  }

  // Targets are shared by assignments, for loops and comprehension clauses. Receiver and key
  // values live only on the Java stack, including when a nested call re-enters the same target.
  private static final class Target extends Node {
    private final Expression syntax;
    @Child private Expr receiver;
    @Child private Expr key;
    @Children private final Target[] parts;

    Target(Expression syntax) {
      this.syntax = syntax;
      if (syntax instanceof IndexExpression index) {
        receiver = new Expr(index.getObject());
        key = new Expr(index.getKey());
      } else if (syntax instanceof DotExpression dot) {
        receiver = new Expr(dot.getObject());
      }
      parts =
          syntax instanceof ListExpression list
              ? list.getElements().stream().map(Target::new).toArray(Target[]::new)
              : NO_TARGETS;
    }

    void assign(Frame fr, Object value) throws EvalException, InterruptedException {
      if (syntax instanceof Identifier id) {
        bind(fr, id, value);
      } else if (receiver != null) {
        store(fr, receiver.run(fr), key == null ? null : key.run(fr), value);
      } else {
        unpack(fr, value);
      }
    }

    // The receiver and subscript have already run. Only the host mutation and
    // construction of a diagnostic location require the runtime-only Bazel classes.
    @TruffleBoundary
    private void store(Frame fr, Object object, Object index, Object value) throws EvalException {
      if (key != null) {
        EvalUtils.setIndex(object, index, value);
      } else {
        var dot = (DotExpression) syntax;
        try {
          EvalUtils.setField(object, dot.getField().getName(), value);
        } catch (EvalException e) {
          fr.setErrorLocation(dot.getDotLocation());
          throw e;
        }
      }
    }

    @TruffleBoundary
    private void unpack(Frame fr, Object value) throws EvalException, InterruptedException {
      int size = Starlark.len(value);
      if (size < 0 || value instanceof String)
        throw Starlark.errorf(
            "got '%s' in sequence assignment (want %d-element sequence)",
            Starlark.type(value), parts.length);
      var items = Starlark.toIterable(value);
      if (size != parts.length)
        throw Starlark.errorf(
            "too %s values to unpack (got %d, want %d)",
            size < parts.length ? "few" : "many", size, parts.length);
      int i = 0;
      for (Object item : items) parts[i++].assign(fr, item);
    }

    @TruffleBoundary
    void update(Frame fr, AssignmentStatement statement, Expr rhs)
        throws EvalException, InterruptedException {
      Object object = receiver.run(fr);
      if (key != null) {
        Object index = key.run(fr);
        Object left = EvalUtils.index(fr.thread, object, index);
        EvalUtils.setIndex(object, index, inPlace(fr, statement, left, rhs.run(fr)));
      } else {
        var dot = (DotExpression) syntax;
        String field = dot.getField().getName();
        try {
          Object left =
              Starlark.getattr(
                  fr.thread.mutability(), fr.thread.getSemantics(), object, field, null);
          Object right = rhs.run(fr);
          Object result;
          try {
            result = inPlace(fr, statement, left, right);
          } catch (EvalException e) {
            fr.setErrorLocation(statement.getOperatorLocation());
            throw e;
          }
          EvalUtils.setField(object, field, result);
        } catch (EvalException e) {
          fr.setErrorLocation(dot.getDotLocation());
          throw e;
        }
      }
    }
  }

  // In-place operations must preserve aliases. Other operands use the host value protocol,
  // including overloaded operators on opaque Bazel objects such as configurable attributes.
  @TruffleBoundary
  @SuppressWarnings("unchecked")
  private static Object inPlace(Frame fr, AssignmentStatement assign, Object left, Object right)
      throws EvalException {
    TokenKind op = assign.getOperator();
    if (op == TokenKind.PLUS
        && left instanceof StarlarkList<?> list
        && right instanceof StarlarkList<?> items) {
      ((StarlarkList<Object>) list).extend((StarlarkList<Object>) items);
      return list;
    }
    if (op == TokenKind.PIPE
        && left instanceof Dict<?, ?> dict
        && right instanceof Map<?, ?> entries) {
      ((Dict<Object, Object>) dict).putEntries((Map<Object, Object>) entries);
      return dict;
    }
    if (left instanceof StarlarkSet<?> set && right instanceof Set<?> other) {
      switch (op) {
        case PIPE -> set.update(Tuple.of(other));
        case AMPERSAND -> set.intersectionUpdate(Tuple.of(other));
        case CARET -> set.symmetricDifferenceUpdate(other);
        case MINUS -> set.differenceUpdate(Tuple.of(other));
        default -> {
          return EvalUtils.binaryOp(op, left, right, fr.thread);
        }
      }
      return set;
    }
    return EvalUtils.binaryOp(op, left, right, fr.thread);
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
      if (statement instanceof DefStatement def) {
        publish(fr, def.getIdentifier());
      } else if (statement instanceof AssignmentStatement assignment) {
        for (var id : Identifier.boundIdentifiers(assignment.getLHS())) publish(fr, id);
      }
    }

    private static void publish(Frame fr, Identifier id)
        throws EvalException, InterruptedException {
      Object value = owner(fr).getGlobal(id.getBinding().getIndex());
      if (value instanceof StarlarkFunction function) {
        function.export(fr.thread, id.getName());
      } else {
        fr.thread.postAssignHook.assign(id.getName(), id.getStartLocation(), value);
      }
    }

    @ExplodeLoop
    TokenKind run(Frame fr) throws EvalException, InterruptedException {
      for (Step step : steps) {
        TokenKind flow = step.run(fr);
        if (flow != TokenKind.PASS) return flow;
        if (exports && fr.thread.postAssignHook != null) export(fr, step.statement);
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

    @Child private Target target;
    @Child private Closure closure;

    Step(Statement statement) {
      this.statement = statement;
      int slot = -1;
      if (statement instanceof IfStatement branch) {
        value = new Expr(branch.getCondition());
        first = new Block(branch.getThenBlock(), false);
        if (branch.getElseBlock() != null) second = new Block(branch.getElseBlock(), false);
      } else if (statement instanceof ForStatement loop) {
        slot = localSlot(loop.getVars());
        if (slot < 0) target = new Target(loop.getVars());
        value = new Expr(loop.getCollection());
        first = new Block(loop.getBody(), false);
      } else if (statement instanceof AssignmentStatement assign) {
        slot = localSlot(assign.getLHS());
        if (slot < 0) target = new Target(assign.getLHS());
        if (assign.isAugmented() && assign.getLHS() instanceof Identifier)
          previous = new Expr(assign.getLHS());
        value = new Expr(assign.getRHS());
      } else if (statement instanceof ExpressionStatement expr) {
        value = new Expr(expr.getExpression());
      } else if (statement instanceof ReturnStatement ret) {
        value = Expr.optional(ret.getResult());
      } else if (statement instanceof DefStatement def) {
        closure = new Closure(def.getResolvedFunction());
      }
      local = slot;
    }

    @TruffleBoundary
    private void before(Frame fr) throws EvalException, InterruptedException {
      var location = statement.getStartLocation();
      fr.setLocation(location);
      fr.dbg.before(fr.thread, location);
    }

    @TruffleBoundary
    private void load(Frame fr, LoadStatement load) throws EvalException {
      var loader = fr.thread.getLoader();
      if (loader == null) {
        fr.setErrorLocation(load.getStartLocation());
        throw Starlark.errorf("load statements may not be executed in this thread");
      }
      String path = load.getImport().getValue();
      Module module = loader.load(path);
      if (module == null) {
        fr.setErrorLocation(load.getStartLocation());
        throw Starlark.errorf("module '%s' not found", path);
      }
      for (var binding : load.getBindings()) {
        var original = binding.getOriginalName();
        String name = original.getName();
        Object imported = module.getGlobal(name);
        if (imported == null) {
          fr.setErrorLocation(original.getStartLocation());
          throw Starlark.errorf(
              "file '%s' does not contain symbol '%s'%s",
              path, name, SpellChecker.didYouMean(name, module.getGlobals().keySet()));
        }
        bind(fr, binding.getLocalName(), imported);
      }
    }

    TokenKind run(Frame fr) throws EvalException, InterruptedException {
      if (fr.dbg != null) before(fr);
      count(fr);
      if (statement instanceof IfStatement) {
        // Each call must see a constant child during partial evaluation. Merging
        // blocks first loses the syntax and makes Expr.run inline recursively.
        if (truth(value.run(fr))) return first.run(fr);
        return second == null ? TokenKind.PASS : second.run(fr);
      }
      if (statement instanceof ForStatement loop) {
        Object collection = value.run(fr);
        if (local >= 0 && collection instanceof RangeList range)
          return iterateRange(fr, loop, range);
        return iterate(fr, loop, collection);
      }
      if (statement instanceof AssignmentStatement assign) {
        try {
          if (assign.isAugmented() && previous == null) {
            target.update(fr, assign, value);
          } else {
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
            else target.assign(fr, right);
          }
          return TokenKind.PASS;
        } catch (EvalException e) {
          assignmentError(fr, assign);
          throw e;
        }
      }
      if (statement instanceof ReturnStatement) {
        if (value != null) fr.result = value.run(fr);
        return TokenKind.RETURN;
      }
      if (statement instanceof FlowStatement flow) return flow.getFlowKind();
      if (statement instanceof DefStatement def) {
        bind(fr, def.getIdentifier(), closure.create(fr));
      } else if (statement instanceof LoadStatement load) {
        load(fr, load);
      } else if (statement instanceof ExpressionStatement) {
        value.run(fr);
      } else if (statement.kind() != Statement.Kind.TYPE_ALIAS
          && statement.kind() != Statement.Kind.VAR) {
        throw new IllegalStateException("Unrecognized statement " + statement.kind());
      }
      return TokenKind.PASS;
    }

    @TruffleBoundary
    private static void assignmentError(Frame fr, AssignmentStatement assign) {
      fr.setErrorLocation(assign.getOperatorLocation());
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
          if (local >= 0) fr.locals[local] = item;
          else target.assign(fr, item);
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

    @Child private Closure closure;
    @Children private final Target[] targets;

    Expr(Expression syntax) {
      if (syntax instanceof LambdaExpression lambda)
        closure = new Closure(lambda.getResolvedFunction());
      if (syntax instanceof Comprehension comp) {
        targets = new Target[comp.getClauses().size()];
        for (int i = 0; i < targets.length; i++) {
          if (comp.getClauses().get(i) instanceof Comprehension.For loop)
            targets[i] = new Target(loop.getVars());
        }
      } else {
        targets = NO_TARGETS;
      }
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

    // Only immutable literals and universal builtins can be shared across Skyframe evaluations.
    private static Object literalValue(Expression syntax) {
      if (syntax instanceof Identifier id && id.getBinding().getScope() == Resolver.Scope.UNIVERSAL)
        return Starlark.UNIVERSE.get(id.getName());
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
            targets[index].assign(fr, item);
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

    @TruffleBoundary
    private static Object binary(TokenKind op, Object left, Object right, StarlarkThread thread)
        throws EvalException {
      return EvalUtils.binaryOp(op, left, right, thread);
    }

    // Evaluate arguments exactly once, from left to right. The host binder can report an
    // error while receiving an argument, before later argument expressions have run.
    @TruffleBoundary
    private Object invoke(Frame fr, CallExpression call, Object fn)
        throws EvalException, InterruptedException {
      var callable = Starlark.getStarlarkCallable(fr.thread, fn);
      var location = call.getLparenLocation();
      var arguments = call.getArguments();
      Object[] positional = null;
      StarlarkCallable.ArgumentProcessor processor = null;
      if (call.getNumPositionalArguments() == arguments.size()) {
        positional = arguments.isEmpty() ? EMPTY : new Object[arguments.size()];
        for (int i = 0; i < positional.length; i++) positional[i] = inputs[i + 1].run(fr);
      } else {
        processor = Starlark.requestArgumentProcessor(fr.thread, callable);
        fr.setLocation(location);
        for (int i = 0; i < arguments.size(); i++) {
          Argument arg = arguments.get(i);
          Object value = inputs[i + 1].run(fr);
          if (arg instanceof Argument.Positional) {
            processor.addPositionalArg(value);
          } else if (arg instanceof Argument.Keyword) {
            processor.addNamedArg(arg.getName(), value);
          } else if (arg instanceof Argument.Star) {
            if (!(value instanceof StarlarkIterable<?> iterable)) {
              fr.setErrorLocation(arg.getStartLocation());
              throw Starlark.errorf(
                  "argument after * must be an iterable, not %s", Starlark.type(value));
            }
            for (Object item : iterable) processor.addPositionalArg(item);
          } else {
            if (!(value instanceof Map<?, ?> entries)) {
              fr.setErrorLocation(arg.getStartLocation());
              throw Starlark.errorf(
                  "argument after ** must be a dict, not %s", Starlark.type(value));
            }
            for (var entry : entries.entrySet()) {
              if (!(entry.getKey() instanceof String name)) {
                fr.setErrorLocation(arg.getStartLocation());
                throw Starlark.errorf(
                    "keywords must be strings, not %s", Starlark.type(entry.getKey()));
              }
              processor.addNamedArg(name, entry.getValue());
            }
          }
        }
      }
      // Nested calls can change the caller's location during argument evaluation.
      fr.setLocation(location);
      try {
        return processor == null
            ? Starlark.positionalOnlyCall(fr.thread, callable, positional)
            : Starlark.callViaArgumentProcessor(fr.thread, callable, processor);
      } catch (EvalException e) {
        fr.setErrorLocation(location);
        throw e;
      }
    }

    Object run(Frame fr) throws EvalException, InterruptedException {
      count(fr);
      if (literal instanceof Object[] strings) return stringSequence(fr, strings);
      if (literal != null) return literal;
      if (syntax instanceof Identifier id) {
        if (local < 0) return read(fr, id);
        Object value = fr.locals[local];
        if (value == null) throw unbound(fr, id);
        return value;
      }
      if (closure != null) return closure.create(fr);
      if (syntax instanceof BinaryOperatorExpression || syntax instanceof ConditionalExpression) {
        Object left = inputs[0].run(fr);
        if (syntax instanceof ConditionalExpression)
          return truth(left) ? inputs[1].run(fr) : inputs[2].run(fr);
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
      if (syntax.kind() == Expression.Kind.ISINSTANCE) {
        fr.setErrorLocation(syntax.getStartLocation());
        throw new EvalException("isinstance() is not yet supported");
      }
      if (inputs.length == 0)
        throw new IllegalStateException("Unexpected expression " + syntax.kind());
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
