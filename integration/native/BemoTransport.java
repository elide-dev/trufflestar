package com.google.devtools.build.lib.server;

import dev.elide.bemo.transport.NativeIoHandler;
import dev.elide.bemo.transport.NativeServerSocketChannel;
import dev.elide.bemo.transport.Workload;
import dev.elide.bemo.transport.svm.CapiTransportNative;
import io.grpc.netty.NettyServerBuilder;
import io.netty.channel.MultiThreadIoEventLoopGroup;
import java.net.InetSocketAddress;
import java.util.concurrent.TimeUnit;
import java.util.logging.Logger;

/** One event loop group per daemon, shared across IPv6 and IPv4 bind attempts. */
final class BemoTransport {
  private static final CapiTransportNative transport = new CapiTransportNative();
  private static MultiThreadIoEventLoopGroup group;

  static NettyServerBuilder builder(InetSocketAddress address) {
    var builder = NettyServerBuilder.forAddress(address);
    if (!Boolean.parseBoolean(System.getProperty("trufflestar.bemo", "true"))) {
      return builder;
    }
    if (group == null) {
      group =
          new MultiThreadIoEventLoopGroup(
              2, NativeIoHandler.newFactory(transport, 0, 128, 8 * 1024 * 1024));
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

  static void close() {
    if (group != null) {
      group.shutdownGracefully(0, 5, TimeUnit.SECONDS).syncUninterruptibly();
      Workload.close(transport, Workload.DEFAULT);
      group = null;
    }
  }
}
