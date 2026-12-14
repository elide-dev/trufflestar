package dev.trufflestar;

import com.oracle.truffle.api.RootCallTarget;
import com.oracle.truffle.api.nodes.RootNode;
import java.util.LinkedHashMap;
import java.util.function.Function;

/**
 * Entry point for a host that supplies resolved syntax and owns its call frames. Unlike source
 * evaluation, there is no guest module environment to initialize. A new call passes the host
 * activation in argument zero. Compiled roots must retain only immutable syntax.
 */
public abstract class ResolvedProgram extends RootNode {
  private final String name;

  protected ResolvedProgram(String name) {
    super(null);
    this.name = name;
  }

  @Override
  public final String getName() {
    return name;
  }

  /** The host supplies an immutable resolution identity, never a path shared across revisions. */
  public static final class Cache<K> {
    private final LinkedHashMap<K, RootCallTarget> targets = new LinkedHashMap<>(32, 0.75f, true);
    private final int capacity;
    private final Function<K, ? extends ResolvedProgram> lower;

    public Cache(int capacity, Function<K, ? extends ResolvedProgram> lower) {
      if (capacity < 1) throw new IllegalArgumentException("capacity must be positive");
      this.capacity = capacity;
      this.lower = lower;
    }

    // Never hold the cache lock across guest execution (which may load another program).
    public synchronized RootCallTarget target(K key) {
      RootCallTarget result = targets.get(key);
      if (result == null) {
        result = lower.apply(key).getCallTarget();
        targets.put(key, result);
        if (targets.size() > capacity) targets.pollFirstEntry();
      }
      return result;
    }
  }
}
