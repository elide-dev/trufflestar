package com.google.devtools.build.lib.server;

import com.oracle.svm.core.annotate.Substitute;
import com.oracle.svm.core.annotate.TargetClass;
import dev.elide.bemo.transport.NativeDirectByteBufAllocator;
import dev.elide.bemo.transport.svm.CapiTransportNative;
import io.netty.buffer.ByteBufAllocator;
import java.nio.ByteBuffer;
import java.util.concurrent.atomic.AtomicLong;
import java.util.logging.Logger;
import org.graalvm.nativeimage.UnmanagedMemory;
import org.graalvm.nativeimage.c.function.CFunction;
import org.graalvm.nativeimage.c.type.CTypeConversion;
import org.graalvm.word.Pointer;
import org.graalvm.word.UnsignedWord;
import org.graalvm.word.WordFactory;

/** Optional direct-buffer backend. No process-wide malloc override. */
final class MimallocBuffers implements NativeDirectByteBufAllocator.Backend {
  private static final AtomicLong live = new AtomicLong();
  private static final AtomicLong peak = new AtomicLong();
  private static final AtomicLong allocations = new AtomicLong();
  private static final AtomicLong total = new AtomicLong();
  private static final boolean trace = Boolean.getBoolean("trufflestar.rpc.trace");

  private final boolean unmanaged;

  private MimallocBuffers(boolean unmanaged) {
    this.unmanaged = unmanaged;
  }

  static final MimallocBuffers BACKEND =
      switch (System.getProperty(
          "trufflestar.rpc.allocator",
          Boolean.parseBoolean(System.getProperty("trufflestar.rpc.mimalloc", "true"))
              ? "mimalloc"
              : "pooled")) {
        case "pooled" -> null;
        case "mimalloc" -> new MimallocBuffers(false);
        case "unmanaged" -> new MimallocBuffers(true);
        default ->
            throw new IllegalArgumentException(
                "Expected pooled, mimalloc or unmanaged for trufflestar.rpc.allocator");
      };

  @CFunction("mi_zalloc_aligned")
  private static native Pointer allocateZeroed(UnsignedWord bytes, UnsignedWord alignment);

  @CFunction("mi_free")
  private static native void release(Pointer address);

  @CFunction("mi_version")
  private static native int version();

  @Override
  public long allocate(int bytes) {
    if (bytes <= 0) return 0;
    Pointer memory =
        unmanaged
            ? UnmanagedMemory.calloc(bytes)
            : allocateZeroed(WordFactory.unsigned(bytes), WordFactory.unsigned(16));
    long address = memory.rawValue();
    if (address == 0) return 0;
    long current = live.addAndGet(bytes);
    if (trace) {
      peak.accumulateAndGet(current, Math::max);
      total.addAndGet(bytes);
      allocations.incrementAndGet();
    }
    return address;
  }

  @Override
  public void free(long address, int bytes) {
    if (address == 0) return;
    // Netty may release a retained slice on another thread. Keep the allocation
    // family on the buffer's backend and never infer it from the current thread.
    if (unmanaged) {
      UnmanagedMemory.free(WordFactory.pointer(address));
    } else {
      release(WordFactory.pointer(address));
    }
    live.addAndGet(-bytes);
  }

  @Override
  public ByteBuffer view(long address, int size) {
    return CTypeConversion.asByteBuffer(WordFactory.pointer(address), size);
  }

  @Override
  public long liveBytes() {
    return live.get();
  }

  static void report() {
    if (trace && BACKEND != null && allocations.get() != 0) {
      Logger.getLogger("trufflestar.rpc")
          .info(
              (BACKEND.unmanaged ? "Bemo unmanaged" : "Bemo mimalloc version=" + version())
                  + " allocations="
                  + allocations.get()
                  + " total_bytes="
                  + total.get()
                  + " peak_bytes="
                  + peak.get()
                  + " live_bytes="
                  + live.get());
    }
  }
}

@TargetClass(BemoTransport.class)
final class Target_com_google_devtools_build_lib_server_BemoTransport {
  @Substitute
  private static ByteBufAllocator nativeAllocator(CapiTransportNative api) {
    if (MimallocBuffers.BACKEND == null) return null;
    MimallocBuffers.report();
    return NativeDirectByteBufAllocator.withBackend(MimallocBuffers.BACKEND);
  }

  @Substitute
  private static void allocatorClosed() {
    MimallocBuffers.report();
  }
}
