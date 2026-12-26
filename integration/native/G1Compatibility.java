package dev.trufflestar.bazel;

import com.google.devtools.build.lib.metrics.GarbageCollectionMetricsUtils;
import java.lang.management.ManagementFactory;
import javax.management.NotificationEmitter;

/** Check the collector interface Bazel requires when it constructs MemoryPressureModule. */
public final class G1Compatibility {
  public static void main(String[] args) {
    var collectors = ManagementFactory.getGarbageCollectorMXBeans();
    for (var collector : collectors) {
      if (collector instanceof NotificationEmitter) {
        for (String pool : collector.getMemoryPoolNames()) {
          if (GarbageCollectionMetricsUtils.isTenuredSpace(pool)) {
            System.out.println("Bazel memory pressure notifications available for " + pool);
            return;
          }
        }
      }
    }
    System.err.println(
        "G1 cannot start this Bazel server. No tenured collector supports memory pressure"
            + " notifications. Omit --experimental-g1 to use Shenandoah.");
    System.exit(1);
  }

  private G1Compatibility() {}
}
