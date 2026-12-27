package dev.trufflestar.bazel;

import com.google.devtools.build.lib.cmdline.Label;
import dev.trufflestar.StarlarkEngine;
import dev.trufflestar.StarlarkEngine.HostException;
import java.math.BigInteger;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.starlark.java.eval.Dict;
import net.starlark.java.eval.EvalException;
import net.starlark.java.eval.GuardedValue;
import net.starlark.java.eval.HasBinary;
import net.starlark.java.eval.Module;
import net.starlark.java.eval.Mutability;
import net.starlark.java.eval.Starlark;
import net.starlark.java.eval.StarlarkCallable;
import net.starlark.java.eval.StarlarkFloat;
import net.starlark.java.eval.StarlarkInt;
import net.starlark.java.eval.StarlarkList;
import net.starlark.java.eval.StarlarkSet;
import net.starlark.java.eval.StarlarkThread;
import net.starlark.java.eval.StarlarkValue;
import net.starlark.java.eval.Structure;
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
      if (buildCache != null) {
        buildCache.execute(file, source, module.getPredeclaredBindings().keySet(), host);
      } else if (Boolean.getBoolean("trufflestar.constrainPackage")) {
        // Batch and JVM overlay runs have no daemon-owned engine.
        try (var cache = StarlarkEngine.BuildCache.constrained(1)) {
          cache.execute(file, source, module.getPredeclaredBindings().keySet(), host);
        }
      } else {
        StarlarkEngine.execute(file, source, host);
      }
      if (Boolean.getBoolean("trufflestar.constrainPackage")
          && Boolean.getBoolean("trufflestar.trace")) {
        System.err.println("TruffleStar constrained BUILD context " + file);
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
    // Bazel's constructor honors the current thread's --experimental_enable_starlark_set flag.
    return name.equals("set") || module.getPredeclared(name) != null;
  }

  private Object lookup(String name) throws HostException {
    Object value = module.getPredeclared(name);
    if (value == null && name.equals("set")) return builtin(name);
    if (value == null) throw new HostException("undefined name: " + name);
    if (value instanceof GuardedValue guard) {
      throw new HostException(guard.getErrorFromAttemptingAccess(name));
    }
    return value;
  }

  @Override
  public Object predeclared(String name) throws HostException {
    return lookup(name);
  }

  @Override
  public Object importSymbol(String file, String label, String symbol) throws HostException {
    Module dependency = loaded.get(label);
    if (dependency == null) throw new HostException("no loaded module for " + label);
    Object value = dependency.getGlobal(symbol);
    if (value == null || symbol.startsWith("_")) {
      throw new HostException(label + " does not export " + symbol);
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

  // Only Starlark-visible fields and methods are accessible. A failed lookup has no
  // Bazel call frame, so let the guest attach its dot location to the diagnostic.
  private Object attribute(Object value, String name, Object fallback)
      throws HostException, InterruptedException {
    try {
      return Starlark.getattr(thread.mutability(), thread.getSemantics(), value, name, fallback);
    } catch (EvalException e) {
      throw new HostException(e.getMessage());
    }
  }

  @Override
  public Object builtin(String name) throws HostException {
    Object value = Starlark.UNIVERSE.get(name);
    if (!(value instanceof StarlarkCallable)) throw new HostException("unknown builtin " + name);
    return value;
  }

  @Override
  public Object bindMethod(Object receiver, String name)
      throws HostException, InterruptedException {
    return attribute(receiver, name, null);
  }

  // Retain the original value, including owner mappings, provider identity and depset order.
  // Depend on Starlark interfaces to avoid a cycle with Bazel's packages target.
  private class BazelValue implements StarlarkEngine.HostValue {
    final StarlarkValue value;

    BazelValue(StarlarkValue value) {
      this.value = value;
    }

    @Override
    public Object attribute(String name) throws HostException, InterruptedException {
      return BazelBuildEvaluator.this.attribute(value, name, null);
    }

    @Override
    public Collection<String> attributeNames() {
      return Starlark.dir(thread.mutability(), thread.getSemantics(), value);
    }

    @Override
    public boolean hasAttribute(String name) throws HostException {
      try {
        return Starlark.hasattr(thread.getSemantics(), value, name);
      } catch (EvalException e) {
        throw new HostException(e.getMessage());
      }
    }

    @Override
    public Object attributeOrMissing(String name, Object missing)
        throws HostException, InterruptedException {
      return BazelBuildEvaluator.this.attribute(value, name, missing);
    }

    @Override
    public Collection<String> mutableFieldNames() {
      // User structs and Starlark provider instances have plain data fields. Do not
      // enumerate computed properties of other native values or flatten a depset.
      if (value instanceof Structure data && typeName().equals("struct") && !value.isImmutable())
        return data.getFieldNames();
      return List.of();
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
      try {
        Starlark.checkHashable(value);
        return true;
      } catch (EvalException unhashable) {
        return false;
      }
    }

    @Override
    public boolean equals(Object other) {
      return other instanceof BazelValue nativeValue && value.equals(nativeValue.value);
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
      if (value instanceof HasBinary binary) {
        try {
          TokenKind op = operator.equals("+") ? TokenKind.PLUS : TokenKind.PIPE;
          Object result = binary.binaryOp(op, other, thisLeft);
          if (result != null) return result;
        } catch (EvalException e) {
          throw new HostException(e.getMessage());
        }
      }
      String left = thisLeft ? typeName() : Starlark.type(other);
      String right = thisLeft ? Starlark.type(other) : typeName();
      throw new HostException(
          "unsupported binary operation: " + left + " " + operator + " " + right);
    }
  }

  private final class BazelCallable extends BazelValue implements StarlarkEngine.Callable {
    BazelCallable(StarlarkValue value) {
      super(value);
    }

    @Override
    public Object call(List<Object> args, Map<String, Object> kwargs, StarlarkEngine.Location site)
        throws HostException, InterruptedException {
      return invoke(value, args, kwargs, site);
    }
  }

  @Override
  public Object range(StarlarkEngine.Range r) throws HostException, InterruptedException {
    try {
      return Starlark.positionalOnlyCall(
          thread,
          (StarlarkCallable) Starlark.UNIVERSE.get("range"),
          new Object[] {
            StarlarkInt.of(r.start()), StarlarkInt.of(r.stop()), StarlarkInt.of(r.step())
          });
    } catch (EvalException ex) {
      throw new HostException(ex.getMessage(), ex);
    }
  }

  @Override
  public Object toHost(Object value, boolean frozen) throws HostException {
    if (value instanceof BazelValue nativeValue) return nativeValue.value;
    if (value == null) return Starlark.NONE;
    if (value instanceof String || value instanceof Boolean) return value;
    if (value instanceof BigInteger number) return StarlarkInt.of(number);
    if (value instanceof Double number) return StarlarkFloat.of(number);
    if (value instanceof StarlarkEngine.Tuple tuple) return Tuple.copyOf(tuple.items());
    var mu = frozen ? null : thread.mutability();
    if (value instanceof List<?> list) return StarlarkList.copyOf(mu, list);
    if (value instanceof Map<?, ?> dict) return Dict.copyOf(mu, dict);
    if (value instanceof Set<?> set) {
      try {
        return StarlarkSet.checkedCopyOf(mu, set);
      } catch (EvalException e) {
        throw new HostException(e.getMessage());
      }
    }
    throw new HostException("cannot pass to Bazel: " + value.getClass().getName());
  }

  @Override
  public StarlarkEngine.PendingContainer beginContainer(boolean list, boolean frozen) {
    // A frozen recursive container cannot be initialized with copyOf. Give it a private
    // mutability and close that token before exposing the completed graph to a callback.
    var mu = frozen ? Mutability.create("frozen guest container") : thread.mutability();
    Object target = list ? StarlarkList.newList(mu) : Dict.of(mu);
    return new StarlarkEngine.PendingContainer(
        target,
        contents -> {
          try {
            updateContainer(target, contents);
          } finally {
            if (frozen) mu.close();
          }
        });
  }

  @Override
  public boolean isFrozen(Object container) {
    return container instanceof Mutability.Freezable value && value.mutability().isFrozen();
  }

  @Override
  @SuppressWarnings("unchecked")
  public void updateContainer(Object container, Object contents) throws HostException {
    try {
      if (container instanceof StarlarkList<?> list && contents instanceof List<?> items) {
        Starlark.checkMutable(list);
        list.clearElements();
        ((StarlarkList<Object>) list).addElements(items);
      } else if (container instanceof Dict<?, ?> dict && contents instanceof Map<?, ?> entries) {
        Starlark.checkMutable(dict);
        for (Object key : entries.keySet()) Starlark.checkHashable(key);
        dict.clearEntries();
        ((Dict<Object, Object>) dict).putEntries(entries);
      } else if (container instanceof StarlarkSet<?> set && contents instanceof Set<?> elements) {
        Starlark.checkMutable(set);
        for (Object item : elements) Starlark.checkHashable(item);
        set.clearElements();
        for (Object item : elements) ((StarlarkSet<Object>) set).addElement(item);
      } else {
        throw new HostException("unsupported Bazel container update");
      }
    } catch (EvalException e) {
      // This is a guest write. Its source location belongs to the guest mutation site.
      throw new HostException(e.getMessage());
    }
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
    if (value == Starlark.NONE) return null;
    if (value instanceof String || value instanceof Boolean) return value;
    if (value instanceof net.starlark.java.eval.Sequence<?>
        && Starlark.type(value).equals("range")) {
      // RangeList is package-private in Bazel 9.4.0. Its repr preserves the exact stop
      // even for empty and non-divisible ranges. Iteration loses that information.
      String repr = Starlark.repr(value);
      String[] parts = repr.substring("range(".length(), repr.length() - 1).split(", ");
      return new StarlarkEngine.Range(
          Integer.parseInt(parts[0]),
          Integer.parseInt(parts[1]),
          parts.length == 2 ? 1 : Integer.parseInt(parts[2]));
    }
    if (value instanceof StarlarkInt number) return number.toBigInteger();
    if (value instanceof StarlarkFloat number) return number.toDouble();
    if (value instanceof Tuple
        || value instanceof StarlarkList<?>
        || value instanceof Dict<?, ?>
        || value instanceof StarlarkSet<?>) return value;
    if (value instanceof StarlarkValue nativeValue) {
      if (value instanceof StarlarkCallable
          || Starlark.getSelfCallMethod(thread.getSemantics(), value.getClass()) != null)
        return new BazelCallable(nativeValue);
      if (value instanceof Label
          || value instanceof Structure
          || Starlark.type(value).equals("depset")
          || (value instanceof HasBinary && Starlark.type(value).equals("select")))
        return new BazelValue(nativeValue);
    }
    throw new HostException("unsupported Bazel value: " + Starlark.type(value));
  }
}
