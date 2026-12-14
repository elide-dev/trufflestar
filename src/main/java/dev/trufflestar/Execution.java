package dev.trufflestar;

import com.oracle.truffle.api.CompilerDirectives.TruffleBoundary;
import com.oracle.truffle.api.TruffleLanguage;
import com.oracle.truffle.api.TruffleSafepoint;
import com.oracle.truffle.api.nodes.Node;
import com.oracle.truffle.api.source.Source;
import dev.trufflestar.StarlarkEngine.HostException;
import dev.trufflestar.StarlarkEngine.Location;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** All mutable evaluation state is scoped to the entered context, never a cached AST. */
final class Execution {
  private final TruffleLanguage.Env env;
  private final Map<String, StarLanguage.Module> modules = new HashMap<>();
  private final Set<String> loading = new LinkedHashSet<>();
  private final Set<Object> active = new HashSet<>();
  private final Filegroups defaults = new Filegroups();
  StarlarkEngine.Host host = defaults;
  HostException hostFailure;
  InterruptedException interruption;
  private long remaining;
  long steps;

  Execution(TruffleLanguage.Env env) {
    this.env = env;
  }

  @TruffleBoundary(transferToInterpreterOnException = false)
  void enterFunction(Statement.Function function, Node site) {
    if (!active.add(function.target())) {
      throw new StarException("recursive call to " + function.signature().name(), site);
    }
  }

  @TruffleBoundary
  void leaveFunction(Statement.Function function) {
    active.remove(function.target());
  }

  // Keep module loading, host code and its Java collections out of guest compilation.
  @TruffleBoundary(transferToInterpreterOnException = false)
  void start(String file, Node where) {
    if (loading.isEmpty()) {
      remaining = Math.max(0, host.maxSteps());
      defaults.targets.clear();
    }
    if (!loading.add(file)) {
      throw new StarException("load cycle: " + String.join(" -> ", loading) + " -> " + file, where);
    }
  }

  @TruffleBoundary
  void finish(String file) {
    loading.remove(file);
  }

  @TruffleBoundary(transferToInterpreterOnException = false)
  void publish(String name, StarLanguage.Module module, Node where) {
    if (modules.putIfAbsent(name, module) != null)
      throw new StarException("duplicate module " + name, where);
  }

  @TruffleBoundary
  Object results() {
    return Results.targets(List.copyOf(defaults.targets.values()));
  }

  void step(Node node) {
    TruffleSafepoint.poll(node);
    if (Thread.interrupted()) {
      interruption = new InterruptedException();
      throw new StarException("interrupted", node);
    }
    steps++;
    if (--remaining < 0) throw new StarException("evaluation step limit exceeded", node);
  }

  interface Callback {
    Object get() throws HostException, InterruptedException;
  }

  @TruffleBoundary(transferToInterpreterOnException = false)
  Object invoke(Node node, Callback action) {
    try {
      return convert(action.get(), true, node);
    } catch (HostException ex) {
      hostFailure = ex;
      throw new StarException(ex.getMessage(), node);
    } catch (InterruptedException ex) {
      interruption = ex;
      throw new StarException("interrupted", node);
    }
  }

  // Snapshot containers at the boundary. None is non-null in frames so null can mean unassigned.
  private static Object convert(Object value, boolean inbound, Node node) {
    return new Snapshot().copy(value, inbound, node, 0);
  }

  private static final class Snapshot {
    private int remaining = 100_000;

    // Repeated references can expand exponentially even for shallow immutable input.
    private void reserve(int count, Node node) {
      if (count > remaining) throw new StarException("host value too large", node);
      remaining -= count;
    }

    Object copy(Object value, boolean inbound, Node node, int depth) {
      if (depth > 100) throw new StarException("host value too deeply nested", node);
      if (inbound && value == null) return Values.NONE;
      if (!inbound && value == Values.NONE) return null;
      if (value instanceof String
          || value instanceof Boolean
          || value instanceof BigInteger
          || value instanceof StarlarkEngine.Callable
          || value instanceof StarlarkEngine.HostValue) return value;
      if (value instanceof List<?> list) {
        reserve(list.size(), node);
        var copy = new ArrayList<>(list.size());
        for (var item : list) copy.add(copy(item, inbound, node, depth + 1));
        return Collections.unmodifiableList(copy);
      }
      if (value instanceof Map<?, ?> map) {
        reserve(map.size(), node);
        var copy = new LinkedHashMap<>();
        for (var e : map.entrySet()) {
          var key = copy(e.getKey(), inbound, node, depth + 1);
          if (key instanceof List<?> || key instanceof Map<?, ?>)
            throw new StarException("unhashable key", node);
          copy.put(key, copy(e.getValue(), inbound, node, depth + 1));
        }
        return Collections.unmodifiableMap(copy);
      }
      throw new StarException("unsupported value crossing host boundary", node);
    }
  }

  Object combine(
      Node node, String operator, StarlarkEngine.HostValue receiver, Object other, boolean left) {
    return invoke(node, () -> receiver.combine(operator, convert(other, false, node), left));
  }

  @SuppressWarnings("unchecked")
  @TruffleBoundary
  Object call(
      Node node, StarlarkEngine.Callable fn, List<Object> args, Map<String, Object> kwargs) {
    var section = node.getSourceSection();
    var loc =
        new Location(
            section.getSource().getName(), section.getStartLine(), section.getStartColumn());
    return invoke(
        node,
        () ->
            fn.call(
                (List<Object>) convert(args, false, node),
                (Map<String, Object>) convert(kwargs, false, node),
                loc));
  }

  @TruffleBoundary(transferToInterpreterOnException = false)
  Object[] load(Node site, String label, String[] symbols) {
    String file = site.getSourceSection().getSource().getName();
    StarLanguage.Module module = null;
    if (host == defaults) {
      module = modules.get(label.startsWith(":") ? label.substring(1) : label);
    } else {
      StarlarkEngine.ModuleSource dependency;
      try {
        dependency = host.load(file, label);
      } catch (HostException ex) {
        hostFailure = ex;
        throw new StarException(ex.getMessage(), site);
      } catch (InterruptedException ex) {
        interruption = ex;
        throw new StarException("interrupted", site);
      }
      if (dependency != null) {
        String name = dependency.file();
        if (!modules.containsKey(name)) {
          if (loading.contains(name))
            throw new StarException(
                "load cycle: " + String.join(" -> ", loading) + " -> " + name, site);
          var source =
              Source.newBuilder("starlark", dependency.source(), name).cached(false).build();
          env.parsePublic(source).call(site);
        }
        module = modules.get(name);
      }
    }
    Object[] values = new Object[symbols.length];
    for (int i = 0; i < symbols.length; i++) {
      String symbol = symbols[i];
      if (module == null) {
        values[i] = invoke(site, () -> host.importSymbol(file, label, symbol));
      } else {
        Integer slot = module.exports().get(symbol);
        if (slot == null) throw new StarException(label + " does not export " + symbol, site);
        values[i] = module.globals().getValue(slot);
      }
    }
    return values;
  }

  /** Small default Polyglot host. Fork integrations supply their own host instead. */
  private static final class Filegroups implements StarlarkEngine.Host {
    final Map<String, Results.Filegroup> targets = new LinkedHashMap<>();

    @Override
    public boolean isPredeclared(String name) {
      return name.equals("filegroup") || name.equals("native.filegroup");
    }

    @Override
    public Object call(
        String name, List<Object> args, Map<String, Object> kwargs, Location location)
        throws HostException {
      var group = PackageHost.filegroup(args, kwargs);
      if (targets.putIfAbsent(group.name(), new Results.Filegroup(group.name(), group.srcs()))
          != null) {
        throw new HostException("duplicate target " + group.name());
      }
      return null;
    }
  }

  boolean defaultHost() {
    return host == defaults;
  }
}
