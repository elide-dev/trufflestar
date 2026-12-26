package net.starlark.java.lib.json;

import static java.nio.charset.StandardCharsets.ISO_8859_1;
import static java.nio.charset.StandardCharsets.UTF_8;

import dev.elide.truffledata.json.JsonDecoder;
import dev.elide.truffledata.json.JsonJvm;
import dev.elide.truffledata.json.JsonMessage;
import java.nio.file.Path;
import net.starlark.java.eval.Dict;
import net.starlark.java.eval.EvalException;
import net.starlark.java.eval.JsonBackend;
import net.starlark.java.eval.Mutability;
import net.starlark.java.eval.Starlark;
import net.starlark.java.eval.StarlarkFloat;
import net.starlark.java.eval.StarlarkInt;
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

  private static Object compare(String input, StarlarkThread thread, boolean requireNativeParse)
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
    if (ENABLED && requireNativeParse && parsed == before) {
      throw new AssertionError("Expected native parse for " + input);
    }
    if (expected.getClass() != actual.getClass()
        || !expected.equals(actual)
        || !Starlark.repr(expected).equals(Starlark.repr(actual))) {
      throw new AssertionError(
          input + ": " + Starlark.repr(expected) + " vs " + Starlark.repr(actual));
    }
    return actual;
  }

  private static void checkFloat(Object value, String token) {
    // Starlark equality alone cannot distinguish 0, 0.0 and -0.0.
    if (!(value instanceof StarlarkFloat number)
        || Double.doubleToRawLongBits(number.toDouble())
            != Double.doubleToRawLongBits(Double.parseDouble(token))) {
      throw new AssertionError(
          "Expected exact floating-point value for " + token + ", got " + value);
    }
  }

  private static void numbers(StarlarkThread thread) throws EvalException {
    for (String token :
        new String[] {
          "-0.0",
          "-0e0",
          "-0.000E+17",
          "1e-999",
          "-1e-999",
          "1e999",
          "-1e999",
          "5e-324",
          "-5e-324",
          "2.4703282292062327e-324",
          "2.4703282292062328e-324",
          "2.2250738585072014e-308",
          "1.7976931348623157e308",
          "1.7976931348623159e308"
        }) {
      checkFloat(compare(token, thread, true), token);
    }
    var zeros = (StarlarkList<?>) compare("[-0,-0.0,-0e0,-1e-999,0]", thread, true);
    if (!(zeros.get(0) instanceof StarlarkInt) || !(zeros.get(4) instanceof StarlarkInt)) {
      throw new AssertionError("Integer zero changed type");
    }
    checkFloat(zeros.get(1), "-0.0");
    checkFloat(zeros.get(2), "-0e0");
    checkFloat(zeros.get(3), "-1e-999");
    var integers =
        (StarlarkList<?>)
            compare(
                "[9223372036854775807,9223372036854775808,18446744073709551615,"
                    + "18446744073709551616,-9223372036854775808,-9223372036854775809]",
                thread,
                true);
    for (Object value : integers) {
      if (!(value instanceof StarlarkInt)) {
        throw new AssertionError("Integer changed type at 64-bit boundary: " + value);
      }
    }
  }

  private static void checkMaterialization(Mutability mu, boolean bytes) {
    String input = "[{\"a\":1},{\"a\":2},{\"b\":3},{\"b\":4}]";
    Object result = JsonBackend.decode(input, mu, bytes, JsonBackendTest::decode);
    if (ENABLED != (result != null)) {
      throw new AssertionError("Incorrect materialization route for ordinary records");
    }
    for (String ambiguous : new String[] {"-0", "-0.0", "[-1e-999,0]"}) {
      if (JsonBackend.decode(ambiguous, mu, bytes, JsonBackendTest::decode) != null) {
        throw new AssertionError("Expected lexical fallback for " + ambiguous);
      }
    }
  }

  private static void keys(StarlarkThread thread, boolean bytes) throws EvalException {
    // These equal-length pairs share TapeText's 15-bit FNV-1a hash: key0281/key1000
    // (0x21fd), clé0919/clé1376 (0x041b) and the long dependency keys (0x37fa).
    String records =
        """
        [
          {"key0281":1,"key1000":2,"clé0919":3,"clé1376":4,
           "dependency-field-1683":[],"dependency-field-2000":{},
           "nested":{"key0281":false,"key1000":true,"地球":"x"}},
          {"key1000":5,"\\u006bey0281":6,"cl\\u00e91376":7,"clé0919":8,
           "dependency-field-2000":null,"dependency-field-1683":true,
           "nested":{"\\u5730\\u7403":"y","":{},"line\\nbreak":[],"\\uD83C\\uDF4E":1}}
        ]
        """;
    compare(bytes ? new String(records.getBytes(UTF_8), ISO_8859_1) : records, thread, true);
    compare("{\"key1000\":{},\"key0281\":[],\"nested\":{\"key1000\":1}}", thread, true);
    // Exercise both bounds on key reuse and a change of container kind at the same depth.
    var row = new StringBuilder("{");
    for (int i = 0; i < 20; i++) row.append("\"field").append(i).append("\":0,");
    row.append('"').append("x".repeat(129)).append("\":1}");
    compare("[" + row + ",[0]," + row + "]", thread, true);
    String longKey = "{\"" + "x".repeat(129) + "\":1}";
    compare("[" + longKey + "," + longKey + "]", thread, true);
  }

  @SuppressWarnings("unchecked")
  private static void containers(StarlarkThread thread) throws EvalException {
    // Alternate arrays and objects near the native depth limit, then exceed it for fallback.
    compare("{\"a\":[".repeat(60) + "[{},[]]" + "]}".repeat(60), thread, true);
    compare("[".repeat(129) + "0" + "]".repeat(129), thread, false);

    String input = "[{\"items\":[],\"meta\":{}},{\"items\":[],\"meta\":{}}]";
    var rows = (StarlarkList<Object>) compare(input, thread, true);
    var first = Dict.cast(rows.get(0), String.class, Object.class, "row");
    var items = (StarlarkList<Object>) first.get("items");
    var meta = Dict.cast(first.get("meta"), String.class, Object.class, "meta");
    // Mutate after message close and a second decode. Empty containers must not be shared.
    var another = compare(input, thread, true);
    items.addElement("item");
    meta.putEntry("seen", true);
    first.putEntry("new", Starlark.NONE);
    rows.addElement(false);
    Object expected =
        Json.INSTANCE.decode(
            "[{\"items\":[\"item\"],\"meta\":{\"seen\":true},\"new\":null},"
                + "{\"items\":[],\"meta\":{}},false]",
            Starlark.UNBOUND,
            thread);
    if (!rows.equals(expected)
        || !another.equals(Json.INSTANCE.decode(input, Starlark.UNBOUND, thread))) {
      throw new AssertionError("Decoded containers lost mutations or shared state");
    }
  }

  private static void encode(StarlarkThread thread) throws EvalException, InterruptedException {
    var values = StarlarkList.<Object>newList(thread.mutability());
    for (int i = 0; i < 256; ++i) {
      values.addElement("prefix" + (char) i + "suffix");
    }
    for (String value :
        new String[] {
          "", "src/main/java/".repeat(400), "a\\\"z", "地球", "🍎", "\ud800", "a\udc00z"
        }) {
      values.addElement(value);
    }
    values.addElement(
        Json.INSTANCE.decode(
            "{\"z\":-1.5,\"a\":[12345678901234567890123456789,true,null]}",
            Starlark.UNBOUND,
            thread));
    String expected = Json.INSTANCE.encode(values, thread);
    if (!expected.equals(CandidateJson.INSTANCE.encode(values, thread))) {
      throw new AssertionError("Changed JSON escaping, key order or number formatting");
    }
  }

  private static void test(boolean bytes) throws EvalException, InterruptedException {
    var semantics =
        StarlarkSemantics.builder()
            .setBool(StarlarkSemantics.INTERNAL_BAZEL_ONLY_UTF_8_BYTE_STRINGS, bytes)
            .build();
    try (var mu = Mutability.create("json.decode")) {
      var thread = StarlarkThread.createTransient(mu, semantics);
      checkMaterialization(mu, bytes);
      encode(thread);
      numbers(thread);
      keys(thread, bytes);
      containers(thread);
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

  public static void main(String[] args)
      throws EvalException, InterruptedException, ReflectiveOperationException {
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
