package dev.trufflestar.bazel;

import io.netty.util.ResourceLeakDetector;
import io.netty.util.ResourceLeakDetector.Level;

/** Exercise startup overrides even when Netty has already initialized the detector. */
public final class NettySettingsTest {
  private static void expect(Level expected) {
    NativeBazel.configureLeakDetection();
    if (ResourceLeakDetector.getLevel() != expected) {
      throw new AssertionError("Expected " + expected + ", got " + ResourceLeakDetector.getLevel());
    }
  }

  public static void main(String[] args) {
    System.clearProperty("io.netty.leakDetection.level");
    System.clearProperty("io.netty.leakDetectionLevel");
    System.clearProperty("io.netty.noResourceLeakDetection");
    ResourceLeakDetector.setLevel(Level.SIMPLE);
    expect(Boolean.getBoolean("trufflestar.release") ? Level.DISABLED : Level.SIMPLE);
    System.setProperty("io.netty.noResourceLeakDetection", "true");
    expect(Level.DISABLED);
    System.setProperty("io.netty.leakDetectionLevel", "adVanced");
    expect(Level.ADVANCED);
    System.setProperty("io.netty.leakDetection.level", " paranoid ");
    expect(Level.PARANOID);
    System.setProperty("io.netty.leakDetection.level", "0");
    expect(Level.DISABLED);
    System.setProperty("io.netty.leakDetection.level", "unknown");
    expect(Level.SIMPLE);
  }
}
