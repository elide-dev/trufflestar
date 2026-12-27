import dev.elide.bemo.transport.svm.CapiTransportNative;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

/** Compare one-shot compression of complete traces, including allocation and buffer transfers. */
public final class Probe {
  private static final CapiTransportNative API = new CapiTransportNative();

  private static void check(boolean ok) {
    if (!ok) throw new AssertionError("gzip invariant failed");
  }

  private static byte[] nativeGzip(byte[] src, int level) {
    long owner = API.ownerNew(1 << 20);
    check(owner != 0);
    try {
      long encoder = API.gzipNew(owner, level);
      check(encoder != 0);
      try {
        long input = API.bufferNew(owner, src.length);
        check(input != 0);
        try {
          API.bufferView(input).put(src);
          check(API.bufferFreeze(input, src.length) == 0);
          long output = API.gzipCompress(owner, encoder, input);
          check(output != 0);
          try {
            var data = API.bufferView(output);
            byte[] dst = new byte[data.remaining()];
            data.get(dst);
            return dst;
          } finally {
            check(API.bufferRelease(output) == 0);
          }
        } finally {
          check(API.bufferRelease(input) == 0);
        }
      } finally {
        check(API.gzipRelease(encoder) == 0);
      }
    } finally {
      long used = API.ownerUsed(owner);
      check(API.ownerRelease(owner) == 0);
      check(used == 0);
    }
  }

  private static final class Fast extends GZIPOutputStream {
    Fast(OutputStream out) throws IOException {
      super(out);
      def.setLevel(1);
    }
  }

  private static byte[] gzip(String mode, byte[] src) throws IOException {
    if (mode.equals("bemo6")) return nativeGzip(src, 6);
    if (mode.equals("bemo1")) return nativeGzip(src, 1);
    var dst = new ByteArrayOutputStream(8192);
    try (var stream = mode.equals("jdk6") ? new GZIPOutputStream(dst) : new Fast(dst)) {
      stream.write(src);
    }
    return dst.toByteArray();
  }

  private static byte[] read(byte[] compressed) throws IOException {
    try (var in = new GZIPInputStream(new ByteArrayInputStream(compressed))) {
      return in.readAllBytes();
    }
  }

  static final String[] MODES = {"jdk6", "bemo6", "jdk1", "bemo1"};

  public static void main(String[] args) throws IOException {
    check(args.length == 2);
    int cycles = Integer.parseInt(args[1]);
    boolean verify = args[0].equals("check");
    check(verify ? cycles == 1 : cycles > 0 && Arrays.asList(MODES).contains(args[0]));
    byte[][] corpus = new byte[5][];
    int raw = 0;
    for (int i = 0; i < corpus.length; i++) {
      corpus[i] = read(Files.readAllBytes(Path.of("input-" + i + ".gz")));
      check(corpus[i].length > 0 && corpus[i].length <= 262144);
      raw += corpus[i].length;
    }
    for (String mode : MODES) {
      if (!verify && !mode.equals(args[0])) continue;
      long bytes = 0;
      for (int n = 0; n < cycles; n++) {
        for (byte[] src : corpus) {
          byte[] result = gzip(mode, src);
          // Keep the first cycle's round trips inside each measured launch.
          if (verify || n == 0) check(Arrays.equals(read(result), src));
          bytes += result.length;
        }
      }
      System.out.println(
          mode
              + " members="
              + (5L * cycles)
              + " plain="
              + (raw * (long) cycles)
              + " gzip="
              + bytes);
    }
  }
}
