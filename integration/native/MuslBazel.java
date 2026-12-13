package dev.trufflestar.bazel;

import com.github.luben.zstd.util.Native;
import com.google.devtools.build.lib.jni.JniLoader;
import java.io.IOException;

/** Entry point for the Linux image with statically linked JNI libraries. */
public final class MuslBazel {
  private MuslBazel() {}

  public static void main(String[] args) throws IOException {
    // Netty's bundled shared objects require glibc. Use NIO and the JDK TLS provider.
    System.setProperty("io.netty.transport.noNative", "true");
    System.setProperty("io.netty.handler.ssl.noOpenSsl", "true");
    System.loadLibrary("zstd_jni");
    Native.assumeLoaded();
    if (!JniLoader.isJniAvailable()) {
      throw new IllegalStateException("Missing static Bazel JNI library", JniLoader.getJniLoadError());
    }
    NativeBazel.main(args);
  }
}
