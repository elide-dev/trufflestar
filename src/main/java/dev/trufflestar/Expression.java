package dev.trufflestar;

import com.oracle.graal.python.pegparser.sst.CmpOpTy;
import com.oracle.graal.python.pegparser.sst.OperatorTy;
import com.oracle.graal.python.pegparser.sst.UnaryOpTy;
import com.oracle.truffle.api.CompilerDirectives.CompilationFinal;
import com.oracle.truffle.api.CompilerDirectives.TruffleBoundary;
import com.oracle.truffle.api.frame.Frame;
import com.oracle.truffle.api.frame.MaterializedFrame;
import com.oracle.truffle.api.frame.VirtualFrame;
import com.oracle.truffle.api.nodes.ExplodeLoop;
import com.oracle.truffle.api.nodes.Node;
import com.oracle.truffle.api.source.SourceSection;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

abstract class Expression extends Node {
  private final SourceSection source;

  Expression(SourceSection source) {
    this.source = source;
  }

  @Override
  public final SourceSection getSourceSection() {
    return source;
  }

  // Unroll fixed child arrays so calls using the virtual frame can be inlined.
  abstract Object execute(VirtualFrame frame);

  static final class Literal extends Expression {
    private final Object value;

    Literal(SourceSection source, Object value) {
      super(source);
      this.value = value;
    }

    @Override
    Object execute(VirtualFrame frame) {
      return value;
    }
  }

  static final class Read extends Expression {
    private final int slot;
    private final int depth;

    Read(SourceSection source, int slot, int depth) {
      super(source);
      this.slot = slot;
      this.depth = depth;
    }

    @Override
    @ExplodeLoop
    Object execute(VirtualFrame frame) {
      Frame scope = frame;
      for (int i = 0; i < depth; i++) scope = (MaterializedFrame) scope.getArguments()[0];
      Object value = scope.getValue(slot);
      if (value == null) throw new StarException("read before assignment", this);
      return value;
    }
  }

  static final class Predeclared extends Expression {
    private final String name;

    Predeclared(SourceSection source, String name) {
      super(source);
      this.name = name;
    }

    @Override
    Object execute(VirtualFrame frame) {
      var state = StarLanguage.MODULES.get(this);
      return state.invoke(this, () -> state.host.predeclared(name));
    }
  }

  static final class Elements extends Expression {
    @Children private final Expression[] items;
    @Children private final Expression[] keys;

    private final boolean tuple;

    Elements(SourceSection source, Expression[] items, boolean tuple) {
      super(source);
      this.items = items;
      this.keys = null;
      this.tuple = tuple;
    }

    Elements(SourceSection source, Expression[] items, Expression[] keys) {
      super(source);
      this.items = items;
      this.keys = keys;
      this.tuple = false;
    }

    @Override
    @ExplodeLoop
    Object execute(VirtualFrame frame) {
      var result = new ArrayList<>(items.length);
      var evaluatedKeys = new ArrayList<>(keys == null ? 0 : keys.length);
      for (int i = 0; i < items.length; i++) {
        if (keys != null) evaluatedKeys.add(keys[i].execute(frame));
        result.add(items[i].execute(frame));
      }
      if (keys != null) return Values.dict(evaluatedKeys, result, this);
      return tuple ? Values.tuple(result, this) : Values.list(result);
    }
  }

  static final class Unary extends Expression {
    private final UnaryOpTy op;
    @Child private Expression arg;

    Unary(SourceSection source, UnaryOpTy op, Expression arg) {
      super(source);
      this.op = op;
      this.arg = arg;
    }

    @Override
    Object execute(VirtualFrame frame) {
      return Values.unary(op, arg.execute(frame), this);
    }
  }

  static final class Binary extends Expression {
    private final OperatorTy op;
    @Child private Expression left;
    @Child private Expression right;

    Binary(SourceSection source, OperatorTy op, Expression left, Expression right) {
      super(source);
      this.op = op;
      this.left = left;
      this.right = right;
    }

    @Override
    Object execute(VirtualFrame frame) {
      return apply(op, left.execute(frame), right.execute(frame), this);
    }

    // Only ordinary lexical reads and literals are invariant here. A predeclared
    // name can call the host, and another comprehension read may be the index itself.
    Object fixedAddend(VirtualFrame frame, Targets.SlotBinding index) {
      if (op != OperatorTy.Add) return null;
      Expression fixed = index.binds(left) ? right : index.binds(right) ? left : null;
      return fixed instanceof Literal || fixed instanceof Read ? fixed.execute(frame) : null;
    }

    static Object apply(OperatorTy op, Object a, Object b, Node at) {
      if (op == OperatorTy.Add || op == OperatorTy.BitOr) {
        String symbol = op == OperatorTy.Add ? "+" : "|";
        if (a instanceof StarlarkEngine.HostValue x)
          return StarLanguage.MODULES.get(at).combine(at, symbol, x, b, true);
        if (b instanceof StarlarkEngine.HostValue y)
          return StarLanguage.MODULES.get(at).combine(at, symbol, y, a, false);
      }
      return Values.binary(op, a, b, at);
    }
  }

  static final class Compare extends Expression {
    private final CmpOpTy op;
    @Child private Expression left;
    @Child private Expression right;

    Compare(SourceSection source, CmpOpTy op, Expression left, Expression right) {
      super(source);
      this.op = op;
      this.left = left;
      this.right = right;
    }

    @Override
    Object execute(VirtualFrame frame) {
      return Values.compare(op, left.execute(frame), right.execute(frame), this);
    }
  }

  static final class Condition extends Expression {
    @Child private Expression test;
    @Child private Expression yes;
    @Child private Expression no;

    Condition(SourceSection source, Expression test, Expression yes, Expression no) {
      super(source);
      this.test = test;
      this.yes = yes;
      this.no = no;
    }

    @Override
    Object execute(VirtualFrame frame) {
      return Values.truth(test.execute(frame)) ? yes.execute(frame) : no.execute(frame);
    }
  }

  static final class Logical extends Expression {
    @Children private final Expression[] terms;
    private final boolean and;

    Logical(SourceSection source, boolean and, Expression[] terms) {
      super(source);
      this.and = and;
      this.terms = terms;
    }

    @Override
    @ExplodeLoop
    Object execute(VirtualFrame frame) {
      Object value = Values.NONE;
      for (var term : terms) {
        value = term.execute(frame);
        if (Values.truth(value) != and) break;
      }
      return value;
    }
  }

  static final class Attribute extends Expression {
    @Child private Expression receiver;
    private final String name;

    Attribute(SourceSection source, Expression receiver, String name) {
      super(source);
      this.receiver = receiver;
      this.name = name;
    }

    @Override
    Object execute(VirtualFrame frame) {
      var value = receiver.execute(frame);
      if (value instanceof StarlarkEngine.HostValue host)
        return StarLanguage.MODULES.get(this).invoke(this, () -> host.attribute(name));
      return BoundMethod.bind(value, name, this);
    }
  }

  // Reads bind the original receiver once. Distinct reads produce distinct method objects.
  static final class BoundMethod {
    private static final Set<String> STRINGS =
        Set.of(
            "capitalize",
            "count",
            "elems",
            "endswith",
            "find",
            "format",
            "index",
            "isalnum",
            "isalpha",
            "isdigit",
            "islower",
            "isspace",
            "istitle",
            "isupper",
            "join",
            "lower",
            "lstrip",
            "partition",
            "removeprefix",
            "removesuffix",
            "replace",
            "rfind",
            "rindex",
            "rpartition",
            "rsplit",
            "rstrip",
            "split",
            "splitlines",
            "startswith",
            "strip",
            "title",
            "upper");
    private static final Set<String> LISTS =
        Set.of("append", "clear", "extend", "index", "insert", "pop", "remove");
    private static final Set<String> DICTS =
        Set.of("clear", "get", "items", "keys", "pop", "popitem", "setdefault", "update", "values");

    private final Object receiver;
    private final String name;

    private BoundMethod(Object receiver, String name) {
      this.receiver = receiver;
      this.name = name;
    }

    Object receiver() {
      return receiver;
    }

    String name() {
      return name;
    }

    static Set<String> names(Object value) {
      if (value instanceof Standalone.Struct struct) return struct.fields().keySet();
      if (value instanceof Standalone.Depset) return Set.of("to_list");
      if (value instanceof SetValue) return SetValue.METHODS;
      if (value instanceof String) return STRINGS;
      if (value instanceof List<?>) return LISTS;
      if (value instanceof Map<?, ?>) return DICTS;
      return Set.of();
    }

    @TruffleBoundary(transferToInterpreterOnException = false)
    static Object bind(Object value, String name, Node site) {
      if (value instanceof Standalone.Struct struct && struct.fields().containsKey(name))
        return struct.fields().get(name);
      if (names(value).contains(name)) return new BoundMethod(value, name);
      // A host can expose additional methods and native spelling suggestions.
      if (value instanceof String || value instanceof List<?> || value instanceof Map<?, ?>)
        return StarLanguage.MODULES.get(site).bindHostMethod(site, value, name);
      throw new StarException(
          "'" + Values.type(value) + "' value has no field or method '" + name + "'", site);
    }
  }

  record Builtin(String name) {}

  static final class Call extends Expression {
    @Child private Expression callee;
    @Child private FunctionCallNode invoke = FunctionCallNodeGen.create();
    @Children private final Expression[] values;

    @CompilationFinal(dimensions = 1)
    private final String[] names;

    private final boolean positionalOnly;

    Call(SourceSection source, Expression callee, Expression[] values, List<String> names) {
      super(source);
      this.callee = callee;
      this.values = values;
      this.names = names.toArray(String[]::new);
      this.positionalOnly = names.stream().allMatch(String::isEmpty);
    }

    @TruffleBoundary
    private StarException notCallable(Object fn) {
      return new StarException("'" + Values.type(fn) + "' object is not callable", this);
    }

    private static final class Arguments {
      final List<Object> args = new ArrayList<>();
      final LinkedHashMap<String, Object> kwargs = new LinkedHashMap<>();

      @TruffleBoundary
      static Arguments create() {
        return new Arguments();
      }

      @TruffleBoundary(transferToInterpreterOnException = false)
      void add(String name, Object arg, Node site) {
        switch (name) {
          case "" -> args.add(arg);
          case "*" -> args.addAll(Values.iterable(arg, site));
          case "**" -> {
            if (!(arg instanceof java.util.Map<?, ?> map))
              throw new StarException("** requires a dict", site);
            for (var entry : map.entrySet()) {
              if (!(entry.getKey() instanceof String key))
                throw new StarException("keywords must be strings", site);
              if (kwargs.put(key, entry.getValue()) != null)
                throw new StarException("duplicate keyword " + key, site);
            }
          }
          default -> {
            if (kwargs.put(name, arg) != null)
              throw new StarException("duplicate keyword " + name, site);
          }
        }
      }
    }

    @Override
    @ExplodeLoop
    Object execute(VirtualFrame frame) {
      var fn = callee.execute(frame);
      if (positionalOnly
          && fn instanceof Statement.Function function
          && function.signature().acceptsExactPositional(values.length)) {
        // Reserve argument zero for the lexical parent. Evaluate before entering the callee.
        Object[] slots = new Object[values.length + 1];
        for (int i = 0; i < values.length; i++) slots[i + 1] = values[i].execute(frame);
        return callFunction(function, slots);
      }
      var arguments = Arguments.create();
      for (int i = 0; i < values.length; i++) {
        arguments.add(names[i], values[i].execute(frame), this);
      }
      var args = arguments.args;
      var kwargs = arguments.kwargs;
      return dispatch(fn, args, kwargs);
    }

    Object dispatch(Object fn, List<Object> args, Map<String, Object> kwargs) {
      if (fn instanceof BoundMethod method)
        return Values.method(method.receiver(), method.name(), args, kwargs, this);
      if (fn instanceof Builtin builtin) return Values.builtin(builtin.name(), args, kwargs, this);
      if (fn instanceof StarlarkEngine.Callable callback)
        return StarLanguage.MODULES.get(this).call(this, callback, args, kwargs);
      if (!(fn instanceof Statement.Function function)) throw notCallable(fn);
      var slots = function.signature().bind(args, kwargs, function.defaults(), this);
      return callFunction(function, slots);
    }

    private Object callFunction(Statement.Function function, Object[] slots) {
      slots[0] = function.enclosing();
      var state = StarLanguage.MODULES.get(this);
      state.enterFunction(function, this);
      try {
        return invoke.execute(function.target(), slots);
      } finally {
        state.leaveFunction();
      }
    }
  }
}
