package dev.trufflestar.bazel;

import com.google.devtools.build.lib.cmdline.Label;
import dev.trufflestar.StarlarkEngine;
import dev.trufflestar.StarlarkEngine.HostException;
import java.math.BigInteger;
import java.util.List;
import java.util.Map;
import net.starlark.java.eval.Dict;
import net.starlark.java.eval.EvalException;
import net.starlark.java.eval.GuardedValue;
import net.starlark.java.eval.HasBinary;
import net.starlark.java.eval.Module;
import net.starlark.java.eval.Mutability;
import net.starlark.java.eval.Starlark;
import net.starlark.java.eval.StarlarkCallable;
import net.starlark.java.eval.StarlarkInt;
import net.starlark.java.eval.StarlarkList;
import net.starlark.java.eval.StarlarkThread;
import net.starlark.java.eval.Tuple;
import net.starlark.java.syntax.Location;
import net.starlark.java.syntax.TokenKind;

/** Experimental BUILD execution hook. Bazel owns the package, thread and resolved .bzl modules. */
public final class BazelBuildEvaluator implements StarlarkEngine.Host {
  // Installed by the native daemon before Bazel starts any package loading threads.
  static StarlarkEngine.BuildCache buildCache;

  private final Module module;
  private final StarlarkThread thread;
  private final Map<String, Module> loaded;

  private BazelBuildEvaluator(Module module, StarlarkThread thread, Map<String, Module> loaded) {
    this.module = module;
    this.thread = thread;
    this.loaded = loaded;
  }

  /** Evaluate once. A failed host call may already have modified the package builder. */
  public static void execute(
      String file, String source, Module module, StarlarkThread thread, Map<String, Module> loaded)
      throws EvalException, InterruptedException {
    try {
      var host = new BazelBuildEvaluator(module, thread, loaded);
      if (buildCache == null) {
        StarlarkEngine.execute(file, source, host);
      } else {
        buildCache.execute(file, source, module.getPredeclaredBindings().keySet(), host);
      }
    } catch (StarlarkEngine.EvaluationException error) {
      if (error.getCause() instanceof HostException host
          && host.getCause() instanceof EvalException original) {
        throw original;
      }
      var location =
          error.location() == null ? Location.fromFile(file) : location(error.location());
      throw new EvalException(error.getMessage(), error)
          .withCallStack(
              List.of(StarlarkThread.callStackEntry(StarlarkThread.TOP_LEVEL, location)));
    }
  }

  private static Location location(StarlarkEngine.Location site) {
    return Location.fromFileLineColumn(site.file(), site.line(), site.column());
  }

  @Override
  public long maxSteps() {
    return Math.max(0L, thread.getMaxExecutionSteps() - thread.getExecutedSteps());
  }

  @Override
  public void recordSteps(long count) {
    thread.incrementExecutedSteps(count);
  }

  @Override
  public boolean isPredeclared(String name) {
    return module.getPredeclared(name) != null;
  }

  private Object lookup(String name) throws HostException {
    Object value = module.getPredeclared(name);
    if (value == null) throw new HostException("undefined name: " + name);
    if (value instanceof GuardedValue guard) {
      throw new HostException(guard.getErrorFromAttemptingAccess(name));
    }
    return value;
  }

  @Override
  public Object predeclared(String name) throws HostException {
    return binding(lookup(name));
  }

  @Override
  public Object importSymbol(String file, String label, String symbol) throws HostException {
    Module dependency = loaded.get(label);
    if (dependency == null) throw new HostException("no loaded module for " + label);
    Object value = dependency.getGlobal(symbol);
    if (value == null || symbol.startsWith("_")) {
      throw new HostException(label + " does not export " + symbol);
    }
    return binding(value);
  }

  private Object binding(Object value) throws HostException {
    if (value instanceof StarlarkCallable
        || Starlark.getSelfCallMethod(thread.getSemantics(), value.getClass()) != null) {
      return (StarlarkEngine.Callable) (args, kwargs, site) -> invoke(value, args, kwargs, site);
    }
    return value;
  }

  @Override
  public Object call(
      String name, List<Object> args, Map<String, Object> kwargs, StarlarkEngine.Location site)
      throws HostException, InterruptedException {
    return invoke(lookup(name), args, kwargs, site);
  }

  private Object invoke(
      Object fn, List<Object> args, Map<String, Object> kwargs, StarlarkEngine.Location site)
      throws HostException, InterruptedException {
    // StarlarkThread.getCallerLocation() requires a frame below the host function.
    var caller =
        new StarlarkCallable() {
          @Override
          public String getName() {
            return StarlarkThread.TOP_LEVEL;
          }

          @Override
          public Location getLocation() {
            return location(site);
          }

          @Override
          public Object call(StarlarkThread current, Tuple unused, Dict<String, Object> ignored)
              throws EvalException, InterruptedException {
            return Starlark.call(current, fn, args, kwargs);
          }
        };
    try {
      return Starlark.call(thread, caller, List.of(), Map.of());
    } catch (EvalException e) {
      throw new HostException(e.getMessage(), e);
    }
  }

  // A label has already been resolved in its owner's repository mapping. Keep the exact
  // object, including non-visible repositories and their original diagnostics.
  private final class LabelValue implements StarlarkEngine.HostValue {
    private final Label value;

    LabelValue(Label value) {
      this.value = value;
    }

    @Override
    public String typeName() {
      return Starlark.type(value);
    }

    @Override
    public boolean truth() {
      return value.truth();
    }

    @Override
    public boolean isHashable() {
      return true;
    }

    @Override
    public boolean equals(Object other) {
      return other instanceof LabelValue label && value.equals(label.value);
    }

    @Override
    public int hashCode() {
      return value.hashCode();
    }

    @Override
    public String render(boolean repr) {
      return repr ? Starlark.repr(value) : Starlark.str(value, thread.getSemantics());
    }

    @Override
    public Object combine(String operator, Object other, boolean thisLeft) throws HostException {
      String left = thisLeft ? typeName() : Starlark.type(other);
      String right = thisLeft ? Starlark.type(other) : typeName();
      throw new HostException(
          "unsupported binary operation: " + left + " " + operator + " " + right);
    }
  }

  // Keep select() unresolved until Bazel's analysis phase. Depending on HasBinary here
  // avoids a dependency cycle back into the packages target that owns SelectorList.
  private final class Selector implements StarlarkEngine.HostValue {
    private final HasBinary value;

    Selector(HasBinary value) {
      this.value = value;
    }

    @Override
    public String typeName() {
      return Starlark.type(value);
    }

    @Override
    public boolean truth() {
      return value.truth();
    }

    @Override
    public Object combine(String operator, Object other, boolean thisLeft) throws HostException {
      try {
        TokenKind op = operator.equals("+") ? TokenKind.PLUS : TokenKind.PIPE;
        Object result = value.binaryOp(op, other, thisLeft);
        if (result == null) throw new HostException("unsupported select operator " + operator);
        return binding(result);
      } catch (EvalException e) {
        throw new HostException(e.getMessage(), e);
      }
    }
  }

  @Override
  public Object toHost(Object value, boolean frozen) throws HostException {
    if (value instanceof LabelValue label) return label.value;
    if (value instanceof Selector selector) return selector.value;
    if (value == null) return Starlark.NONE;
    if (value instanceof String || value instanceof Boolean) return value;
    if (value instanceof BigInteger number) return StarlarkInt.of(number);
    if (value instanceof StarlarkEngine.Tuple tuple) return Tuple.copyOf(tuple.items());
    var mu = frozen ? null : thread.mutability();
    if (value instanceof List<?> list) return StarlarkList.copyOf(mu, list);
    if (value instanceof Map<?, ?> dict) return Dict.copyOf(mu, dict);
    throw new HostException("cannot pass to Bazel: " + value.getClass().getName());
  }

  @Override
  public void setIterating(Object container, boolean active) {
    if (container instanceof Mutability.Freezable value) value.updateIteratorCount(active ? 1 : -1);
  }

  @Override
  public boolean shareContainer(Object value) {
    // Bazel enforces the original container's mutability, including frozen .bzl exports.
    return true;
  }

  @Override
  public List<?> tupleItems(Object value) {
    return value instanceof Tuple tuple ? tuple : null;
  }

  @Override
  public Object fromHost(Object value) throws HostException {
    if (value instanceof StarlarkEngine.Callable) return value;
    if (value instanceof Label label) return new LabelValue(label);
    if (value instanceof HasBinary binary && Starlark.type(value).equals("select"))
      return new Selector(binary);
    if (value == Starlark.NONE) return null;
    if (value instanceof String || value instanceof Boolean) return value;
    if (value instanceof StarlarkInt number) return number.toBigInteger();
    if (value instanceof Tuple || value instanceof StarlarkList<?> || value instanceof Dict<?, ?>)
      return value;
    throw new HostException("unsupported Bazel value: " + Starlark.type(value));
  }
}
