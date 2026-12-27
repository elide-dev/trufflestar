package dev.trufflestar;

import com.oracle.graal.python.pegparser.sst.*;
import com.oracle.truffle.api.RootCallTarget;
import com.oracle.truffle.api.source.Source;
import com.oracle.truffle.api.source.SourceSection;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Arrays;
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
  private final Targets targets;
  private final Lowering parent;
  private final Execution state;
  private final TypeSyntax types;

  private Lowering(
      StarLanguage language, Source source, Scope scope, Lowering parent, boolean typeSyntax) {
    this.language = language;
    this.source = source;
    this.scope = scope;
    this.parent = parent;
    types = typeSyntax ? new TypeSyntax(this) : null;
    targets = new Targets(this, scope == Scope.FUNCTION);
    state = StarLanguage.MODULES.get(null);
  }

  static RootCallTarget compile(
      StarLanguage language, Source source, ModTy.Module module, boolean typeSyntax) {
    String name = source.getName();
    Scope scope =
        name.endsWith(".bzl") ? Scope.MODULE : name.endsWith(".star") ? Scope.SCRIPT : Scope.BUILD;
    var file = new Lowering(language, source, scope, null, typeSyntax);
    file.resolve(module.body);
    var exports = Map.copyOf(file.targets.locals()); // Loaded names are file-local.
    var body = file.block(module.body, 0);
    return new Statement.FileRoot(
            language,
            source.createSection(0, source.getLength()),
            file.targets.descriptor(),
            body,
            exports)
        .getCallTarget();
  }

  SourceSection at(SSTNode node) {
    return Frontend.section(source, node.getSourceRange());
  }

  StarException error(SSTNode node, String message) {
    return new StarException(message, at(node));
  }

  // The parser uses both null and zero-length arrays for absent children.
  private static <T> List<T> items(T[] values) {
    return values == null ? List.of() : Arrays.asList(values);
  }

  private void resolve(StmtTy[] statements) {
    for (var stmt : items(statements)) {
      if (stmt instanceof StmtTy.Assign assign) {
        targets.resolve(assign);
      } else if (stmt instanceof StmtTy.AnnAssign assign) {
        if (types == null) throw error(assign, "type annotations are disallowed");
        if (!(assign.target instanceof ExprTy.Name id))
          throw error(assign, "type annotations must have a single identifier on the left");
        types.annotation(assign.annotation);
        if (targets.slot(id.id) != null)
          throw error(
              id, "type annotation on '" + id.id + "' may only appear at its first declaration");
        targets.declare(id.id, id);
      } else if (stmt instanceof StmtTy.FunctionDef def && scope != Scope.BUILD) {
        if (scope != Scope.FUNCTION || targets.slot(def.name) == null)
          targets.declare(def.name, def);
      } else if (scope == Scope.FUNCTION) {
        if (stmt instanceof StmtTy.For loop) {
          targets.resolve(loop);
          resolve(loop.body);
        } else if (stmt instanceof StmtTy.If branch) {
          resolve(branch.body);
          resolve(branch.orElse);
        } else if (stmt instanceof StmtTy.AugAssign assign) {
          targets.resolve(assign);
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
      if (Values.identical(stmt, statements[0])
          && stmt instanceof StmtTy.Expr doc
          && doc.value instanceof ExprTy.Constant literal
          && literal.value.kind == ConstantValue.Kind.CODEPOINTS) continue;
      // Bazel's PackageFunction allows loads after licenses(), package() and other statements.
      loading = scope == Scope.BUILD;
      var site = at(stmt);
      if (stmt instanceof StmtTy.Assign assign) {
        body.add(new Statement.Assign(site, targets.binding(assign), expression(assign.value)));
      } else if (stmt instanceof StmtTy.AnnAssign assign) {
        if (assign.value != null) {
          var target = new Targets.SlotBinding(targets.slot(((ExprTy.Name) assign.target).id));
          body.add(new Statement.Assign(site, target, expression(assign.value)));
        }
      } else if (stmt instanceof StmtTy.TypeAlias alias) {
        if (types == null || scope != Scope.MODULE)
          throw error(alias, "type alias statement not at top level");
        // As in Bazel with syntax enabled and checking off, type aliases bind no runtime values.
        types.parameters(alias.typeParams);
        types.annotation(alias.value);
      } else if (stmt instanceof StmtTy.AugAssign assign
          && (assign.target instanceof ExprTy.Subscript || scope == Scope.FUNCTION)) {
        checkOperator(site, assign.op);
        body.add(
            new Targets.Augmented(
                site,
                assign.op,
                targets.binding(assign),
                assign.target instanceof ExprTy.Subscript ? null : expression(assign.target),
                expression(assign.value)));
      } else if (stmt instanceof StmtTy.FunctionDef def && scope != Scope.BUILD) {
        body.add(function(def));
      } else if (stmt instanceof StmtTy.Expr expr) {
        body.add(new Statement.Assign(site, null, expression(expr.value)));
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
                  targets.binding(loop),
                  expression(loop.iter),
                  block(loop.body, loopDepth + 1)));
        } else if (loopDepth > 0
            && (stmt instanceof StmtTy.Break || stmt instanceof StmtTy.Continue)) {
          body.add(new Statement.Jump(site, stmt instanceof StmtTy.Break));
        } else if (!(stmt instanceof StmtTy.Pass)) throw unsupported(stmt);
      } else throw unsupported(stmt);
    }
    return new Statement.Block(body.toArray(Statement[]::new));
  }

  StarException unsupported(SSTNode node) {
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
      imports.put(targets.declare(name, arg), name);
    }
    for (var kw : items(call.keywords)) {
      if (kw.arg == null) throw unsupported(kw);
      imports.put(targets.declare(kw.arg, kw), string(kw.value));
    }
    for (var symbol : imports.values()) {
      if (!symbol.matches("[A-Za-z][A-Za-z0-9_]*")) throw error(call, "expected a public symbol");
    }
    return new Statement.Load(at(call), label, imports);
  }

  private Statement function(StmtTy.FunctionDef def) {
    var args = def.args;
    if (!items(def.decoratorList).isEmpty()) throw error(def, "unsupported function signature");
    if (types != null) {
      types.parameters(def.typeParams);
      types.annotation(def.returns);
    } else if (def.returns != null || !items(def.typeParams).isEmpty())
      throw error(def, "type annotations are disallowed");
    return new Statement.Assign(
        at(def),
        new Targets.SlotBinding(targets.slot(def.name)),
        closure(def, def.name, args, def.body, null));
  }

  private Expression closure(
      SSTNode node, String name, ArgumentsTy args, StmtTy[] statements, ExprTy result) {
    if (!items(args.posOnlyArgs).isEmpty()) throw error(node, "unsupported function signature");
    var function = new Lowering(language, source, Scope.FUNCTION, this, types != null);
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
    Statement.Block body;
    if (result == null) {
      function.resolve(statements);
      body = function.block(statements, 0);
    } else {
      body =
          new Statement.Block(
              new Statement[] {new Statement.Return(at(result), function.expression(result))});
    }
    var root =
        new Statement.FunctionRoot(language, at(node), function.targets.descriptor(), name, body);
    var signature =
        new Statement.Signature(
            name, List.copyOf(params), positional, args.varArg != null, args.kwArg != null);
    return new Statement.Closure(at(node), root.getCallTarget(), signature, defaults);
  }

  private void parameter(ArgTy arg) {
    if (arg.annotation != null) {
      if (types == null) throw error(arg, "unsupported parameter annotation");
      types.annotation(arg.annotation);
    }
    targets.declare(arg.arg, arg);
  }

  private boolean isLexicallyBound(String name) {
    for (Lowering scope = this; scope != null; scope = scope.parent) {
      if (scope.targets.slot(name) != null) return true;
    }
    return false;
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
    if (types != null && named(call.func, "cast")) return expression(types.cast(call));
    if (types != null && named(call.func, "isinstance"))
      throw error(call, "isinstance() is not yet supported");
    var callee = expression(call.func);
    var values = new ArrayList<Expression>();
    var names = new ArrayList<String>();
    var seen = new HashSet<String>();
    // PEG groups *args with positional arguments even when a keyword appeared first.
    // Restore source order before evaluating any argument with side effects.
    var args = items(call.args);
    var keywords = items(call.keywords);
    int i = 0;
    int j = 0;
    while (i < args.size() || j < keywords.size()) {
      if (i == args.size()
          || (j < keywords.size()
              && args.get(i) instanceof ExprTy.Starred
              && at(keywords.get(j)).getCharIndex() < at(args.get(i)).getCharIndex())) {
        var kw = keywords.get(j++);
        if (kw.arg != null && !seen.add(kw.arg)) throw error(kw, "duplicate argument " + kw.arg);
        names.add(kw.arg == null ? "**" : kw.arg);
        values.add(expression(kw.value));
      } else {
        var arg = args.get(i++);
        if (arg instanceof ExprTy.Starred star) {
          names.add("*");
          values.add(expression(star.value));
        } else {
          names.add("");
          values.add(expression(arg));
        }
      }
    }
    if (state.defaultHost()
        && callee instanceof Expression.Predeclared
        && (!args.isEmpty() || (!names.contains("**") && !seen.equals(Set.of("name", "srcs"))))) {
      throw error(call, "expected filegroup(name = ..., srcs = ...)");
    }
    return new Expression.Call(callSite(call), callee, values.toArray(Expression[]::new), names);
  }

  private String string(ExprTy expr) {
    if (expr instanceof ExprTy.Constant literal
        && literal.value.kind == ConstantValue.Kind.CODEPOINTS) {
      return Frontend.stringValue(at(expr), literal.value.getCodePoints().toJavaString());
    }
    throw error(expr, "expected a string literal");
  }

  // A trailing comma requires parentheses in Starlark, even on an unpacking target.
  ExprTy[] tupleElements(ExprTy.Tuple tuple) {
    var text = at(tuple).getCharacters();
    if (text.charAt(text.length() - 1) == ',')
      throw error(tuple, "Trailing comma is allowed only in parenthesized tuples.");
    return tuple.elements;
  }

  Expression[] expressions(ExprTy[] exprs) {
    return items(exprs).stream().map(this::expression).toArray(Expression[]::new);
  }

  private void checkOperator(SourceSection site, OperatorTy op) {
    if (op == OperatorTy.Pow || op == OperatorTy.MatMult) {
      throw new StarException("unsupported operator " + op, site);
    }
  }

  private Expression binary(SourceSection site, OperatorTy op, Expression left, Expression right) {
    checkOperator(site, op);
    return new Expression.Binary(site, op, left, right);
  }

  Expression expression(ExprTy expr) {
    var section = at(expr);
    if (expr instanceof ExprTy.Constant literal) {
      var v = literal.value;
      Object value =
          switch (v.kind) {
            case CODEPOINTS -> Frontend.stringValue(section, v.getCodePoints().toJavaString());
            case BOOLEAN -> v.getBoolean();
            case LONG -> BigInteger.valueOf(v.getLong());
            case BIGINTEGER -> v.getBigInteger();
            case DOUBLE -> {
              if (!Double.isFinite(v.getDouble()))
                throw error(expr, "floating-point literal too large");
              if (section.getCharacters().toString().contains("_"))
                throw error(expr, "underscores are not allowed in numeric literals");
              yield v.getDouble();
            }
            case NONE -> Values.NONE;
            default -> throw unsupported(expr);
          };
      return new Expression.Literal(section, value);
    }
    if (expr instanceof ExprTy.Lambda lambda) {
      if (scope == Scope.BUILD)
        throw error(
            expr,
            "functions may not be defined in BUILD files. You may move the function to a .bzl file"
                + " and load it.");
      return closure(lambda, "lambda", lambda.args, null, lambda.body);
    }
    if (expr instanceof ExprTy.Name name) {
      Integer slot = targets.slot(name.id);
      if (slot != null) return targets.read(section, name.id, slot);
      int depth = 1;
      for (Lowering outer = parent; outer != null; outer = outer.parent, depth++) {
        Integer captured = outer.targets.slot(name.id);
        if (captured != null) return new Expression.Read(section, captured, depth);
      }
      if (state.host.isPredeclared(name.id)) return new Expression.Predeclared(section, name.id);
      if (Values.isBuiltin(name.id) || state.standaloneBuiltin(name.id))
        return new Expression.Literal(section, new Expression.Builtin(name.id));
      throw error(expr, "undefined name: " + name.id);
    }
    if (expr instanceof ExprTy.Attribute attr) {
      if (named(attr.value, "native")
          && !isLexicallyBound("native")
          && scope == Scope.FUNCTION
          && state.host.isPredeclared("native." + attr.attr)) {
        return new Expression.Predeclared(section, "native." + attr.attr);
      }
      // Bazel points missing fields at the dot, including chained and grouped reads.
      int dot = section.getCharEndIndex() - 1;
      var text = source.getCharacters();
      while (dot > section.getCharIndex() && text.charAt(dot) != '.') dot--;
      return new Expression.Attribute(
          source.createSection(dot, 1), expression(attr.value), attr.attr);
    }
    if (expr instanceof ExprTy.Call call) return call(call);
    if (expr instanceof ExprTy.List list)
      return new Expression.Elements(section, expressions(list.elements), false);
    if (expr instanceof ExprTy.Tuple tuple) {
      return new Expression.Elements(section, expressions(tupleElements(tuple)), true);
    }
    if (expr instanceof ExprTy.Dict dict) {
      if (dict.keys != null && Arrays.asList(dict.keys).contains(null)) throw unsupported(dict);
      return new Expression.Elements(section, expressions(dict.values), expressions(dict.keys));
    }
    if (expr instanceof ExprTy.Subscript sub) return Subscripts.lower(this, section, sub);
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
    if (expr instanceof ExprTy.ListComp || expr instanceof ExprTy.DictComp)
      return Comprehensions.lower(this, targets, section, expr);
    throw unsupported(expr);
  }
}
