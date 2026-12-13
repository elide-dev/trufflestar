package dev.trufflestar;

import com.oracle.graal.python.pegparser.sst.*;
import com.oracle.truffle.api.RootCallTarget;
import com.oracle.truffle.api.frame.FrameDescriptor;
import com.oracle.truffle.api.frame.FrameSlotKind;
import com.oracle.truffle.api.source.Source;
import com.oracle.truffle.api.source.SourceSection;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Resolve frame slots across the entire lexical scope before translating any expressions. */
final class Lowering {
  private enum Scope {
    BUILD,
    MODULE,
    SCRIPT,
    FUNCTION
  }

  private final StarLanguage language;
  private final Source source;
  private final Scope scope;
  private final FrameDescriptor.Builder frame = FrameDescriptor.newBuilder();
  private final Map<String, Integer> locals = new HashMap<>();
  private final Map<String, Integer> globals;
  private final Execution state;

  private Lowering(
      StarLanguage language, Source source, Scope scope, Map<String, Integer> globals) {
    this.language = language;
    this.source = source;
    this.scope = scope;
    this.globals = globals;
    state = StarLanguage.MODULES.get(null);
  }

  static RootCallTarget compile(StarLanguage language, Source source, ModTy.Module module) {
    String name = source.getName();
    Scope scope =
        name.endsWith(".bzl") ? Scope.MODULE : name.endsWith(".star") ? Scope.SCRIPT : Scope.BUILD;
    var file = new Lowering(language, source, scope, Map.of());
    file.resolve(module.body);
    var exports = Map.copyOf(file.locals); // Loaded names are file-local.
    var body = file.block(module.body, 0);
    return new Statement.FileRoot(
            language,
            source.createSection(0, source.getLength()),
            file.frame.build(),
            body,
            exports)
        .getCallTarget();
  }

  private SourceSection at(SSTNode node) {
    return Frontend.section(source, node.getSourceRange());
  }

  private StarException error(SSTNode node, String message) {
    return new StarException(message, at(node));
  }

  // The parser uses both null and zero-length arrays for absent children.
  private static <T> List<T> items(T[] values) {
    return values == null ? List.of() : Arrays.asList(values);
  }

  private int declare(String name, SSTNode site) {
    if (name.equals("load") || locals.containsKey(name)) throw error(site, "cannot rebind " + name);
    int slot = frame.addSlot(FrameSlotKind.Object, name, null);
    locals.put(name, slot);
    return slot;
  }

  private int bind(ExprTy target) {
    if (!(target instanceof ExprTy.Name name)) throw error(target, "expected a single name");
    if (scope == Scope.FUNCTION && locals.containsKey(name.id)) return locals.get(name.id);
    return declare(name.id, name);
  }

  private void resolve(StmtTy[] statements) {
    for (var stmt : items(statements)) {
      if (stmt instanceof StmtTy.Assign assign) {
        if (items(assign.targets).size() != 1) throw error(stmt, "expected one assignment target");
        bind(assign.targets[0]);
      } else if (stmt instanceof StmtTy.FunctionDef def
          && (scope == Scope.MODULE || scope == Scope.SCRIPT)) {
        declare(def.name, def);
      } else if (scope == Scope.FUNCTION) {
        if (stmt instanceof StmtTy.For loop) {
          bind(loop.target);
          resolve(loop.body);
        } else if (stmt instanceof StmtTy.If branch) {
          resolve(branch.body);
          resolve(branch.orElse);
        } else if (stmt instanceof StmtTy.AugAssign assign) {
          bind(assign.target);
        }
      }
    }
  }

  private Statement.Block block(StmtTy[] statements, int loopDepth) {
    var body = new ArrayList<Statement>();
    boolean loading = scope != Scope.FUNCTION;
    for (var stmt : items(statements)) {
      if (stmt instanceof StmtTy.Expr expr
          && expr.value instanceof ExprTy.Call call
          && named(call.func, "load")) {
        if (!loading) throw error(stmt, "load must appear at the start of a file");
        body.add(load(call));
        continue;
      }
      if (stmt == statements[0]
          && stmt instanceof StmtTy.Expr doc
          && doc.value instanceof ExprTy.Constant literal
          && literal.value.kind == ConstantValue.Kind.CODEPOINTS) continue;
      loading = false;
      var site = at(stmt);
      if (stmt instanceof StmtTy.Assign assign) {
        String name = ((ExprTy.Name) assign.targets[0]).id;
        body.add(new Statement.Assign(site, locals.get(name), expression(assign.value)));
      } else if (stmt instanceof StmtTy.FunctionDef def
          && (scope == Scope.MODULE || scope == Scope.SCRIPT)) {
        body.add(function(def));
      } else if (stmt instanceof StmtTy.Expr expr) {
        body.add(new Statement.Assign(site, -1, expression(expr.value)));
      } else if (scope == Scope.FUNCTION) {
        if (stmt instanceof StmtTy.Return ret) {
          body.add(
              new Statement.Return(
                  site,
                  ret.value == null
                      ? new Expression.Literal(site, Values.NONE)
                      : expression(ret.value)));
        } else if (stmt instanceof StmtTy.If branch) {
          body.add(
              new Statement.Branch(
                  site,
                  expression(branch.test),
                  block(branch.body, loopDepth),
                  block(branch.orElse, loopDepth)));
        } else if (stmt instanceof StmtTy.For loop && items(loop.orElse).isEmpty()) {
          body.add(
              new Statement.Loop(
                  site,
                  locals.get(((ExprTy.Name) loop.target).id),
                  expression(loop.iter),
                  block(loop.body, loopDepth + 1)));
        } else if (stmt instanceof StmtTy.AugAssign assign) {
          int slot = locals.get(((ExprTy.Name) assign.target).id);
          body.add(
              new Statement.Assign(
                  site,
                  slot,
                  binary(site, assign.op, expression(assign.target), expression(assign.value))));
        } else if (loopDepth > 0
            && (stmt instanceof StmtTy.Break || stmt instanceof StmtTy.Continue)) {
          body.add(new Statement.Jump(site, stmt instanceof StmtTy.Break));
        } else if (!(stmt instanceof StmtTy.Pass)) throw unsupported(stmt);
      } else throw unsupported(stmt);
    }
    return new Statement.Block(body.toArray(Statement[]::new));
  }

  private StarException unsupported(SSTNode node) {
    return error(
        node, "unsupported syntax in " + scope + " scope: " + node.getClass().getSimpleName());
  }

  private Statement load(ExprTy.Call call) {
    var args = items(call.args);
    if (args.isEmpty() || (args.size() == 1 && items(call.keywords).isEmpty())) {
      throw error(call, "expected load(\":module.bzl\", \"symbol\", ...)");
    }
    String label = string(args.getFirst());
    if (label.isEmpty()) throw error(call, "expected a nonempty module label");
    var imports = new LinkedHashMap<Integer, String>();
    for (var arg : args.subList(1, args.size())) {
      String name = string(arg);
      imports.put(declare(name, arg), name);
    }
    for (var kw : items(call.keywords)) {
      if (kw.arg == null) throw unsupported(kw);
      imports.put(declare(kw.arg, kw), string(kw.value));
    }
    for (var symbol : imports.values()) {
      if (!symbol.matches("[A-Za-z][A-Za-z0-9_]*")) throw error(call, "expected a public symbol");
    }
    return new Statement.Load(at(call), label, imports);
  }

  private Statement function(StmtTy.FunctionDef def) {
    var args = def.args;
    if (!items(def.decoratorList).isEmpty()
        || def.returns != null
        || !items(def.typeParams).isEmpty()
        || !items(args.posOnlyArgs).isEmpty()) throw error(def, "unsupported function signature");
    var function = new Lowering(language, source, Scope.FUNCTION, locals);
    var params = new ArrayList<String>();
    var all = new ArrayList<>(items(args.args));
    int positional = all.size();
    all.addAll(items(args.kwOnlyArgs));
    for (var arg : all) {
      function.parameter(arg);
      params.add(arg.arg);
    }
    if (args.varArg != null) function.parameter(args.varArg);
    if (args.kwArg != null) function.parameter(args.kwArg);
    var defaults = new Expression[params.size()];
    int index = positional - items(args.defaults).size();
    for (var expr : items(args.defaults)) defaults[index++] = expression(expr);
    for (var expr : items(args.kwDefaults))
      defaults[index++] = expr == null ? null : expression(expr);
    function.resolve(def.body);
    var body = function.block(def.body, 0);
    var root =
        new Statement.FunctionRoot(language, at(def), function.frame.build(), def.name, body);
    var signature =
        new Statement.Signature(
            def.name, List.copyOf(params), positional, args.varArg != null, args.kwArg != null);
    return new Statement.Define(
        at(def), locals.get(def.name), root.getCallTarget(), signature, defaults);
  }

  private void parameter(ArgTy arg) {
    if (arg.annotation != null) throw error(arg, "unsupported parameter annotation");
    declare(arg.arg, arg);
  }

  private static boolean named(ExprTy expr, String name) {
    return expr instanceof ExprTy.Name id && name.equals(id.id);
  }

  private SourceSection callSite(ExprTy.Call call) {
    var function = at(call.func);
    var text = source.getCharacters();
    for (int i = function.getCharEndIndex(); i < at(call).getCharEndIndex(); i++) {
      if (text.charAt(i) == '(') return source.createSection(i, 1);
    }
    return at(call);
  }

  private Expression call(ExprTy.Call call) {
    Expression callee;
    String method = null;
    if (call.func instanceof ExprTy.Attribute attr && !named(attr.value, "native")) {
      callee = expression(attr.value);
      method = attr.attr;
    } else callee = expression(call.func);
    var values = new ArrayList<Expression>();
    var names = new ArrayList<String>();
    var seen = new HashSet<String>();
    for (var arg : items(call.args)) {
      if (arg instanceof ExprTy.Starred star) {
        names.add("*");
        values.add(expression(star.value));
      } else {
        names.add("");
        values.add(expression(arg));
      }
    }
    for (var kw : items(call.keywords)) {
      if (kw.arg != null && !seen.add(kw.arg)) throw error(kw, "duplicate argument " + kw.arg);
      names.add(kw.arg == null ? "**" : kw.arg);
      values.add(expression(kw.value));
    }
    if (state.defaultHost()
        && callee instanceof Expression.Predeclared
        && (!items(call.args).isEmpty()
            || (!names.contains("**") && !seen.equals(Set.of("name", "srcs"))))) {
      throw error(call, "expected filegroup(name = ..., srcs = ...)");
    }
    return new Expression.Call(
        callSite(call), callee, method, values.toArray(Expression[]::new), names);
  }

  private String string(ExprTy expr) {
    if (expr instanceof ExprTy.Constant literal
        && literal.value.kind == ConstantValue.Kind.CODEPOINTS) {
      return literal.value.getCodePoints().toJavaString();
    }
    throw error(expr, "expected a string literal");
  }

  private Expression[] expressions(ExprTy[] exprs) {
    return items(exprs).stream().map(this::expression).toArray(Expression[]::new);
  }

  private Expression binary(SourceSection site, OperatorTy op, Expression left, Expression right) {
    if (op == OperatorTy.Pow || op == OperatorTy.MatMult || op == OperatorTy.Div) {
      throw new StarException("unsupported operator " + op, site);
    }
    return new Expression.Binary(site, op, left, right);
  }

  private Expression expression(ExprTy expr) {
    var section = at(expr);
    if (expr instanceof ExprTy.Constant literal) {
      var v = literal.value;
      Object value =
          switch (v.kind) {
            case CODEPOINTS -> v.getCodePoints().toJavaString();
            case BOOLEAN -> v.getBoolean();
            case LONG -> BigInteger.valueOf(v.getLong());
            case BIGINTEGER -> v.getBigInteger();
            case NONE -> Values.NONE;
            default -> throw unsupported(expr);
          };
      return new Expression.Literal(section, value);
    }
    if (expr instanceof ExprTy.Name name) {
      Integer slot = locals.get(name.id);
      if (slot != null) return new Expression.Read(section, slot, false);
      Integer global = globals.get(name.id);
      if (global != null) return new Expression.Read(section, global, true);
      if (state.host.isPredeclared(name.id)) return new Expression.Predeclared(section, name.id);
      if (Values.isBuiltin(name.id))
        return new Expression.Literal(section, new Expression.Builtin(name.id));
      throw error(expr, "undefined name: " + name.id);
    }
    if (expr instanceof ExprTy.Attribute attr
        && named(attr.value, "native")
        && scope == Scope.FUNCTION
        && state.host.isPredeclared("native." + attr.attr)) {
      return new Expression.Predeclared(section, "native." + attr.attr);
    }
    if (expr instanceof ExprTy.Call call) return call(call);
    if (expr instanceof ExprTy.List list)
      return new Expression.Elements(section, expressions(list.elements), null);
    if (expr instanceof ExprTy.Dict dict) {
      if (dict.keys != null && Arrays.asList(dict.keys).contains(null)) throw unsupported(dict);
      return new Expression.Elements(section, expressions(dict.values), expressions(dict.keys));
    }
    if (expr instanceof ExprTy.Subscript sub)
      return new Expression.Index(section, expression(sub.value), expression(sub.slice));
    if (expr instanceof ExprTy.BinOp op)
      return binary(section, op.op, expression(op.left), expression(op.right));
    if (expr instanceof ExprTy.UnaryOp op)
      return new Expression.Unary(section, op.op, expression(op.operand));
    if (expr instanceof ExprTy.BoolOp op)
      return new Expression.Logical(section, op.op == BoolOpTy.And, expressions(op.values));
    if (expr instanceof ExprTy.Compare cmp
        && items(cmp.ops).size() == 1
        && cmp.ops[0] != CmpOpTy.Is
        && cmp.ops[0] != CmpOpTy.IsNot) {
      return new Expression.Compare(
          section, cmp.ops[0], expression(cmp.left), expression(cmp.comparators[0]));
    }
    if (expr instanceof ExprTy.IfExp ternary) {
      return new Expression.Condition(
          section, expression(ternary.test), expression(ternary.body), expression(ternary.orElse));
    }
    if (expr instanceof ExprTy.ListComp comp && items(comp.generators).size() == 1) {
      var generator = comp.generators[0];
      if (!generator.isAsync && generator.target instanceof ExprTy.Name name) {
        var iterable = expression(generator.iter);
        int slot = frame.addSlot(FrameSlotKind.Object, name.id, null);
        Integer outer = locals.put(name.id, slot);
        var filters = expressions(generator.ifs);
        var element = expression(comp.element);
        if (outer == null) locals.remove(name.id);
        else locals.put(name.id, outer);
        return new Expression.Comprehension(section, iterable, slot, element, filters);
      }
    }
    throw unsupported(expr);
  }
}
