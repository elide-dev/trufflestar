package dev.trufflestar;

import com.oracle.graal.python.pegparser.sst.*;
import java.util.HashSet;

/**
 * Bazel 9.4 parses unchecked annotations as ordinary Starlark expressions plus ellipsis. Check the
 * PEG tree for Python-only syntax without resolving names, invoking a host, or creating nodes that
 * could execute the annotation.
 */
final class TypeSyntax {
  private final Lowering lowering;

  TypeSyntax(Lowering lowering) {
    this.lowering = lowering;
  }

  void parameters(TypeParamTy[] parameters) {
    if (parameters == null || parameters.length == 0) return;
    var seen = new HashSet<String>();
    for (var parameter : parameters) {
      if (!(parameter instanceof TypeParamTy.TypeVar type)
          || type.bound != null
          || type.defaultValue != null)
        throw lowering.error(parameter, "expected a type parameter name");
      if (!seen.add(type.name))
        throw lowering.error(parameter, "duplicate type parameter " + type.name);
    }
  }

  ExprTy cast(ExprTy.Call call) {
    if (call.args == null
        || call.args.length != 2
        || (call.keywords != null && call.keywords.length > 0)
        || call.args[0] instanceof ExprTy.Starred
        || call.args[1] instanceof ExprTy.Starred)
      throw lowering.error(call, "expected cast(type, value)");
    annotation(call.args[0]);
    return call.args[1];
  }

  private void expressions(ExprTy[] terms) {
    if (terms != null) for (var term : terms) annotation(term);
  }

  private void clauses(ComprehensionTy[] clauses) {
    for (var clause : clauses) {
      if (clause.isAsync) throw lowering.unsupported(clause);
      annotation(clause.target);
      annotation(clause.iter);
      expressions(clause.ifs);
    }
  }

  void annotation(ExprTy type) {
    switch (type) {
      case null -> {}
      case ExprTy.Name name -> {}
      case ExprTy.Constant c -> {
        if (c.value.kind == ConstantValue.Kind.COMPLEX) throw lowering.unsupported(c);
      }
      case ExprTy.Attribute attr -> annotation(attr.value);
      case ExprTy.Tuple tuple -> expressions(lowering.tupleElements(tuple));
      case ExprTy.List list -> expressions(list.elements);
      case ExprTy.Dict dict -> {
        if (dict.keys != null)
          for (var key : dict.keys) {
            if (key == null) throw lowering.unsupported(dict);
            annotation(key);
          }
        expressions(dict.values);
      }
      case ExprTy.Subscript index -> {
        annotation(index.value);
        annotation(index.slice);
      }
      case ExprTy.Slice slice -> {
        annotation(slice.lower);
        annotation(slice.upper);
        annotation(slice.step);
      }
      case ExprTy.BinOp op -> {
        if (op.op == OperatorTy.Pow || op.op == OperatorTy.MatMult) throw lowering.unsupported(op);
        annotation(op.left);
        annotation(op.right);
      }
      case ExprTy.UnaryOp op -> annotation(op.operand);
      case ExprTy.BoolOp op -> expressions(op.values);
      case ExprTy.Compare cmp -> {
        if (cmp.ops.length != 1 || cmp.ops[0] == CmpOpTy.Is || cmp.ops[0] == CmpOpTy.IsNot)
          throw lowering.unsupported(cmp);
        annotation(cmp.left);
        expressions(cmp.comparators);
      }
      case ExprTy.IfExp choice -> {
        annotation(choice.test);
        annotation(choice.body);
        annotation(choice.orElse);
      }
      case ExprTy.Call call -> {
        if (call.func instanceof ExprTy.Name name && name.id.equals("cast")) {
          annotation(cast(call));
          return;
        }
        annotation(call.func);
        if (call.args != null)
          for (var arg : call.args)
            annotation(arg instanceof ExprTy.Starred star ? star.value : arg);
        if (call.keywords != null) for (var kw : call.keywords) annotation(kw.value);
      }
      case ExprTy.Lambda lambda -> {
        if (lambda.args.posOnlyArgs != null && lambda.args.posOnlyArgs.length > 0)
          throw lowering.unsupported(lambda);
        expressions(lambda.args.defaults);
        expressions(lambda.args.kwDefaults);
        annotation(lambda.body);
      }
      case ExprTy.ListComp list -> {
        annotation(list.element);
        clauses(list.generators);
      }
      case ExprTy.DictComp dict -> {
        annotation(dict.key);
        annotation(dict.value);
        clauses(dict.generators);
      }
      default -> throw lowering.unsupported(type);
    }
  }
}
