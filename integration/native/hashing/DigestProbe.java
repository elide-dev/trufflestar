import java.security.MessageDigest;
import java.util.HexFormat;
import org.graalvm.nativeimage.PinnedObject;
import org.graalvm.nativeimage.c.function.CFunction;
import org.graalvm.word.Pointer;
import org.graalvm.word.UnsignedWord;
import org.graalvm.word.WordFactory;

/** Isolated, contiguous in-memory digest comparison. Both paths return a fresh byte[]. */
public final class DigestProbe {
  private static final byte[] EMPTY_ADDRESS = new byte[1];

  // AWS-LC openssl/sha.h: uint8_t *SHA256(const uint8_t *, size_t, uint8_t *).
  // Use the ordinary transition. Unbounded data can take a while to process.
  @CFunction("SHA256")
  private static native Pointer sha256(Pointer data, UnsignedWord length, Pointer result);

  private static byte[] aws(byte[] input) {
    byte[] output = new byte[32];
    try (PinnedObject in = PinnedObject.create(input.length == 0 ? EMPTY_ADDRESS : input);
        PinnedObject out = PinnedObject.create(output)) {
      Pointer ptr = out.addressOfArrayElement(0);
      if (sha256(in.addressOfArrayElement(0), WordFactory.unsigned(input.length), ptr)
          .notEqual(ptr)) {
        throw new IllegalStateException("SHA256 failed");
      }
    }
    return output;
  }

  private static byte[] payload(int size) {
    byte[] data = new byte[size];
    for (int i = 0; i < data.length; i++) {
      data[i] = (byte) i;
    }
    return data;
  }

  public static void main(String[] args) throws Exception {
    MessageDigest jdk = MessageDigest.getInstance("SHA-256", "SUN");
    if (args[0].equals("check")) {
      HexFormat hex = HexFormat.of();
      for (int i = 1; i < args.length; i++) {
        byte[] data = payload(Integer.parseInt(args[i]));
        System.out.println(
            data.length + " " + hex.formatHex(jdk.digest(data)) + " " + hex.formatHex(aws(data)));
      }
      return;
    }
    boolean nativeDigest =
        switch (args[0]) {
          case "aws" -> true;
          case "jdk" -> false;
          default -> throw new IllegalArgumentException(args[0]);
        };
    byte[] data = payload(Integer.parseInt(args[1]));
    int count = Integer.parseInt(args[2]);
    long sum = 0;
    for (int i = 0; i < count; i++) {
      // Vary the bytes across calls and consume the output to retain all work.
      data[0] = (byte) i;
      byte[] digest = nativeDigest ? aws(data) : jdk.digest(data);
      sum += digest[i & 31] & 0xff;
    }
    System.out.println(sum);
  }
}
