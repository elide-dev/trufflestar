package dev.trufflestar;

import com.oracle.truffle.api.CompilerDirectives.TruffleBoundary;
import com.oracle.truffle.api.RootCallTarget;
import com.oracle.truffle.api.TruffleLanguage;
import com.oracle.truffle.api.TruffleSafepoint;
import com.oracle.truffle.api.frame.MaterializedFrame;
import com.oracle.truffle.api.nodes.Node;
import com.oracle.truffle.api.source.Source;
import dev.trufflestar.StarlarkEngine.HostException;
import dev.trufflestar.StarlarkEngine.Location;
import dev.trufflestar.StarlarkEngine.PendingContainer;
import dev.trufflestar.StarlarkEngine.Tuple;
import java.io.IOException;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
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
  // Starlark forbids recursion and bounds call depth. Short calls need no hash entry.
  private final RootCallTarget[] active = new RootCallTarget[100];
  private int depth;
  // Identity belongs to one execution, never the cached call target or another package.
  private final IdentityHashMap<Object, Object> guestToHost = new IdentityHashMap<>();
  private final IdentityHashMap<Object, Object> hostToGuest = new IdentityHashMap<>();
  private final Set<Object> iterating = Collections.newSetFromMap(new IdentityHashMap<>());
  private final Set<Object> frozen = Collections.newSetFromMap(new IdentityHashMap<>());
  private final Filegroups defaults = new Filegroups();
  StarlarkEngine.Host host = defaults;
  HostException hostFailure;
  InterruptedException interruption;
  private long remaining;
  private long hostElements;
  long steps;

  Execution(TruffleLanguage.Env env) {
    this.env = env;
  }

  boolean typeSyntax() {
    return env.getOptions().get(StarLanguage.TYPE_SYNTAX);
  }

  void enterFunction(Statement.Function function, Node site) {
    if (depth == active.length) throw new StarException("function call depth exceeded", site);
    RootCallTarget target = function.target();
    for (int i = depth - 1; i >= 0; i--) {
      if (Values.identical(active[i], target))
        throw recursiveCall(function.signature().name(), site);
    }
    active[depth++] = target;
  }

  @TruffleBoundary
  private static StarException recursiveCall(String name, Node site) {
    return new StarException("function '" + name + "' called recursively", site);
  }

  void leaveFunction() {
    active[--depth] = null;
  }

  // Only the outermost loop for this identity owns the guard. Do not convert guest-only
  // containers just to iterate them: they can contain values with no host representation.
  @TruffleBoundary
  boolean enterIteration(Object value) {
    if (!(value instanceof List<?> || value instanceof Map<?, ?> || value instanceof SetValue)
        || !iterating.add(value)) return false;
    Object container = guestToHost.get(value);
    if (container != null) host.setIterating(container, true);
    return true;
  }

  @TruffleBoundary
  void leaveIteration(Object value) {
    iterating.remove(value);
    Object container = guestToHost.get(value);
    if (container != null) host.setIterating(container, false);
  }

  @TruffleBoundary(transferToInterpreterOnException = false)
  void checkMutable(Object receiver, Node at) {
    // Plain host snapshots are read-only. Only tracked guest containers can be changed.
    if (!(receiver instanceof Values.GuestList
            || receiver instanceof Values.GuestDict
            || receiver instanceof SetValue)
        || frozen.contains(receiver)) {
      throw new StarException("trying to mutate a frozen " + Values.type(receiver) + " value", at);
    }
    if (iterating.contains(receiver)) {
      throw new StarException(
          Values.type(receiver)
              + " value is temporarily immutable due to active for-loop iteration",
          at);
    }
  }

  @TruffleBoundary(transferToInterpreterOnException = false)
  void replaceList(Object receiver, List<?> items, Node at) {
    checkMutable(receiver, at);
    if (!(receiver instanceof Values.GuestList guest)) throw new StarException("expected list", at);
    Values.checkSize(items.size(), at);
    guest.replace(items);
    syncMutation(receiver, at);
  }

  @TruffleBoundary(transferToInterpreterOnException = false)
  void putDictItem(Object receiver, Object key, Object value, Node at) {
    checkMutable(receiver, at);
    if (!(receiver instanceof Values.GuestDict guest)) throw new StarException("expected dict", at);
    guest.putItem(key, value, at);
    syncMutation(receiver, at);
  }

  @TruffleBoundary(transferToInterpreterOnException = false)
  void replaceDict(Object receiver, Map<Object, Object> items, Node at) {
    checkMutable(receiver, at);
    if (!(receiver instanceof Values.GuestDict guest)) throw new StarException("expected dict", at);
    Values.checkSize(items.size(), at);
    guest.replace(items);
    syncMutation(receiver, at);
  }

  // Keep module loading, host code and its Java collections out of guest compilation.
  @TruffleBoundary(transferToInterpreterOnException = false)
  void start(String file, Node where) {
    if (loading.isEmpty()) {
      remaining = Math.max(0, host.maxSteps());
      hostElements = Math.max(0, host.maxHostElements());
      defaults.targets.clear();
    }
    if (loading.size() >= 100) throw new StarException("module load depth exceeded", where);
    if (!loading.add(file)) {
      throw new StarException("load cycle: " + String.join(" -> ", loading) + " -> " + file, where);
    }
  }

  @TruffleBoundary
  void finish(String file) {
    loading.remove(file);
    if (loading.isEmpty()) {
      guestToHost.clear();
      hostToGuest.clear();
    }
  }

  @TruffleBoundary(transferToInterpreterOnException = false)
  void publish(String name, StarLanguage.Module module, Node where) {
    if (modules.putIfAbsent(name, module) != null)
      throw new StarException("duplicate module " + name, where);

    // Values captured by a loaded function (including private globals and defaults) freeze too.
    var pending = new ArrayDeque<Object>();
    // A returned lambda may retain a private local from a completed call. The enclosing
    // frames can point back to the same functions, so visit each frame only once.
    var frames = Collections.newSetFromMap(new IdentityHashMap<Object, Boolean>());
    pending.add(module.globals());
    while (!pending.isEmpty()) {
      Object value = pending.removeLast();
      if (value instanceof MaterializedFrame frame) {
        if (!frames.add(frame)) continue;
        for (int i = 0; i < frame.getFrameDescriptor().getNumberOfSlots(); i++) {
          if (frame.getValue(i) != null) pending.add(frame.getValue(i));
        }
        if (frame.getArguments().length != 0
            && frame.getArguments()[0] instanceof MaterializedFrame outer) pending.add(outer);
      } else if (value instanceof Statement.Function fn) {
        pending.add(fn.enclosing());
        for (Object arg : fn.defaults()) if (arg != null) pending.add(arg);
      } else if (value instanceof Expression.BoundMethod method) {
        Object previous = guestToHost.remove(value);
        if (previous != null) hostToGuest.remove(previous);
        pending.add(method.receiver());
      } else if (value instanceof Standalone.Struct struct && frozen.add(value)) {
        pending.addAll(struct.fields().values());
      } else if (value instanceof Standalone.Depset set && frozen.add(value)) {
        pending.addAll(set.direct);
        pending.addAll(set.transitive);
      } else if ((value instanceof Tuple
              || value instanceof List<?>
              || value instanceof Map<?, ?>
              || value instanceof SetValue)
          && frozen.add(value)) {
        Object previous = guestToHost.remove(value);
        if (previous != null) hostToGuest.remove(previous);
        if (value instanceof Tuple tuple) pending.addAll(tuple.items());
        else if (value instanceof SetValue set) pending.addAll(set.items());
        else if (value instanceof List<?> list) pending.addAll(list);
        else pending.addAll(((Map<?, ?>) value).values());
      }
    }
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
    return hostOperation(node, () -> new Conversion(node, Transfer.RESULT).copy(action.get(), 0));
  }

  private Object hostOperation(Node node, Callback action) {
    try {
      return action.get();
    } catch (HostException ex) {
      hostFailure = ex;
      throw new StarException(ex.getMessage(), node);
    } catch (InterruptedException ex) {
      interruption = ex;
      throw new StarException("interrupted", node);
    }
  }

  // A guest-only collection needs no host representation. Once shared, stage the
  // entire conversion before changing the original, retaining every existing alias.
  @TruffleBoundary(transferToInterpreterOnException = false)
  void syncMutation(Object receiver, Node at) {
    Object target = guestToHost.get(receiver);
    if (target == null) return;
    hostOperation(
        at,
        () -> {
          var out = new Conversion(at, Transfer.ARGUMENTS);
          Object contents =
              out.copyGraph(
                  receiver,
                  0,
                  () -> {
                    if (receiver instanceof List<?> list) return out.copyItems(list, 0);
                    if (receiver instanceof SetValue set) return out.copyElements(set, 0, false);
                    return out.copyEntries((Map<?, ?>) receiver, 0, false);
                  });
          host.updateContainer(target, contents);
          return null;
        });
  }

  private enum Transfer {
    ARGUMENTS,
    UPDATE,
    RESULT
  }

  // Share container identities across calls. Guest writes update the host in place.
  // Refresh guest mirrors only after a successful callback.
  private final class Conversion {
    // Memoize the expanded size and relative depth too. A small DAG can still be too large.
    private record Copy(Object value, int size, int height) {}

    private final Node node;
    private final Transfer transfer;
    private final IdentityHashMap<Object, Copy> converted = new IdentityHashMap<>(4);
    private final List<Object> arguments = new ArrayList<>();
    // Only cycles need a container while its elements are still being converted.
    private final IdentityHashMap<Object, PendingContainer> pending = new IdentityHashMap<>(2);
    private final IdentityHashMap<Object, Object> recursiveTuples = new IdentityHashMap<>(2);
    private int remaining = 100_000;
    private int deepest;

    Conversion(Node node, Transfer transfer) {
      this.node = node;
      this.transfer = transfer;
    }

    private void reserve(int count) {
      if (count > remaining) throw new StarException("host value too large", node);
      if (count > hostElements)
        throw new StarException("evaluation host element limit exceeded", node);
      remaining -= count;
      hostElements -= count;
    }

    private void visit(int depth) {
      if (depth > 100) throw new StarException("host value too deeply nested", node);
      deepest = Math.max(deepest, depth);
    }

    Object copy(Object raw, int depth) throws HostException, InterruptedException {
      // A host callback can interrupt the final statement or a long conversion.
      if (Thread.interrupted()) throw new InterruptedException();
      visit(depth);
      boolean outbound = transfer == Transfer.ARGUMENTS;
      Object value = outbound ? raw : host.fromHost(raw);
      if (value == null) return Values.NONE;
      if (Values.isNone(value)) return host.toHost(null, true);
      if (outbound && value instanceof Sequences.Range r) {
        return host.range(new StarlarkEngine.Range(r.start(), r.stop(), r.step()));
      }
      if (!outbound && value instanceof StarlarkEngine.Range r) {
        return Sequences.Range.create(
            List.of(
                BigInteger.valueOf(r.start()),
                BigInteger.valueOf(r.stop()),
                BigInteger.valueOf(r.step())),
            node);
      }
      if (outbound && value instanceof Expression.Builtin builtin) {
        Object nativeBuiltin = host.builtin(builtin.name());
        hostToGuest.put(nativeBuiltin, builtin);
        return nativeBuiltin;
      }
      if (outbound && value instanceof Expression.BoundMethod method)
        return copyGraph(method, depth, () -> bindMethod(method, depth));
      if (!outbound && value instanceof StarlarkEngine.Callable) {
        Object original = hostToGuest.get(raw);
        if (original instanceof Expression.BoundMethod || original instanceof Expression.Builtin)
          return original;
      }
      if (value instanceof StarlarkEngine.HostValue hostValue) {
        if (outbound) {
          Object original = host.toHost(hostValue, true);
          if (!hostValue.mutableFieldNames().isEmpty()) arguments.add(original);
          return original;
        }
        // A macro can mutate a guest list through a struct or provider instance.
        // Traverse only plain mutable data fields, and only after a successful call.
        if (transfer == Transfer.UPDATE) {
          var fields = hostValue.mutableFieldNames();
          if (!fields.isEmpty())
            return copyGraph(
                raw,
                depth,
                () -> {
                  reserve(fields.size());
                  for (String name : fields) copy(hostValue.attribute(name), depth + 1);
                  return hostValue;
                });
        }
        return hostValue;
      }
      if (value instanceof String
          || value instanceof Boolean
          || value instanceof BigInteger
          || value instanceof Double
          || value instanceof StarlarkEngine.Callable)
        return outbound ? host.toHost(value, true) : value;

      List<?> tupleItems =
          outbound ? (value instanceof Tuple tuple ? tuple.items() : null) : host.tupleItems(value);
      if (tupleItems == null
          && !(value instanceof List<?>
              || value instanceof Map<?, ?>
              || value instanceof SetValue
              || value instanceof Set<?>))
        throw new StarException("unsupported value crossing host boundary", node);
      return copyGraph(value, depth, () -> copyContainer(value, tupleItems, depth));
    }

    private Object copyGraph(Object value, int depth, Callback action)
        throws HostException, InterruptedException {
      if (converted.containsKey(value)) {
        Copy previous = converted.get(value);
        if (previous == null) return backReference(value, depth);
        reserve(previous.size());
        visit(depth + previous.height());
        return previous.value();
      }
      converted.put(value, null);
      int start = remaining;
      int parentDepth = deepest;
      deepest = depth;
      Object result = action.get();
      converted.put(value, new Copy(result, start - remaining, deepest - depth));
      deepest = Math.max(parentDepth, deepest);
      return result;
    }

    private Object backReference(Object value, int depth)
        throws HostException, InterruptedException {
      boolean outbound = transfer == Transfer.ARGUMENTS;
      Object existing = outbound ? guestToHost.get(value) : hostToGuest.get(value);
      if (existing != null) return existing;
      var incomplete = pending.get(value);
      if (incomplete != null) return incomplete.value();
      if (outbound && value instanceof Expression.BoundMethod method)
        return bindMethod(method, depth);
      List<?> tupleItems =
          outbound ? (value instanceof Tuple tuple ? tuple.items() : null) : host.tupleItems(value);
      if (tupleItems != null) {
        // A tuple cannot be patched. Follow it to a mutable child, then reuse the
        // completed tuple when the original traversal unwinds.
        Object tuple = recursiveTuples.get(value);
        if (tuple == null) {
          tuple = copyTuple(value, tupleItems, null, depth);
          recursiveTuples.put(value, tuple);
        }
        return tuple;
      }
      if (!(value instanceof List<?> || value instanceof Map<?, ?>)) {
        if (!outbound && host.fromHost(value) instanceof StarlarkEngine.HostValue opaque)
          return opaque;
        throw new StarException("unsupported cyclic host value", node);
      }
      boolean list = value instanceof List<?>;
      if (outbound) {
        boolean readOnly =
            !(value instanceof Values.GuestList || value instanceof Values.GuestDict)
                || frozen.contains(value);
        incomplete = host.beginContainer(list, readOnly);
      } else {
        incomplete = guestContainer(list);
        if (transfer == Transfer.RESULT && !host.shareContainer(value))
          frozen.add(incomplete.value());
      }
      pending.put(value, incomplete);
      return incomplete.value();
    }

    @SuppressWarnings("unchecked")
    private PendingContainer guestContainer(boolean list) {
      if (list) {
        var guest = new Values.GuestList(List.of());
        return new PendingContainer(guest, items -> guest.replace((List<?>) items));
      }
      var guest = new Values.GuestDict(Map.of());
      return new PendingContainer(guest, items -> guest.replace((Map<Object, Object>) items));
    }

    private Object bindMethod(Expression.BoundMethod method, int depth)
        throws HostException, InterruptedException {
      Object receiver = copy(method.receiver(), depth + 1);
      Object bound = guestToHost.get(method);
      if (bound == null) {
        bound = host.bindMethod(receiver, method.name());
        guestToHost.put(method, bound);
        hostToGuest.put(bound, method);
      }
      return bound;
    }

    private Object copyContainer(Object value, List<?> tupleItems, int depth)
        throws HostException, InterruptedException {
      boolean outbound = transfer == Transfer.ARGUMENTS;
      Object target = outbound ? guestToHost.get(value) : hostToGuest.get(value);
      // A new child attached to an argument participates in its identity graph, even if
      // the callback also returns that child separately.
      boolean share = transfer != Transfer.RESULT || target != null || host.shareContainer(value);
      Object result;
      if (tupleItems != null) {
        result = copyTuple(value, tupleItems, target, depth);
      } else if (value instanceof List<?> list) {
        result = copyList(list, target, share, depth);
      } else if (value instanceof SetValue set) {
        var items = copyElements(set, depth, target != null);
        result = target != null ? target : host.toHost(items, frozen.contains(set));
      } else if (value instanceof Set<?> items) {
        reserve(items.size());
        var convertedSet = new SetValue();
        for (Object item : items) convertedSet.add(copy(item, depth + 1), node);
        if (target instanceof SetValue guest) guest.replace(convertedSet);
        result = target != null ? target : convertedSet;
        if (!share) frozen.add(result);
      } else {
        result = copyDict((Map<?, ?>) value, target, share, depth);
      }
      if (outbound) arguments.add(result);
      if (target == null && share) {
        Object guestValue = outbound ? value : result;
        Object hostValue = outbound ? result : value;
        guestToHost.put(guestValue, hostValue);
        hostToGuest.put(hostValue, guestValue);
        if (!outbound && host.isFrozen(hostValue)) frozen.add(guestValue);
        if (iterating.contains(guestValue)) host.setIterating(hostValue, true);
      }
      return result;
    }

    private Set<Object> copyElements(SetValue set, int depth, boolean reuse)
        throws HostException, InterruptedException {
      reserve(set.items().size());
      var items = new LinkedHashSet<Object>();
      for (Object item : set.items()) {
        var value = copy(item, depth + 1);
        if (!reuse) items.add(value);
      }
      return items;
    }

    private Object copyTuple(Object original, List<?> list, Object target, int depth)
        throws HostException, InterruptedException {
      if (target != null) {
        reserve(list.size());
        for (Object item : list) copy(item, depth + 1);
        return target;
      }
      var items = copyItems(list, depth);
      Object recursive = recursiveTuples.get(original);
      if (recursive != null) return recursive;
      var result = new Tuple(items);
      return transfer == Transfer.ARGUMENTS ? host.toHost(result, true) : result;
    }

    private Object copyList(List<?> list, Object target, boolean share, int depth)
        throws HostException, InterruptedException {
      if (target != null && transfer == Transfer.ARGUMENTS) {
        reserve(list.size());
        for (Object item : list) copy(item, depth + 1);
        return target;
      }
      var items = copyItems(list, depth);
      var shell = pending.remove(list);
      if (shell != null) {
        shell.initializer().fill(items);
        return shell.value();
      }
      if (transfer == Transfer.ARGUMENTS)
        return host.toHost(items, !(list instanceof Values.GuestList) || frozen.contains(list));
      if (target instanceof Values.GuestList guest) guest.replace(items);
      if (target != null) return target;
      return share ? new Values.GuestList(items) : Collections.unmodifiableList(items);
    }

    private List<Object> copyItems(List<?> list, int depth)
        throws HostException, InterruptedException {
      reserve(list.size());
      var items = new ArrayList<Object>(list.size());
      for (Object item : list) items.add(copy(item, depth + 1));
      return items;
    }

    private Map<Object, Object> copyEntries(Map<?, ?> dict, int depth, boolean reuse)
        throws HostException, InterruptedException {
      reserve(dict.size());
      var items =
          transfer == Transfer.ARGUMENTS ? new LinkedHashMap<Object, Object>() : Numbers.newDict();
      for (var e : dict.entrySet()) {
        Object key = copy(e.getKey(), depth + 1);
        // A native host tuple may itself implement java.util.List. Validate nested
        // elements in the guest representation before admitting a returned tuple key.
        if (key instanceof Map<?, ?>
            || key instanceof SetValue
            || (key instanceof List<?> && !(e.getKey() instanceof Tuple)))
          throw new StarException("unhashable key", node);
        if (transfer != Transfer.ARGUMENTS && key instanceof Tuple) Values.key(key, node, true);
        Object child = copy(e.getValue(), depth + 1);
        if (!reuse) items.put(key, child);
      }
      return items;
    }

    private Object copyDict(Map<?, ?> dict, Object target, boolean share, int depth)
        throws HostException, InterruptedException {
      boolean reuse = transfer == Transfer.ARGUMENTS && target != null;
      var items = copyEntries(dict, depth, reuse);
      if (reuse) return target;
      var shell = pending.remove(dict);
      if (shell != null) {
        shell.initializer().fill(items);
        return shell.value();
      }
      if (transfer == Transfer.ARGUMENTS)
        return host.toHost(items, !(dict instanceof Values.GuestDict) || frozen.contains(dict));
      if (target instanceof Values.GuestDict guest) guest.replace(items);
      if (target != null) return target;
      return share ? new Values.GuestDict(items) : Collections.unmodifiableMap(items);
    }

    void refresh() throws HostException, InterruptedException {
      if (arguments.isEmpty()) return;
      var updates = new Conversion(node, Transfer.UPDATE);
      // Include nested arguments removed or replaced by the callback. Other guest slots may
      // still reference them. Visit parents first to avoid recharging their children.
      for (Object arg : arguments.reversed()) {
        if (!updates.converted.containsKey(arg)) updates.copy(arg, 0);
      }
    }
  }

  Object attribute(Node node, StarlarkEngine.HostValue value, String name, Object fallback) {
    if (fallback == null) return invoke(node, () -> value.attribute(name));
    // A guest fallback can be an unexportable function or an aliased container.
    // It never needs to cross the host boundary.
    return hostOperation(
        node,
        () -> {
          Object missing = new Object();
          Object result = value.attributeOrMissing(name, missing);
          return Values.identical(result, missing)
              ? fallback
              : new Conversion(node, Transfer.RESULT).copy(result, 0);
        });
  }

  Object bindHostMethod(Node node, Object receiver, String name) {
    return invoke(
        node,
        () -> host.bindMethod(new Conversion(node, Transfer.ARGUMENTS).copy(receiver, 0), name));
  }

  Object combine(
      Node node, String operator, StarlarkEngine.HostValue receiver, Object other, boolean left) {
    return invoke(
        node,
        () -> {
          var out = new Conversion(node, Transfer.ARGUMENTS);
          Object result = receiver.combine(operator, out.copy(other, 0), left);
          out.refresh();
          return result;
        });
  }

  @TruffleBoundary
  Object call(
      Node node, StarlarkEngine.Callable fn, List<Object> args, Map<String, Object> kwargs) {
    var section = node.getSourceSection();
    var loc =
        new Location(
            section.getSource().getName(), section.getStartLine(), section.getStartColumn());
    return invoke(
        node,
        () -> {
          var out = new Conversion(node, Transfer.ARGUMENTS);
          out.reserve(args.size());
          out.reserve(kwargs.size());
          var positional = new ArrayList<Object>(args.size());
          for (Object arg : args) positional.add(out.copy(arg, 1));
          var named = new LinkedHashMap<String, Object>();
          for (var arg : kwargs.entrySet()) named.put(arg.getKey(), out.copy(arg.getValue(), 1));
          Object result =
              fn.call(
                  Collections.unmodifiableList(positional),
                  Collections.unmodifiableMap(named),
                  loc);
          out.refresh();
          return result;
        });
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
        // A variable declaration without an initializer has a slot but no exported value.
        values[i] = slot == null ? null : module.globals().getValue(slot);
        if (values[i] == null) throw new StarException(label + " does not export " + symbol, site);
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

  boolean standaloneBuiltin(String name) {
    return (defaultHost() || host instanceof PackageHost)
        && (name.equals("print") || name.equals("struct") || name.equals("depset"));
  }

  @TruffleBoundary(transferToInterpreterOnException = false)
  void print(String message, Node at) {
    try {
      var output = env.out();
      output.write((message + "\n").getBytes(StandardCharsets.UTF_8));
      output.flush();
    } catch (IOException e) {
      throw new StarException("print failed: " + e.getMessage(), at);
    }
  }
}
