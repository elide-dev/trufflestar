package com.google.devtools.build.lib.profiler;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Arrays;
import java.util.zip.GZIPInputStream;

/** Check boundaries where the trace writer must stay on the streaming JDK implementation. */
public final class TraceGzipTest {
  private TraceGzipTest() {}

  public static void main(String[] args) throws IOException {
    byte[] bytes = new byte[262145];
    for (int i = 0; i < bytes.length; i++) bytes[i] = (byte) i;
    roundTrip(bytes, 1024, 0);
    System.setProperty("trufflestar.traceGzip", "true");
    roundTrip(bytes, 0, 0);
    roundTrip(bytes, 262144, 0);
    roundTrip(bytes, bytes.length, 0);
    roundTrip(bytes, 4096, 2048);
    roundTrip(bytes, bytes.length, 262143);
  }

  private static void roundTrip(byte[] bytes, int size, int first) throws IOException {
    var sink = new ByteArrayOutputStream();
    var stream = TraceGzip.open(sink);
    try (stream) {
      byte[] part = Arrays.copyOf(bytes, first);
      stream.write(part);
      Arrays.fill(part, (byte) 0);
      stream.flush();
      stream.write(bytes, first, size - first);
    }
    stream.close();
    try (var input = new GZIPInputStream(new ByteArrayInputStream(sink.toByteArray()))) {
      if (!Arrays.equals(input.readAllBytes(), Arrays.copyOf(bytes, size))) {
        throw new AssertionError("Trace changed at split " + first + " of " + size);
      }
    }
  }
}
