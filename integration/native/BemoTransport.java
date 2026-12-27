package com.google.devtools.build.lib.server;

import dev.elide.bemo.transport.NativeIoHandler;
import dev.elide.bemo.transport.NativeServerSocketChannel;
import dev.elide.bemo.transport.Workload;
import dev.elide.bemo.transport.svm.CapiTransportNative;
import dev.trufflestar.bazel.NativeBazel;
import io.grpc.netty.NettyServerBuilder;
import io.netty.buffer.ByteBufAllocator;
import io.netty.buffer.PooledByteBufAllocator;
import io.netty.channel.ChannelOption;
import io.netty.channel.MultiThreadIoEventLoopGroup;
import io.netty.util.ResourceLeakDetector;
import java.net.InetSocketAddress;
import java.util.concurrent.TimeUnit;
import java.util.logging.Logger;

/** One event loop group per daemon, shared across IPv6 and IPv4 bind attempts. */
final class BemoTransport {
  private static final int EVENT_LOOPS = 2;
  static final CapiTransportNative transport = new CapiTransportNative();
  private static MultiThreadIoEventLoopGroup group;

  static NettyServerBuilder builder(InetSocketAddress address) {
    var builder = NettyServerBuilder.forAddress(address);
    if (Boolean.getBoolean("trufflestar.rpc.trace")) {
      Logger.getLogger("trufflestar.rpc")
          .info(
              "Netty leak detection="
                  + ResourceLeakDetector.getLevel()
                  + " release="
                  + NativeBazel.RELEASE
                  + " assertions="
                  + NativeBazel.class.desiredAssertionStatus()
                  + " systemAssertions="
                  + Object.class.desiredAssertionStatus());
    }
    if (!Boolean.parseBoolean(System.getProperty("trufflestar.bemo", "true"))) {
      return builder;
    }
    if (group == null) {
      group =
          new MultiThreadIoEventLoopGroup(
              EVENT_LOOPS, NativeIoHandler.newFactory(transport, 0, 128, 8 * 1024 * 1024));
    }
    // gRPC normally sizes the pool for the whole host. Match this local command
    // channel's event loops and leave remote execution and cache channels alone.
    if (System.getProperty("io.grpc.netty.useCustomAllocator") == null
        && System.getProperties().stringPropertyNames().stream()
            .noneMatch(key -> key.startsWith("io.netty.allocator."))) {
      var allocator = nativeAllocator(transport);
      if (allocator == null) {
        allocator =
            new PooledByteBufAllocator(
                PooledByteBufAllocator.defaultPreferDirect(),
                EVENT_LOOPS,
                EVENT_LOOPS,
                8192,
                5, // 8 KiB pages × 2^5 = 256 KiB chunks
                NativeBazel.RELEASE ? 32 : PooledByteBufAllocator.defaultSmallCacheSize(),
                NativeBazel.RELEASE ? 8 : PooledByteBufAllocator.defaultNormalCacheSize(),
                false);
        if (Boolean.getBoolean("trufflestar.rpc.trace")) {
          var metric = ((PooledByteBufAllocator) allocator).metric();
          Logger.getLogger("trufflestar.rpc")
              .info(
                  "Netty command pool small="
                      + metric.smallCacheSize()
                      + " normal="
                      + metric.normalCacheSize());
        }
      }
      builder
          .withOption(ChannelOption.ALLOCATOR, allocator)
          .withChildOption(ChannelOption.ALLOCATOR, allocator);
    }
    return builder
        .bossEventLoopGroup(group)
        .workerEventLoopGroup(group)
        .channelFactory(() -> {
          var channel = new NativeServerSocketChannel();
          if (Boolean.getBoolean("trufflestar.rpc.trace")) {
            Logger.getLogger("trufflestar.rpc").info("Bemo created native command channel");
          }
          return channel;
        });
  }

  // The experimental image substitutes these hooks. Normal images have no native
  // allocator dependency and preserve the two-arena pool.
  private static ByteBufAllocator nativeAllocator(CapiTransportNative api) {
    return null;
  }

  private static void allocatorClosed() {}

  static void close() {
    if (group != null) {
      group.shutdownGracefully(0, 5, TimeUnit.SECONDS).syncUninterruptibly();
      Workload.close(transport, Workload.DEFAULT);
      group = null;
      allocatorClosed();
    }
  }
}
