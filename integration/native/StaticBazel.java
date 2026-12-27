package dev.trufflestar.bazel;

import com.github.luben.zstd.util.Native;
import com.google.devtools.build.lib.jni.JniLoader;
import java.io.IOException;

/** Entry point for images with built-in Unix and Zstandard JNI bindings. */
public final class StaticBazel {
  private StaticBazel() {}

  public static void main(String[] args) throws IOException {
    // Keep Netty's optional shared transports out of this process.
    System.setProperty("io.netty.transport.noNative", "true");
    System.loadLibrary("zstd_jni");
    // Prevent the upstream Java wrapper from unpacking a second copy.
    Native.assumeLoaded();
    JniLoader.forceLinking();
    NativeBazel.main(args);
  }
}
