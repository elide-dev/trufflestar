package dev.trufflestar.bazel;

import com.google.devtools.build.lib.bazel.Bazel;
import dev.trufflestar.StarlarkEngine;
import java.io.IOException;
import java.util.logging.LogManager;

/** Native entry point for the Bazel daemon and batch processes. */
public final class NativeBazel {
  private NativeBazel() {}

  public static void main(String[] args) throws IOException {
    // The builder's tcnative library is unavailable in the deployed binary.
    // Use the JDK TLS provider for BuildBuddy's gRPC connections.
    System.setProperty("io.netty.handler.ssl.noOpenSsl", "true");
    if (System.getProperty("java.util.logging.config.file") != null) {
      LogManager.getLogManager().readConfiguration();
    }
    if (System.getProperty("trufflestar.package") != null) {
      // A BUILD root normally runs only once. Compile it before its first call.
      var options = System.getProperties();
      options.putIfAbsent("polyglot.engine.AllowExperimentalOptions", "true");
      options.putIfAbsent("polyglot.engine.CompileImmediately", "true");
      options.putIfAbsent("polyglot.engine.BackgroundCompilation", "false");
      if (args.length == 0 || !args[0].equals("--batch")) {
        // Bazel.main calls System.exit on shutdown, bypassing finally blocks.
        var cache = new StarlarkEngine.BuildCache();
        Runtime.getRuntime().addShutdownHook(new Thread(cache::close, "trufflestar-close"));
        BazelBuildEvaluator.buildCache = cache;
      }
    }
    Bazel.main(args);
  }
}
