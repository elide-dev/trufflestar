package dev.trufflestar.bazel;

import com.google.devtools.build.lib.bazel.Bazel;
import dev.trufflestar.StarlarkEngine;
import io.netty.util.ResourceLeakDetector;
import io.netty.util.ResourceLeakDetector.Level;
import java.io.IOException;
import java.util.logging.LogManager;

/** Native entry point for the Bazel daemon and batch processes. */
public final class NativeBazel {
  // Captured when dev.trufflestar is initialized in the image builder.
  public static final boolean RELEASE = Boolean.getBoolean("trufflestar.release");

  private NativeBazel() {}

  // Netty may already have initialized its detector in the image heap. Reapply
  // the user's setting before creating any channel, including outbound clients.
  static void configureLeakDetection() {
    String requested =
        System.getProperty(
            "io.netty.leakDetection.level", System.getProperty("io.netty.leakDetectionLevel"));
    if (requested == null) {
      if (RELEASE || Boolean.getBoolean("io.netty.noResourceLeakDetection")) {
        ResourceLeakDetector.setLevel(Level.DISABLED);
      }
      return;
    }
    requested = requested.trim();
    for (Level level : Level.values()) {
      if (level.name().equalsIgnoreCase(requested)
          || Integer.toString(level.ordinal()).equals(requested)) {
        ResourceLeakDetector.setLevel(level);
        return;
      }
    }
    // Match Netty's fallback for an unrecognized override.
    ResourceLeakDetector.setLevel(Level.SIMPLE);
  }

  public static void main(String[] args) throws IOException {
    // The builder's tcnative library is unavailable in the deployed binary.
    // Use the JDK TLS provider for BuildBuddy's gRPC connections.
    System.setProperty("io.netty.handler.ssl.noOpenSsl", "true");
    configureLeakDetection();
    if (System.getProperty("java.util.logging.config.file") != null) {
      LogManager.getLogManager().readConfiguration();
    }
    // Preserve explicit package and .bzl selectors and the built-in evaluator opt-out.
    // Set this at daemon startup so the JVM overlay keeps its original default.
    var options = System.getProperties();
    if (!options.containsKey("trufflestar.package") && !options.containsKey("trufflestar.bzl")) {
      options.putIfAbsent("trufflestar.workspace", "true");
    }
    String constraint = options.getProperty("trufflestar.constrainPackage", "false");
    boolean constrained = Boolean.parseBoolean(constraint);
    if (!constrained && !constraint.equalsIgnoreCase("false")) {
      throw new IllegalArgumentException("trufflestar.constrainPackage requires true or false");
    }
    if (constrained && options.getProperty("trufflestar.package", "").isBlank()) {
      throw new IllegalArgumentException("constrainPackage requires an exact trufflestar.package");
    }
    if (!options.containsKey("trufflestar.package")
        && (Boolean.getBoolean("trufflestar.workspace") || Boolean.getBoolean("trufflestar.bzl"))) {
      // Loading a workspace calls many macros in a single burst. Let Skyframe
      // cache those results before spending compiler memory on repeated calls.
      options.putIfAbsent("polyglot.engine.FirstTierCompilationThreshold", "5000");
    }
    if (System.getProperty("trufflestar.package") != null) {
      if (!constrained) {
        // A BUILD root normally runs only once. These options require a trusted engine.
        options.putIfAbsent("polyglot.engine.AllowExperimentalOptions", "true");
        options.putIfAbsent("polyglot.engine.CompileImmediately", "true");
        options.putIfAbsent("polyglot.engine.BackgroundCompilation", "false");
      }
      if (args.length == 0 || !args[0].equals("--batch")) {
        // Bazel.main calls System.exit on shutdown, bypassing finally blocks.
        var cache =
            constrained
                ? StarlarkEngine.BuildCache.constrained(128)
                : new StarlarkEngine.BuildCache();
        Runtime.getRuntime().addShutdownHook(new Thread(cache::close, "trufflestar-close"));
        BazelBuildEvaluator.buildCache = cache;
      }
    }
    // The batch client quotes every argument after run's separator before
    // Native Image parses VM options. Strip exactly one layer.
    if (args.length > 0 && args[0].equals("--batch")) {
      String prefix = "--trufflestar-arg=";
      boolean tail = false;
      for (int i = 1; i < args.length; i++) {
        if (tail && args[i].startsWith(prefix)) {
          args[i] = args[i].substring(prefix.length());
        } else if (args[i].equals("--")) {
          tail = true;
        }
      }
    }
    Bazel.main(args);
  }
}
