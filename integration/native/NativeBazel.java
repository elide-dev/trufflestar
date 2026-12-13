package dev.trufflestar.bazel;

import com.google.devtools.build.lib.bazel.Bazel;
import java.io.IOException;
import java.util.logging.LogManager;

/** Restore the C++ client's per-invocation logging configuration before Bazel initializes. */
public final class NativeBazel {
  private NativeBazel() {}

  public static void main(String[] args) throws IOException {
    if (System.getProperty("java.util.logging.config.file") != null) {
      LogManager.getLogManager().readConfiguration();
    }
    if (System.getProperty("trufflestar.package") != null) {
      // A BUILD root normally runs only once. Compile it before its first call.
      var options = System.getProperties();
      options.putIfAbsent("polyglot.engine.AllowExperimentalOptions", "true");
      options.putIfAbsent("polyglot.engine.CompileImmediately", "true");
      options.putIfAbsent("polyglot.engine.BackgroundCompilation", "false");
    }
    Bazel.main(args);
  }
}
