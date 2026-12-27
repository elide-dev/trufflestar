package com.google.devtools.build.lib.server;

import com.oracle.svm.core.annotate.Substitute;
import com.oracle.svm.core.annotate.TargetClass;
import dev.elide.bemo.transport.NativeDirectByteBufAllocator;
import dev.elide.bemo.transport.svm.CapiTransportNative;
import io.netty.buffer.ByteBufAllocator;
import java.nio.ByteBuffer;
import java.util.concurrent.atomic.AtomicLong;
import java.util.logging.Logger;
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

  @CFunction("mi_zalloc")
  private static native Pointer allocateZeroed(UnsignedWord bytes);

  @CFunction("mi_free")
  private static native void release(Pointer address);

  @CFunction("mi_version")
  private static native int version();

  @Override
  public long allocate(int bytes) {
    if (bytes <= 0) return 0;
    long address = allocateZeroed(WordFactory.unsigned(bytes)).rawValue();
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
    release(WordFactory.pointer(address));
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
    if (trace && allocations.get() != 0) {
      Logger.getLogger("trufflestar.rpc")
          .info(
              "Bemo mimalloc version="
                  + version()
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
    if (!Boolean.parseBoolean(System.getProperty("trufflestar.rpc.mimalloc", "true"))) return null;
    MimallocBuffers.report();
    return NativeDirectByteBufAllocator.withBackend(new MimallocBuffers());
  }

  @Substitute
  private static void allocatorClosed() {
    MimallocBuffers.report();
  }
}
