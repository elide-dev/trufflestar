package dev.trufflestar;

import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.graalvm.polyglot.Context;
import org.graalvm.polyglot.Engine;
import org.graalvm.polyglot.EnvironmentAccess;
import org.graalvm.polyglot.HostAccess;
import org.graalvm.polyglot.PolyglotAccess;
import org.graalvm.polyglot.PolyglotException;
import org.graalvm.polyglot.SandboxPolicy;
import org.graalvm.polyglot.Source;
import org.graalvm.polyglot.io.IOAccess;

/** Synchronous embedding API. The caller owns dependency discovery and all build side effects. */
public final class StarlarkEngine {
  private StarlarkEngine() {}

  /** Immutable range descriptor. The host never needs to materialize its elements. */
  public record Range(int start, int stop, int step) {
    public Range {
      if (step == 0) throw new IllegalArgumentException("zero range stride");
    }
  }

  /** One-based coordinates. Calls point to the opening parenthesis. */
  public record Location(String file, int line, int column) {}

  /** A stable, unique module identity and its complete contents for one execution. */
  public record ModuleSource(String file, String source) {
    public ModuleSource {
      Objects.requireNonNull(file);
      Objects.requireNonNull(source);
      if (!file.endsWith(".bzl")) throw new IllegalArgumentException("expected .bzl module");
    }
  }

  /** An immutable sequence distinct from a list. Host-side None elements are null. */
  public record Tuple(List<?> items) {
    public Tuple {
      items = Collections.unmodifiableList(new ArrayList<>(items));
    }
  }

  /** A list or dictionary whose identity is needed before its contents are available. */
  public record PendingContainer(Object value, Initializer initializer) {
    @FunctionalInterface
    public interface Initializer {
      void fill(Object contents) throws HostException;
    }
  }

  /** A build-system value whose representation and combination rules stay inside the host. */
  public interface HostValue {
    String typeName();

    boolean truth();

    /** Read a Starlark field or bound method in the host's own representation. */
    default Object attribute(String name) throws HostException, InterruptedException {
      throw new HostException("'" + typeName() + "' value has no field or method '" + name + "'");
    }

    /** Starlark-visible attributes and methods, including computed fields. */
    default Collection<String> attributeNames() {
      return List.of();
    }

    default boolean hasAttribute(String name) throws HostException, InterruptedException {
      return attributeNames().contains(name);
    }

    /** Return the exact marker for a missing field, without swallowing lookup errors. */
    default Object attributeOrMissing(String name, Object missing)
        throws HostException, InterruptedException {
      return hasAttribute(name) ? attribute(name) : missing;
    }

    /** Plain data fields that may contain aliases to mutable arguments after a host call. */
    default Collection<String> mutableFieldNames() {
      return List.of();
    }

    /** Dictionary keys must provide stable value equality and hashing. */
    default boolean isHashable() {
      return false;
    }

    /** Return the host's str or repr, or null if the value cannot be rendered. */
    default String render(boolean repr) {
      return null;
    }

    /**
     * Combine with + or | in source order. The other operand uses the same types as call arguments.
     */
    Object combine(String operator, Object other, boolean thisLeft) throws HostException;
  }

  @FunctionalInterface
  public interface Callable {
    Object call(List<Object> args, Map<String, Object> kwargs, Location location)
        throws HostException, InterruptedException;
  }

  /**
   * A host may provide strings, BigInteger, Double, booleans, null (None), tuples, lists, maps,
   * sets, callables and host values. Calls run on the invoking thread. Argument lists and keyword
   * maps are read-only. Guest-created lists, dictionaries and sets inside them can be mutated
   * during the call. Successful calls publish those changes to all aliases, including containers
   * inserted into arguments. Only mutate containers reachable from the current call's arguments.
   * The host must discard staged mutations after an error.
   */
  public interface Host {
    default Object range(Range value) throws HostException, InterruptedException {
      return value;
    }

    /**
     * Consulted during resolution, including in unused function bodies. Must be side-effect free.
     */
    boolean isPredeclared(String name);

    Object call(String name, List<Object> args, Map<String, Object> kwargs, Location location)
        throws HostException, InterruptedException;

    default Object predeclared(String name) throws HostException, InterruptedException {
      return (Callable) (args, kwargs, loc) -> call(name, args, kwargs, loc);
    }

    /** Return a module to execute once, or null to supply already evaluated symbols instead. */
    default ModuleSource load(String file, String label)
        throws HostException, InterruptedException {
      return null;
    }

    default Object importSymbol(String file, String label, String symbol)
        throws HostException, InterruptedException {
      throw new HostException("no module supplied for " + label);
    }

    /**
     * Encode one argument value after its children. Containers are tuples, fresh lists, maps or
     * sets. Preserve the frozen flag when constructing a host-specific representation.
     */
    default Object toHost(Object value, boolean frozen) throws HostException {
      if (frozen && value instanceof List<?> list) return Collections.unmodifiableList(list);
      if (frozen && value instanceof Map<?, ?> map) return Collections.unmodifiableMap(map);
      if (frozen && value instanceof Set<?> set) return Collections.unmodifiableSet(set);
      return value;
    }

    /**
     * Reserve a container only when conversion finds a back-reference. Hosts with native
     * representations can allocate their own empty container and seal it after initialization.
     */
    default PendingContainer beginContainer(boolean list, boolean frozen) throws HostException {
      Object storage = list ? new ArrayList<>() : new LinkedHashMap<>();
      return new PendingContainer(
          toHost(storage, frozen), contents -> updateContainer(storage, contents));
    }

    /** Resolve a first-class builtin in a host that exposes the Starlark universe. */
    default Object builtin(String name) throws HostException {
      throw new HostException("unsupported value crossing host boundary");
    }

    /** Encode a bound guest method after converting its receiver. */
    default Object bindMethod(Object receiver, String name)
        throws HostException, InterruptedException {
      throw new HostException(
          "'" + Values.type(receiver) + "' value has no field or method '" + name + "'");
    }

    /** Decode a scalar or return a container as-is. The engine visits its children. */
    default Object fromHost(Object value) throws HostException {
      return value;
    }

    /** Return the elements of a native tuple without copying them, or null for other values. */
    default List<?> tupleItems(Object value) {
      return value instanceof Tuple tuple ? tuple.items() : null;
    }

    /**
     * For a newly returned or imported container, opt into passing the original back on subsequent
     * calls. The host must enforce its mutability rules. The default takes a read-only snapshot.
     */
    default boolean shareContainer(Object value) {
      return false;
    }

    /** True for shared containers that the guest must treat as frozen, including module exports. */
    default boolean isFrozen(Object container) {
      return false;
    }

    /**
     * Apply a guest write to an existing shared list, dictionary or set. Contents are a fresh list,
     * ordered map or ordered set whose children have already been converted to their host
     * representation. Implementations must preserve the container identity and enforce native
     * mutation guards.
     */
    @SuppressWarnings("unchecked")
    default void updateContainer(Object container, Object contents) throws HostException {
      try {
        if (container instanceof List<?> list && contents instanceof List<?> items) {
          list.clear();
          ((List<Object>) list).addAll(items);
        } else if (container instanceof Map<?, ?> map && contents instanceof Map<?, ?> entries) {
          map.clear();
          ((Map<Object, Object>) map).putAll(entries);
        } else if (container instanceof Set<?> set && contents instanceof Set<?> elements) {
          set.clear();
          ((Set<Object>) set).addAll(elements);
        } else {
          throw new HostException("unsupported host container update");
        }
      } catch (UnsupportedOperationException e) {
        String type =
            contents instanceof List<?> ? "list" : contents instanceof Set<?> ? "set" : "dict";
        throw new HostException("trying to mutate a frozen " + type + " value", e);
      }
    }

    /**
     * Protect a host container during guest iteration. The first active loop enters the guard, or
     * it starts when the container first crosses the boundary. The last loop releases it.
     */
    default void setIterating(Object container, boolean active) {}

    /** Reports work even if the file failed. Counts statements and iteration steps. */
    default void recordSteps(long count) {}

    /**
     * Aggregate element budget across host transfers in one evaluation. Counts arguments, container
     * elements and refreshed snapshots, including the expanded cost of repeated references.
     */
    default long maxHostElements() {
      return 1_000_000;
    }

    /** Cooperative work limit across the entry file, modules and functions. */
    default long maxSteps() {
      return 1_000_000;
    }
  }

  public static final class HostException extends Exception {
    public HostException(String message) {
      super(message);
    }

    public HostException(String message, Throwable cause) {
      super(message, cause);
    }
  }

  public static final class EvaluationException extends Exception {
    private final Location location;
    private final boolean syntaxError;

    private EvaluationException(
        String message, Location location, boolean syntaxError, Throwable cause) {
      super(message, cause);
      this.location = location;
      this.syntaxError = syntaxError;
    }

    public Location location() {
      return location;
    }

    public boolean isSyntaxError() {
      return syntaxError;
    }
  }

  /**
   * Retain bounded code for multiple BUILD files across package invalidations. The host supplies
   * the complete set of predeclared names used for resolution. Values and modules are local to each
   * evaluation.
   */
  @SuppressWarnings("TruffleHostInterop") // Host-owned engine and source, outside the guest AST.
  public static final class BuildCache implements AutoCloseable {
    private final Engine engine;
    private final boolean constrained;

    private record Key(String file, Set<String> names) {}

    private final LinkedHashMap<Key, Source> programs = new LinkedHashMap<>(16, 0.75f, true);
    private final int capacity;
    private long version;

    public BuildCache() {
      this(128);
    }

    public BuildCache(int capacity) {
      this(capacity, false);
    }

    /**
     * Constrain guest access using a separate engine. Hosts still control module lookup, calls,
     * values and side effects. Use only with trusted hosts and reviewed Starlark.
     */
    public static BuildCache constrained(int capacity) {
      return new BuildCache(capacity, true);
    }

    private BuildCache(int capacity, boolean constrained) {
      if (capacity < 1) throw new IllegalArgumentException("capacity must be positive");
      this.capacity = capacity;
      this.constrained = constrained;
      var builder = Engine.newBuilder("starlark").option("engine.WarnInterpreterOnly", "false");
      if (constrained) {
        // The normal daemon may enable experimental compilation and tracing via system properties.
        builder
            .sandbox(SandboxPolicy.CONSTRAINED)
            .useSystemProperties(false)
            .in(InputStream.nullInputStream())
            .out(OutputStream.nullOutputStream())
            .err(OutputStream.nullOutputStream());
      }
      engine = builder.build();
    }

    private Context.Builder context() {
      var builder = Context.newBuilder("starlark").engine(engine);
      if (!constrained) return builder;
      return builder
          .sandbox(SandboxPolicy.CONSTRAINED)
          .allowHostAccess(
              HostAccess.newBuilder(HostAccess.NONE).allowMutableTargetMappings().build())
          .allowHostClassLookup(null)
          .allowHostClassLoading(false)
          .allowIO(IOAccess.NONE)
          .allowEnvironmentAccess(EnvironmentAccess.NONE)
          .allowPolyglotAccess(PolyglotAccess.NONE)
          .allowNativeAccess(false)
          .allowCreateProcess(false)
          .allowCreateThread(false)
          .allowValueSharing(false)
          .allowInnerContextOptions(false);
    }

    private synchronized Source program(String file, String text, Set<String> predeclared) {
      Key key = new Key(file, Set.copyOf(predeclared));
      Source cached = programs.get(key);
      if (cached != null && text.contentEquals(cached.getCharacters())) return cached;
      // The engine also interns sources. A generation URI keeps the same text compiled
      // with different namespaces distinct, including while an older call is in flight.
      Source source =
          Source.newBuilder("starlark", text, file)
              .uri(URI.create("trufflestar:/build/" + ++version))
              .cached(true)
              .buildLiteral();
      programs.put(key, source);
      if (programs.size() > capacity) programs.pollFirstEntry();
      return source;
    }

    public void execute(String file, String text, Set<String> predeclared, Host host)
        throws EvaluationException, InterruptedException {
      evaluate(context(), program(file, text, predeclared), host);
    }

    @Override
    public synchronized void close() {
      engine.close();
      programs.clear();
    }
  }

  /** Execute one file in a fresh context with no ambient file or process access. */
  public static void execute(String file, String source, Host host)
      throws EvaluationException, InterruptedException {
    execute(file, source, host, false);
  }

  /** Optionally accept type syntax in loaded .bzl files. Annotations are never evaluated. */
  @SuppressWarnings("TruffleHostInterop") // Embedding API constructs the context and source.
  public static void execute(String file, String source, Host host, boolean typeSyntax)
      throws EvaluationException, InterruptedException {
    evaluate(
        standalone(typeSyntax),
        Source.newBuilder("starlark", source, file).cached(false).buildLiteral(),
        host);
  }

  @SuppressWarnings("TruffleHostInterop")
  static Context.Builder standalone(boolean typeSyntax) {
    return Context.newBuilder("starlark")
        .option("engine.WarnInterpreterOnly", "false")
        .option("starlark.TypeSyntax", Boolean.toString(typeSyntax));
  }

  @SuppressWarnings("TruffleHostInterop") // Own the context lifetime on the host thread.
  private static void evaluate(Context.Builder builder, Source program, Host host)
      throws EvaluationException, InterruptedException {
    Objects.requireNonNull(host);
    if (Thread.interrupted()) throw new InterruptedException();
    try (Context context = builder.build()) {
      context.initialize("starlark");
      context.enter();
      try {
        var state = StarLanguage.MODULES.get(null);
        state.host = host;
        try {
          context.eval(program);
        } catch (PolyglotException ex) {
          if (state.interruption != null) throw state.interruption;
          if (ex.isInterrupted()) throw new InterruptedException(ex.getMessage());
          if (!ex.isGuestException() || ex.isInternalError()) throw ex;
          var at = ex.getSourceLocation();
          var location =
              at == null
                  ? new Location(program.getName(), 1, 1)
                  : new Location(at.getSource().getName(), at.getStartLine(), at.getStartColumn());
          throw new EvaluationException(
              ex.getMessage(), location, ex.isSyntaxError(), state.hostFailure);
        } finally {
          host.recordSteps(state.steps);
        }
      } finally {
        context.leave();
      }
    }
  }
}
