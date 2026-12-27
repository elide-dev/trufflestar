import dev.elide.bemo.transport.svm.CapiTransportNative;
import dev.elide.bemo.transport.tls.NativeSslContext;
import dev.elide.bemo.transport.tls.NativeSslContextBuilder;
import io.netty.bootstrap.Bootstrap;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.Channel;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInitializer;
import io.netty.channel.ChannelOption;
import io.netty.channel.EventLoopGroup;
import io.netty.channel.MultiThreadIoEventLoopGroup;
import io.netty.channel.SimpleChannelInboundHandler;
import io.netty.channel.nio.NioIoHandler;
import io.netty.channel.socket.nio.NioSocketChannel;
import io.netty.handler.ssl.ApplicationProtocolConfig;
import io.netty.handler.ssl.SslContext;
import io.netty.handler.ssl.SslContextBuilder;
import io.netty.handler.ssl.SslHandler;
import io.netty.handler.ssl.SslProvider;
import io.netty.util.ReferenceCountUtil;
import java.io.ByteArrayInputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import javax.net.ssl.SSLHandshakeException;

/** One Netty event loop, one TLS provider and a new socket for each handshake. */
public final class Probe {
  private static final String CIPHER = "TLS_AES_128_GCM_SHA256";
  private static final String HOST = "127.0.0.1";
  // HTTP/2 connection preface followed by one empty SETTINGS frame.
  private static final byte[] PREFACE =
      "PRI * HTTP/2.0\r\n\r\nSM\r\n\r\n\0\0\0\4\0\0\0\0\0".getBytes(StandardCharsets.US_ASCII);
  private static final byte[] SETTINGS = {0, 0, 0, 4, 0, 0, 0, 0, 0};

  private static void check(boolean condition, String message) {
    if (!condition) throw new AssertionError(message);
  }

  private static SslContext context(CapiTransportNative api, long owner, byte[] trust)
      throws Exception {
    if (api != null)
      return NativeSslContextBuilder.forClient(api)
          .workload(owner)
          .trustAnchors(trust)
          .protocols("TLSv1.3")
          .cipherSuites(CIPHER)
          .applicationProtocols("h2")
          .build();
    return SslContextBuilder.forClient()
        .sslProvider(SslProvider.JDK)
        .trustManager(new ByteArrayInputStream(trust))
        .protocols("TLSv1.3")
        .ciphers(List.of(CIPHER))
        .applicationProtocolConfig(
            new ApplicationProtocolConfig(
                ApplicationProtocolConfig.Protocol.ALPN,
                ApplicationProtocolConfig.SelectorFailureBehavior.NO_ADVERTISE,
                ApplicationProtocolConfig.SelectedListenerFailureBehavior.ACCEPT,
                "h2"))
        .build();
  }

  static final class Exchange extends SimpleChannelInboundHandler<ByteBuf> {
    final CompletableFuture<Void> success = new CompletableFuture<>();
    int index;
    SslHandler ssl;

    @Override
    protected void channelRead0(ChannelHandlerContext ctx, ByteBuf data) {
      while (data.isReadable())
        check(
            index < SETTINGS.length && data.readByte() == SETTINGS[index++], "bad HTTP/2 SETTINGS");
      if (index == SETTINGS.length) success.complete(null);
    }

    @Override
    public void exceptionCaught(ChannelHandlerContext ctx, Throwable e) {
      success.completeExceptionally(e);
      ctx.close();
    }

    @Override
    public void channelInactive(ChannelHandlerContext ctx) {
      success.completeExceptionally(new IllegalStateException("connection closed"));
    }
  }

  static void connect(
      EventLoopGroup group, SslContext context, String host, int port, boolean reject)
      throws Exception {
    var exchange = new Exchange();
    var bootstrap =
        new Bootstrap()
            .group(group)
            .channelFactory(NioSocketChannel::new)
            .option(ChannelOption.CONNECT_TIMEOUT_MILLIS, 5000)
            .option(ChannelOption.TCP_NODELAY, true)
            .handler(
                new ChannelInitializer<Channel>() {
                  @Override
                  protected void initChannel(Channel channel) {
                    var engine = context.newEngine(channel.alloc(), host, port);
                    // Match gRPC's client-side HTTPS hostname verification.
                    var settings = engine.getSSLParameters();
                    settings.setEndpointIdentificationAlgorithm("HTTPS");
                    engine.setSSLParameters(settings);
                    exchange.ssl = new SslHandler(engine);
                    channel.pipeline().addLast(exchange.ssl, exchange);
                  }
                });
    Channel channel = bootstrap.connect(new InetSocketAddress(HOST, port)).sync().channel();
    try {
      var ssl = exchange.ssl;
      check(ssl != null, "TLS pipeline failed");
      var handshake = ssl.handshakeFuture();
      check(handshake.await(8, TimeUnit.SECONDS), "handshake timeout");
      if (reject) {
        check(
            !handshake.isSuccess() && handshake.cause() instanceof SSLHandshakeException,
            "expected certificate failure, got " + handshake.cause());
        System.out.println("rejected " + handshake.cause().getMessage());
        return;
      }
      if (!handshake.isSuccess()) throw new AssertionError("TLS failed", handshake.cause());
      var session = ssl.engine().getSession();
      check(
          "TLSv1.3".equals(session.getProtocol()) && CIPHER.equals(session.getCipherSuite()),
          "TLS policy mismatch");
      check("h2".equals(ssl.applicationProtocol()), "missing h2 ALPN");
      check(session.getPeerCertificates().length >= 1, "missing peer identity");
      channel.writeAndFlush(Unpooled.wrappedBuffer(PREFACE)).sync();
      exchange.success.get(5, TimeUnit.SECONDS);
    } finally {
      channel.close().sync();
    }
  }

  static void run(EventLoopGroup group, String mode, int port, int count, boolean wrongRoot)
      throws Exception {
    var api = mode.equals("bemo") ? new CapiTransportNative() : null;
    long owner = api == null ? 0 : api.ownerNew(16L << 20);
    check(api == null || owner != 0, "owner admission");
    try {
      var trust = Files.readAllBytes(Path.of(wrongRoot ? "other/root.pem" : "cert/root.pem"));
      var ctx = context(api, owner, trust);
      try {
        if (count == 0) {
          // The check run changes only the peer name or the trusted root.
          if (wrongRoot) connect(group, ctx, HOST, port, true);
          else {
            connect(group, ctx, HOST, port, false);
            connect(group, ctx, "wrong.invalid", port, true);
          }
        } else {
          for (int i = 0; i < count; i++) connect(group, ctx, HOST, port, false);
        }
      } finally {
        // Netty releases each engine on pipeline removal. Drain the single event loop first.
        group.next().submit(() -> {}).sync();
        if (ctx instanceof NativeSslContext n) check(n.release(), "context still retained");
        else ReferenceCountUtil.release(ctx);
      }
    } finally {
      if (api != null) {
        long live = api.ownerUsed(owner);
        check(api.ownerRelease(owner) == 0, "owner release");
        check(live == 0, "live native bytes at close");
      }
    }
  }

  public static void main(String[] args) throws Exception {
    String mode = args[0];
    check(mode.equals("jdk") || mode.equals("bemo"), "unknown mode");
    int count = Integer.parseInt(args[1]);
    check(count >= 0, "negative count");
    int port = Integer.parseInt(Files.readString(Path.of("port")).trim());
    var group = new MultiThreadIoEventLoopGroup(1, NioIoHandler.newFactory());
    try {
      run(group, mode, port, count, false);
      if (count == 0) run(group, mode, port, 0, true);
      System.out.println(mode + " h2 " + (count == 0 ? "verified" : count));
    } finally {
      group.shutdownGracefully(0, 3, TimeUnit.SECONDS).sync();
    }
    // Netty delivers termination on a non-daemon GlobalEventExecutor. Skip its idle
    // wait only after successful verification, buffer release and event loop shutdown.
    System.exit(0);
  }
}
