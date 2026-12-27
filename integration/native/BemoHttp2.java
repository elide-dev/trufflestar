package com.google.devtools.build.lib.server;

import dev.elide.bemo.transport.NativeServerSocketChannel;
import io.netty.buffer.ByteBuf;
import io.netty.channel.ChannelHandlerContext;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.logging.Logger;

/** Peek at a contiguous HTTP/2 DATA header on an accepted Bemo socket. Never consume input. */
public final class BemoHttp2 {
  private static final boolean enabled =
      Boolean.parseBoolean(System.getProperty("trufflestar.rpc.nativeData", "true"));
  private static final AtomicBoolean trace =
      new AtomicBoolean(Boolean.getBoolean("trufflestar.rpc.trace"));

  private BemoHttp2() {}

  public static long dataHeader(ChannelHandlerContext ctx, ByteBuf input, int maximum) {
    if (!enabled
        || ctx == null
        || !(ctx.channel().parent() instanceof NativeServerSocketChannel)
        || !input.isDirect()
        || input.nioBufferCount() != 1
        || input.readableBytes() < 9) return 0;
    int start = input.readerIndex();
    if (input.getByte(start + 3) != 0) return 0;
    long header = BemoTransport.transport.http2DataHeader(input.internalNioBuffer(start, 9));
    if (header == 0 || (header >>> 32) > maximum) return 0;
    if (trace.get() && trace.getAndSet(false)) {
      Logger.getLogger("trufflestar.rpc").info("Bemo decoded HTTP/2 DATA header");
    }
    return header;
  }
}
