package dev.elide.truffledata.json;

import static java.nio.charset.StandardCharsets.UTF_8;

/** Test-only access to TruffleData's assertion counters, as in its cells acceptance test. */
public final class JsonCellsProbe {
  private static void check(long decodes, long releases) {
    long[] counts = CellsSvm.calls();
    if (counts[0] != decodes || counts[1] != releases) {
      throw new AssertionError("Unexpected Myna call counts " + counts[0] + "/" + counts[1]);
    }
  }

  public static void main(String[] args) {
    try (var message = JsonSvm.decode("{\"a\":42}".getBytes(UTF_8))) {
      if (message.root().member("a").longValue() != 42) {
        throw new AssertionError("Unexpected JSON value");
      }
      check(1, 0);
    }
    check(1, 1);
    try (var ignored = JsonSvm.decode("[1,".getBytes(UTF_8))) {
      throw new AssertionError("Invalid JSON accepted");
    } catch (IllegalArgumentException expected) {
      check(2, 2);
    }
    System.out.println("Myna JSON cells passed (2 native decodes, 2 releases)");
  }
}
