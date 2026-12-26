package net.starlark.java.lib.json;

import static java.nio.charset.StandardCharsets.ISO_8859_1;
import static java.nio.charset.StandardCharsets.UTF_8;

import dev.elide.truffledata.json.JsonDecoder;
import dev.elide.truffledata.json.JsonJvm;
import dev.elide.truffledata.json.JsonMessage;
import java.nio.file.Path;
import net.starlark.java.eval.Dict;
import net.starlark.java.eval.EvalException;
import net.starlark.java.eval.Mutability;
import net.starlark.java.eval.Starlark;
import net.starlark.java.eval.StarlarkList;
import net.starlark.java.eval.StarlarkSemantics;
import net.starlark.java.eval.StarlarkThread;

/** Compare both decoders in the same thread and verify the native route was exercised. */
public final class JsonBackendTest {
  private static final boolean ENABLED =
      Boolean.parseBoolean(System.getProperty("trufflestar.json", "true"));
  private static JsonDecoder decoder;
  private static int parsed;

  static JsonMessage decode(byte[] input) {
    JsonMessage message = decoder.decode(input);
    parsed++;
    return message;
  }

  private static Object compare(String input, StarlarkThread thread, boolean requireNative)
      throws EvalException {
    int before = parsed;
    Object expected;
    try {
      expected = Json.INSTANCE.decode(input, Starlark.UNBOUND, thread);
    } catch (EvalException original) {
      Object sentinel = StarlarkList.newList(thread.mutability());
      if (CandidateJson.INSTANCE.decode(input, sentinel, thread) != sentinel
          || CandidateJson.INSTANCE.decode(input, Starlark.NONE, thread) != Starlark.NONE) {
        throw new AssertionError("Default not preserved for " + input);
      }
      try {
        CandidateJson.INSTANCE.decode(input, Starlark.UNBOUND, thread);
        throw new AssertionError("Expected failure for " + input);
      } catch (EvalException actual) {
        if (!actual.getMessage().equals(original.getMessage())) {
          throw new AssertionError("Changed diagnostic for " + input, actual);
        }
        return null;
      }
    }
    Object actual = CandidateJson.INSTANCE.decode(input, Starlark.UNBOUND, thread);
    if (ENABLED && requireNative && parsed == before) {
      throw new AssertionError("Unexpected fallback for " + input);
    }
    if (expected.getClass() != actual.getClass()
        || !expected.equals(actual)
        || !Starlark.repr(expected).equals(Starlark.repr(actual))) {
      throw new AssertionError(
          input + ": " + Starlark.repr(expected) + " vs " + Starlark.repr(actual));
    }
    return actual;
  }

  private static void test(boolean bytes) throws EvalException {
    var semantics =
        StarlarkSemantics.builder()
            .setBool(StarlarkSemantics.INTERNAL_BAZEL_ONLY_UTF_8_BYTE_STRINGS, bytes)
            .build();
    try (var mu = Mutability.create("json.decode")) {
      var thread = StarlarkThread.createTransient(mu, semantics);
      for (String value :
          new String[] {
            "null",
            "true",
            "false",
            "[]",
            "{}",
            "-0",
            "-0.0",
            "1e999",
            "1e-999",
            "1.1E+03",
            "18446744073709551615",
            "-9223372036854775809",
            "9".repeat(350),
            "[1,1.0,1e0,-0,-0.0,9223372036854775808,true,false,null]",
            "\"\\u0000\\b\\n\\f\\r\\t\\\\\\/\\\"\"",
            "\"\\uD83C\\uDF4E\"",
            "{\"z\":[1,{},[],null],\"a\":\"\\u00df\"}"
          }) {
        compare(value, thread, true);
      }
      String text = "{\"地球\":\"café🍎\",\"list\":[\"\\u0308\"]}";
      var dict =
          (Dict<?, ?>)
              compare(bytes ? new String(text.getBytes(UTF_8), ISO_8859_1) : text, thread, true);
      var list = (StarlarkList<?>) dict.get("list");
      if (dict.mutability() != mu || list.mutability() != mu) {
        throw new AssertionError("Nested values lost caller mutability");
      }
      for (String value :
          new String[] {
            "{\"a\":1,\"b\":2,\"a\":3}",
            "{\"a\":1,\"\\u0061\":42}",
            "\"\\uD800\"",
            "\"\\uDC00\"",
            "\"\uD800\"",
            "\"\u00ff\"",
            "\"地\"",
            "",
            "{",
            "[1,]",
            "{\"x\":}",
            "{\"x\":0,}",
            "1 2",
            "1.e1",
            "01",
            "NaN",
            "\"\\u01xx\"",
            "\"\\q\"",
            "\"\u0001\"",
            "\ufeffnull",
            "\u00ef\u00bb\u00bfnull"
          }) {
        compare(value, thread, false);
      }
    }
  }

  // TruffleData's assertion-only counters are test instrumentation, never image dependencies.
  private static void checkCells() throws ReflectiveOperationException {
    var field = JsonJvm.class.getDeclaredField("cells");
    field.setAccessible(true);
    Object cells = field.get(decoder);
    if ((cells != null) != Boolean.getBoolean("truffledata.json.cells")) {
      throw new AssertionError("JSON cells binding does not match requested route");
    }
    if (cells != null) {
      var method = cells.getClass().getDeclaredMethod("calls");
      method.setAccessible(true);
      long[] counts = (long[]) method.invoke(cells);
      // Rejected documents also pass through the cells and must be released.
      if (counts[0] < parsed || counts[0] != counts[1] || (!ENABLED && counts[0] != 0)) {
        throw new AssertionError("Incorrect Myna call counts " + counts[0] + "/" + counts[1]);
      }
      System.out.println("Myna JSON cell decodes and releases: " + counts[0]);
    }
  }

  public static void main(String[] args) throws EvalException, ReflectiveOperationException {
    try (var library = JsonJvm.open(Path.of(args[0]))) {
      decoder = library;
      test(false);
      test(true);
      if (!ENABLED && parsed != 0) {
        throw new AssertionError("Native parser used when disabled");
      }
      checkCells();
    }
    System.out.println("Bazel json.decode parity passed (" + parsed + " native parses)");
  }
}
