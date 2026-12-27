package com.google.devtools.build.lib.server;

import dev.elide.bemo.transport.NativeServerSocketChannel;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufUtil;
import io.netty.buffer.Unpooled;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.channel.DefaultChannelId;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.handler.codec.http2.DefaultHttp2FrameReader;
import io.netty.handler.codec.http2.Http2Error;
import io.netty.handler.codec.http2.Http2Exception;
import io.netty.handler.codec.http2.Http2FrameAdapter;
import io.netty.handler.codec.http2.Http2Headers;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;

/**
 * Compile with BemoHttp2.java and the RPC jars into a test directory. Put that directory before the
 * image classes and RPC jars. Run again with -Dtrufflestar.rpc.nativeData=false, optionally
 * omitting the image classes to check the same expectations against the stock Netty reader.
 */
public final class BemoFrameReaderTest extends Http2FrameAdapter {
  private final List<String> events = new ArrayList<>();

  @Override
  public int onDataRead(
      ChannelHandlerContext ctx, int stream, ByteBuf data, int padding, boolean end) {
    events.add(
        "data " + stream + " " + padding + " " + end + " [" + ByteBufUtil.hexDump(data) + "]");
    return data.readableBytes() + padding;
  }

  @Override
  public void onHeadersRead(
      ChannelHandlerContext ctx, int stream, Http2Headers headers, int padding, boolean end) {
    events.add("headers " + stream + " " + headers.method() + " " + headers.path());
  }

  private static void check(boolean ok, String message) {
    if (!ok) throw new AssertionError(message);
  }

  private static ByteBuf header(ByteBuf in, int length, int type, int flags, int stream) {
    return in.writeMedium(length).writeByte(type).writeByte(flags).writeInt(stream);
  }

  private void splits(ChannelHandlerContext ctx, ByteBuf in, boolean accelerated)
      throws Http2Exception {
    for (int split = 0; split < 12; split++) {
      events.clear();
      int before = BemoTransport.transport.hits;
      try (var reader = new DefaultHttp2FrameReader()) {
        // Nonzero reader index, reserved stream bit, END_STREAM and a split payload.
        in.clear().writeByte(42).skipBytes(1);
        header(in, 3, 0, 1, 0x80000005).writeMedium(0xabcdef);
        int limit = in.writerIndex();
        in.writerIndex(1 + split);
        reader.readFrame(ctx, in, this);
        check(events.isEmpty(), "premature callback at split " + split);
        check(in.readerIndex() == (split < 9 ? 1 : 10), "wrong offset at split " + split);
        in.writerIndex(limit);
        header(in, 0, 0, 0, 7);
        reader.readFrame(ctx, in, this);
        check(!in.isReadable(), "unread bytes at split " + split);
        check(
            events.equals(List.of("data 5 0 true [abcdef]", "data 7 0 false []")),
            events.toString());
        check(BemoTransport.transport.hits - before == (accelerated ? 2 : 0), "wrong decode path");
      }
    }
  }

  private void mixed(ChannelHandlerContext ctx, ByteBuf in) throws Http2Exception {
    events.clear();
    try (var reader = new DefaultHttp2FrameReader()) {
      // Split an HPACK block across HEADERS and CONTINUATION. Follow it with padded DATA,
      // an unknown DATA flag and ordinary DATA in the same read.
      header(in.clear(), 1, 1, 0, 3).writeByte(0x82); // :method GET
      header(in, 1, 9, 4, 3).writeByte(0x84); // :path /
      header(in, 3, 0, 8, 3).writeMedium(0x014100);
      header(in, 1, 0, 16, 3).writeByte(0x42);
      header(in, 1, 0, 1, 3).writeByte(0x43);
      reader.readFrame(ctx, in, this);
      check(
          events.equals(
              List.of(
                  "headers 3 GET /",
                  "data 3 2 false [41]",
                  "data 3 0 false [42]",
                  "data 3 0 true [43]")),
          events.toString());
      check(!in.isReadable(), "mixed frames left unread bytes");
    }
  }

  private void reject(ChannelHandlerContext ctx, ByteBuf in, Http2Error expected)
      throws Http2Exception {
    events.clear();
    try (var reader = new DefaultHttp2FrameReader()) {
      try {
        reader.readFrame(ctx, in, this);
        throw new AssertionError("expected " + expected);
      } catch (Http2Exception error) {
        check(error.error() == expected && !Http2Exception.isStreamError(error), error.toString());
      }
      // After a connection error Netty drains all subsequent bytes without callbacks.
      header(in.clear(), 0, 0, 0, 1);
      reader.readFrame(ctx, in, this);
      check(!in.isReadable() && events.isEmpty(), "connection failure was lost");
    }
  }

  public static void main(String[] args) throws Http2Exception {
    var test = new BemoFrameReaderTest();
    var parent = new NativeServerSocketChannel();
    var child =
        new EmbeddedChannel(
            parent,
            DefaultChannelId.newInstance(),
            true,
            false,
            new ChannelInboundHandlerAdapter());
    var ctx = child.pipeline().firstContext();
    var ordinary = new EmbeddedChannel(new ChannelInboundHandlerAdapter());
    var direct = Unpooled.directBuffer();
    var heap = Unpooled.buffer();
    try {
      boolean enabled =
          Boolean.parseBoolean(System.getProperty("trufflestar.rpc.nativeData", "true"));
      test.splits(ctx, direct, enabled);
      test.splits(ctx, heap, false);
      test.splits(ordinary.pipeline().firstContext(), direct, false);
      test.mixed(ctx, direct);
      test.reject(ctx, header(direct.clear(), 16385, 0, 0, 1), Http2Error.FRAME_SIZE_ERROR);
      test.reject(ctx, header(direct.clear(), 0, 0, 1, 0), Http2Error.PROTOCOL_ERROR);
      header(direct.clear(), 1, 1, 0, 1).writeByte(0x82);
      test.reject(ctx, header(direct, 1, 0, 0, 1).writeByte(42), Http2Error.PROTOCOL_ERROR);
    } finally {
      direct.release();
      heap.release();
      ordinary.finishAndReleaseAll();
      child.finishAndReleaseAll();
      parent.unsafe().closeForcibly();
    }
  }
}

/**
 * Stand in for the native binding only. The test uses the real BemoHttp2 and Netty state machine.
 */
final class BemoTransport {
  static final BemoTransport transport = new BemoTransport();
  private static final int END_STREAM = 1;
  int hits;

  long http2DataHeader(ByteBuffer input) {
    if (!input.isDirect() || input.remaining() != 9)
      throw new AssertionError("invalid header view");
    int start = input.position();
    int flags = input.get(start + 4) & 255;
    int stream = input.getInt(start + 5) & Integer.MAX_VALUE;
    if (input.get(start + 3) != 0 || flags > END_STREAM || stream == 0) return 0;
    hits++;
    return ((long) (input.getInt(start) >>> 8) << 32) | ((long) flags << 31) | stream;
  }
}
