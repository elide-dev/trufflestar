package com.google.devtools.build.lib.profiler;

import dev.elide.bemo.transport.svm.CapiTransportNative;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.util.Arrays;
import java.util.Objects;
import java.util.zip.GZIPOutputStream;

/** Optional one-shot gzip for small, complete JSON profiles. Only used by the trace writer. */
final class TraceGzip extends OutputStream {
  // JsonTraceFileWriter already buffers this many bytes. Full buffers usually mean a large trace.
  private static final int LIMIT = 262144;
  private final OutputStream destination;
  private byte[] pending;
  private GZIPOutputStream streaming;
  private boolean closed;

  static OutputStream open(OutputStream destination) throws IOException {
    return Boolean.getBoolean("trufflestar.traceGzip")
        ? new TraceGzip(destination)
        : new GZIPOutputStream(destination);
  }

  private TraceGzip(OutputStream destination) {
    this.destination = destination;
  }

  private void checkOpen() throws IOException {
    if (closed) throw new IOException("Trace stream closed");
  }

  private GZIPOutputStream stream() throws IOException {
    if (streaming == null) {
      streaming = new GZIPOutputStream(destination);
      if (pending != null) {
        streaming.write(pending);
        pending = null;
      }
    }
    return streaming;
  }

  @Override
  public void write(int value) throws IOException {
    checkOpen();
    stream().write(value);
  }

  @Override
  public void write(byte[] bytes, int offset, int length) throws IOException {
    checkOpen();
    Objects.checkFromIndexSize(offset, length, bytes.length);
    if (length == 0) return;
    if (streaming == null && pending == null && length < LIMIT) {
      pending = Arrays.copyOfRange(bytes, offset, offset + length);
    } else {
      stream().write(bytes, offset, length);
    }
  }

  @Override
  public void flush() throws IOException {
    checkOpen();
    // Like the JDK's default gzip stream, flush the sink without forcing a deflate boundary.
    destination.flush();
  }

  @Override
  public void close() throws IOException {
    if (closed) return;
    closed = true;
    if (streaming != null || pending == null) {
      stream().close();
      return;
    }
    try (destination) {
      byte[] gzip = compress(pending);
      if (gzip == null) {
        var bytes = new ByteArrayOutputStream();
        try (var fallback = new GZIPOutputStream(bytes)) {
          fallback.write(pending);
        }
        bytes.writeTo(destination);
      } else {
        destination.write(gzip);
        if (Boolean.getBoolean("trufflestar.rpc.trace")) {
          System.err.println("Bemo compressed JSON profile");
        }
      }
    } finally {
      pending = null;
    }
  }

  // A Native Image build supplies Myna's static C API. Never retry a partially written sink.
  private static byte[] compress(byte[] bytes) throws IOException {
    var api = new CapiTransportNative();
    long owner = api.ownerNew(1 << 20);
    if (owner == 0) return null;
    try {
      long encoder = api.gzipNew(owner, 6);
      if (encoder == 0) return null;
      try {
        long input = api.bufferNew(owner, bytes.length);
        if (input == 0) return null;
        try {
          api.bufferView(input).put(bytes);
          if (api.bufferFreeze(input, bytes.length) != 0) return null;
          long output = api.gzipCompress(owner, encoder, input);
          if (output == 0) return null;
          try {
            var data = api.bufferView(output);
            byte[] result = new byte[data.remaining()];
            data.get(result);
            return result;
          } finally {
            release(api.bufferRelease(output));
          }
        } finally {
          release(api.bufferRelease(input));
        }
      } finally {
        release(api.gzipRelease(encoder));
      }
    } finally {
      long used = api.ownerUsed(owner);
      release(api.ownerRelease(owner));
      if (used != 0) throw new IOException("Bemo trace buffer still charged");
    }
  }

  private static void release(int status) throws IOException {
    if (status != 0) throw new IOException("Bemo trace release failed");
  }
}
