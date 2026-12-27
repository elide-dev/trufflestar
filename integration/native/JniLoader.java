package com.google.devtools.build.lib.jni;

/** Bazel's JNI entry points for Native Image builds with the Unix archive linked in. */
public final class JniLoader {
  static {
    // Native Image's JNILibraryLoadFeature resolves this literal to JNI_OnLoad_unix_jni.
    // Never fall back to a temporary directory or silently disable JNI in this image.
    System.loadLibrary("unix_jni");
  }

  private JniLoader() {}

  public static void loadJni() {}

  public static boolean isJniAvailable() {
    return true;
  }

  public static Throwable getJniLoadError() {
    return null;
  }

  public static void forceLinking() {
    ForceLinkingHelper.link();
  }

  private static final class ForceLinkingHelper {
    private static native void link();
  }
}
